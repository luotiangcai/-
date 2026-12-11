"""ASR 工厂。"""
from __future__ import annotations

from ..config import Settings
from .base import ASRBase, ASRError, MockASR, OpenAICompatibleASR, WhisperCppASR

__all__ = ["ASRBase", "ASRError", "MockASR", "OpenAICompatibleASR", "WhisperCppASR", "build_asr"]


def build_asr(settings: Settings) -> ASRBase:
    provider = (settings.asr_provider or "mock").lower()
    if provider == "mock":
        return MockASR(settings.asr_mock_text)
    if provider == "whisper_cpp":
        return WhisperCppASR(
            settings.whisper_cpp_bin,
            settings.whisper_cpp_model,
            settings.whisper_cpp_threads,
            prompt=settings.whisper_cpp_prompt,
        )
    if provider in {"openai", "openai_compatible", "openai-compatible"}:
        return OpenAICompatibleASR(
            settings.asr_openai_base_url, settings.asr_openai_api_key, settings.asr_openai_model
        )
    raise ASRError(f"未知 ASR_PROVIDER: {settings.asr_provider!r}（可选 mock / whisper_cpp / openai_compatible）")
