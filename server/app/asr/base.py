"""语音转写适配器：mock / whisper.cpp / OpenAI 兼容接口。"""
from __future__ import annotations

import abc
import os
import subprocess
import tempfile
from pathlib import Path

import httpx

from ..audio import pcm_to_wav


class ASRError(RuntimeError):
    """转写失败（配置错误 / 外部服务错误 / 超时）。"""


class ASRBase(abc.ABC):
    name = "base"

    @abc.abstractmethod
    def transcribe(self, pcm: bytes, language: str) -> str:
        """pcm: 16 kHz 单声道 s16le。返回纯文本（可为空）。"""

    def check(self) -> None:
        """启动时做一次轻量配置检查；不可用时抛 ASRError。"""
        return None


class MockASR(ASRBase):
    name = "mock"

    def __init__(self, text: str = "这是测试转写内容。"):
        self.text = text

    def transcribe(self, pcm: bytes, language: str) -> str:  # noqa: ARG002
        # 静音片段返回空，避免测试里整段都是同一句
        return self.text if len(pcm) > 0 else ""


class WhisperCppASR(ASRBase):
    name = "whisper_cpp"

    def __init__(self, binary: str, model: str, threads: int = 2, timeout: int = 300):
        self.binary = binary
        self.model = model
        self.threads = threads
        self.timeout = timeout

    def check(self) -> None:
        if not self.model or not Path(self.model).expanduser().exists():
            raise ASRError(
                f"whisper.cpp 模型不存在: {self.model!r}，请设置 WHISPER_CPP_MODEL 指向 ggml-*.bin"
            )
        if not (Path(self.binary).exists() or _which(self.binary)):
            raise ASRError(
                f"找不到 whisper.cpp 可执行文件: {self.binary!r}，请设置 WHISPER_CPP_BIN"
            )

    def transcribe(self, pcm: bytes, language: str) -> str:
        with tempfile.TemporaryDirectory(prefix="omi-asr-") as tmp:
            wav_path = Path(tmp) / "audio.wav"
            wav_path.write_bytes(pcm_to_wav(pcm))
            out_prefix = Path(tmp) / "out"
            cmd = [
                self.binary,
                "-m", str(Path(self.model).expanduser()),
                "-f", str(wav_path),
                "-l", language or "auto",
                "-t", str(self.threads),
                "-otxt",
                "-of", str(out_prefix),
                "-np",
            ]
            try:
                proc = subprocess.run(
                    cmd, capture_output=True, text=True, timeout=self.timeout, check=False
                )
            except subprocess.TimeoutExpired as exc:
                raise ASRError("whisper.cpp 转写超时") from exc
            except OSError as exc:
                raise ASRError(f"无法启动 whisper.cpp: {exc}") from exc
            if proc.returncode != 0:
                raise ASRError(
                    f"whisper.cpp 返回 {proc.returncode}: {proc.stderr.strip()[:500]}"
                )
            txt_path = out_prefix.with_suffix(".txt")
            text = txt_path.read_text(encoding="utf-8", errors="ignore") if txt_path.exists() else ""
            return _clean(text)


class OpenAICompatibleASR(ASRBase):
    name = "openai_compatible"

    def __init__(self, base_url: str, api_key: str, model: str, timeout: int = 120):
        self.base_url = base_url.rstrip("/")
        self.api_key = api_key
        self.model = model
        self.timeout = timeout

    def check(self) -> None:
        if not self.base_url or not self.api_key:
            raise ASRError(
                "ASR_PROVIDER=openai_compatible 需要 ASR_OPENAI_BASE_URL 与 ASR_OPENAI_API_KEY"
            )

    def transcribe(self, pcm: bytes, language: str) -> str:
        wav = pcm_to_wav(pcm)
        headers = {"Authorization": f"Bearer {self.api_key}"}
        data = {"model": self.model, "response_format": "json"}
        if language:
            data["language"] = language
        try:
            response = httpx.post(
                f"{self.base_url}/audio/transcriptions",
                headers=headers,
                data=data,
                files={"file": ("audio.wav", wav, "audio/wav")},
                timeout=self.timeout,
            )
        except httpx.HTTPError as exc:
            raise ASRError(f"转写请求失败: {exc}") from exc
        if response.status_code >= 400:
            raise ASRError(
                f"转写接口返回 {response.status_code}: {response.text[:500]}"
            )
        body = response.json()
        return _clean(str(body.get("text") or ""))


def _clean(text: str) -> str:
    return " ".join(text.replace("\r", "\n").split()).strip()


def _which(executable: str) -> str | None:
    if os.path.sep in executable:
        return executable if Path(executable).exists() else None
    for folder in os.environ.get("PATH", "").split(os.pathsep):
        candidate = Path(folder) / executable
        if candidate.exists() and os.access(candidate, os.X_OK):
            return str(candidate)
    return None
