"""语音转写适配器：mock / whisper.cpp / OpenAI 兼容接口。

约定：
- `transcribe(pcm, language)` 转写一段音频，返回纯文本（保留给需要逐段处理的后端）。
- `transcribe_segments(pcm, language)` 转写整段录音并返回带毫秒时间戳的分段列表。
  whisper.cpp 会用整段音频一次解码（自带分段），比“先 VAD 切碎再逐段识别”准得多；
  其它后端默认用 VAD 切段 + 逐段转写。
"""
from __future__ import annotations

import abc
import json
import os
import subprocess
import tempfile
from pathlib import Path

import httpx

from ..audio import pcm_duration_ms, pcm_slice, pcm_to_wav
from ..vad import detect_segments


class ASRError(RuntimeError):
    """转写失败（配置错误 / 外部服务错误 / 超时）。"""


class ASRBase(abc.ABC):
    name = "base"

    @abc.abstractmethod
    def transcribe(self, pcm: bytes, language: str) -> str:
        """pcm: 16 kHz 单声道 s16le。返回纯文本（可为空）。"""

    def transcribe_segments(self, pcm: bytes, language: str) -> list[dict]:
        """默认实现：能量 VAD 切段后逐段转写。返回 [{start_ms,end_ms,text}]。"""
        result: list[dict] = []
        for start_ms, end_ms in detect_segments(pcm):
            try:
                text = self.transcribe(pcm_slice(pcm, start_ms, end_ms), language)
            except Exception:  # noqa: BLE001 - 单段失败不影响其它段
                text = ""
            if text.strip():
                result.append({"start_ms": start_ms, "end_ms": end_ms, "text": text.strip()})
        return result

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

    def __init__(
        self,
        binary: str,
        model: str,
        threads: int = 2,
        timeout: int = 300,
        prompt: str = "",
    ):
        self.binary = binary
        self.model = model
        self.threads = threads
        self.timeout = timeout
        self.prompt = prompt

    def check(self) -> None:
        if not self.model or not Path(self.model).expanduser().exists():
            raise ASRError(
                f"whisper.cpp 模型不存在: {self.model!r}，请设置 WHISPER_CPP_MODEL 指向 ggml-*.bin"
            )
        if not (Path(self.binary).exists() or _which(self.binary)):
            raise ASRError(
                f"找不到 whisper.cpp 可执行文件: {self.binary!r}，请设置 WHISPER_CPP_BIN"
            )

    # ---------- 内部 ----------
    def _command(self, wav_path: Path, language: str) -> list[str]:
        lang = (language or "auto").lower()
        cmd = [
            self.binary,
            "-m", str(Path(self.model).expanduser()),
            "-f", str(wav_path),
            "-l", lang,
            "-t", str(self.threads),
            "-sns",  # 抑制非语音 token，减少静音/噪声上的幻觉
        ]
        # 注意：whisper 会把 --prompt 当作上文续写，容易把提示词本身念出来；
        # 所以默认不加 prompt，只有用户显式配置 WHISPER_CPP_PROMPT 时才加。
        if self.prompt:
            cmd += ["--prompt", self.prompt]
        return cmd

    def _timeout_for(self, pcm: bytes) -> int:
        # 长录音给更宽的时限：按音频时长的 30 倍估算，最低用配置值
        duration_s = max(1.0, pcm_duration_ms(pcm) / 1000.0)
        return max(self.timeout, int(duration_s * 30))

    def _run(self, cmd: list[str], timeout: int) -> subprocess.CompletedProcess:
        try:
            proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=False)
        except subprocess.TimeoutExpired as exc:
            raise ASRError("whisper.cpp 转写超时") from exc
        except OSError as exc:
            raise ASRError(f"无法启动 whisper.cpp: {exc}") from exc
        if proc.returncode != 0:
            raise ASRError(f"whisper.cpp 返回 {proc.returncode}: {proc.stderr.strip()[:500]}")
        return proc

    # ---------- 对外 ----------
    def transcribe(self, pcm: bytes, language: str) -> str:
        with tempfile.TemporaryDirectory(prefix="omi-asr-") as tmp:
            wav_path = Path(tmp) / "audio.wav"
            wav_path.write_bytes(pcm_to_wav(pcm))
            out_prefix = Path(tmp) / "out"
            cmd = self._command(wav_path, language) + [
                "-otxt",
                "-of", str(out_prefix),
                "-np",
            ]
            self._run(cmd, self._timeout_for(pcm))
            txt_path = out_prefix.with_suffix(".txt")
            text = txt_path.read_text(encoding="utf-8", errors="ignore") if txt_path.exists() else ""
            return _clean(text)

    def transcribe_segments(self, pcm: bytes, language: str) -> list[dict]:
        """整段一次解码，用 whisper 自带的时间戳切分（中文准确率明显更好）。"""
        with tempfile.TemporaryDirectory(prefix="omi-asr-") as tmp:
            wav_path = Path(tmp) / "audio.wav"
            wav_path.write_bytes(pcm_to_wav(pcm))
            out_prefix = Path(tmp) / "out"
            cmd = self._command(wav_path, language) + [
                "-oj",
                "-of", str(out_prefix),
                "-np",
            ]
            self._run(cmd, self._timeout_for(pcm))

            json_path = out_prefix.with_suffix(".json")
            segments: list[dict] = []
            if json_path.exists():
                try:
                    data = json.loads(json_path.read_text(encoding="utf-8", errors="ignore"))
                    for item in data.get("transcription") or []:
                        text = _clean(str(item.get("text") or ""))
                        if not text:
                            continue
                        offsets = item.get("offsets") or {}
                        start_ms = int(offsets.get("from") or 0)
                        end_ms = int(offsets.get("to") or start_ms)
                        segments.append(
                            {"start_ms": start_ms, "end_ms": max(end_ms, start_ms), "text": text}
                        )
                except (json.JSONDecodeError, TypeError, ValueError):
                    segments = []
            if segments:
                return segments

            # JSON 不可用时退回纯文本，作为一段
            txt_path = out_prefix.with_suffix(".txt")
            text = txt_path.read_text(encoding="utf-8", errors="ignore") if txt_path.exists() else ""
            text = _clean(text)
            if not text:
                return []
            return [{"start_ms": 0, "end_ms": pcm_duration_ms(pcm), "text": text}]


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
            raise ASRError(f"转写接口返回 {response.status_code}: {response.text[:500]}")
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
