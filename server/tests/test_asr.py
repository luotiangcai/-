import os
from pathlib import Path

import pytest
from app.asr import ASRError, OpenAICompatibleASR, WhisperCppASR, build_asr
from app.config import Settings

from .conftest import make_pcm


@pytest.fixture()
def fake_whisper(tmp_path):
    model = tmp_path / "ggml-tiny.bin"
    model.write_bytes(b"fake")
    binary = tmp_path / "whisper-cli"
    binary.write_text(
        "#!/bin/sh\n"
        'while [ $# -gt 0 ]; do\n'
        '  case "$1" in\n'
        '    -of) shift; out="$1" ;;\n'
        '  esac\n'
        '  shift\n'
        "done\n"
        'printf "  你好 世界 \\n" > "${out}.txt"\n'
        'printf \'{"transcription":[{"offsets":{"from":0,"to":1500},"text":" 你好 世界 "},{"offsets":{"from":1500,"to":3000},"text":"第二段"}]}\' > "${out}.json"\n'
        "exit 0\n",
        encoding="utf-8",
    )
    os.chmod(binary, 0o755)
    return binary, model


def test_whisper_cpp_adapter(fake_whisper):
    binary, model = fake_whisper
    asr = WhisperCppASR(str(binary), str(model))
    asr.check()
    text = asr.transcribe(make_pcm(0.5), "zh")
    assert text == "你好 世界"


def test_whisper_cpp_segments_from_json(fake_whisper):
    binary, model = fake_whisper
    asr = WhisperCppASR(str(binary), str(model))
    segments = asr.transcribe_segments(make_pcm(1.0), "zh")
    assert [seg["text"] for seg in segments] == ["你好 世界", "第二段"]
    assert segments[0]["start_ms"] == 0 and segments[0]["end_ms"] == 1500
    assert segments[1]["start_ms"] == 1500 and segments[1]["end_ms"] == 3000


def test_whisper_cpp_missing_model(tmp_path):
    asr = WhisperCppASR("whisper-cli", str(tmp_path / "missing.bin"))
    with pytest.raises(ASRError):
        asr.check()


def test_openai_compatible_adapter(monkeypatch):
    class FakeResponse:
        status_code = 200

        @staticmethod
        def json():
            return {"text": "  测试文本  "}

    monkeypatch.setattr("app.asr.base.httpx.post", lambda *a, **k: FakeResponse())
    asr = OpenAICompatibleASR("https://api.example.com/v1", "key", "whisper-1")
    asr.check()
    assert asr.transcribe(make_pcm(0.5), "zh") == "测试文本"


def test_openai_compatible_error(monkeypatch):
    class FakeResponse:
        status_code = 500
        text = "boom"

        @staticmethod
        def json():
            return {}

    monkeypatch.setattr("app.asr.base.httpx.post", lambda *a, **k: FakeResponse())
    asr = OpenAICompatibleASR("https://api.example.com/v1", "key", "whisper-1")
    with pytest.raises(ASRError):
        asr.transcribe(make_pcm(0.5), "zh")


def test_build_asr(tmp_path):
    settings = Settings.from_env(data_dir=tmp_path, asr_provider="mock")
    assert build_asr(settings).name == "mock"

    weird = Settings.from_env(data_dir=tmp_path, asr_provider="nope")
    with pytest.raises(ASRError):
        build_asr(weird)


def test_asr_requires_config(tmp_path):
    settings = Settings.from_env(data_dir=tmp_path, asr_provider="whisper_cpp", whisper_cpp_model="")
    with pytest.raises(ASRError):
        build_asr(settings).check()
    assert Path(tmp_path).exists()
