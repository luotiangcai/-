"""配置读取：全部来自环境变量 / server/.env，不依赖任何云服务。"""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import load_dotenv

load_dotenv()


def _env(name: str, default: str = "") -> str:
    return (os.environ.get(name) or default).strip()


def _env_int(name: str, default: int) -> int:
    raw = _env(name)
    if not raw:
        return default
    try:
        return int(raw)
    except ValueError:
        return default


def _env_bool(name: str, default: bool) -> bool:
    raw = _env(name).lower()
    if not raw:
        return default
    return raw not in {"0", "false", "no", "off"}


@dataclass(frozen=True)
class Settings:
    server_token: str = "change-me-please"
    data_dir: Path = field(default_factory=lambda: Path("./data"))
    asr_provider: str = "mock"
    language: str = "zh"
    whisper_cpp_bin: str = "whisper-cli"
    whisper_cpp_model: str = ""
    whisper_cpp_threads: int = 2
    whisper_cpp_prompt: str = ""
    asr_openai_base_url: str = ""
    asr_openai_api_key: str = ""
    asr_openai_model: str = "whisper-1"
    asr_mock_text: str = "这是测试转写内容。"
    llm_base_url: str = ""
    llm_api_key: str = ""
    llm_model: str = "deepseek-chat"
    retention_days: int = 30
    audio_keep: bool = True
    max_session_frames: int = 400_000

    @property
    def db_path(self) -> Path:
        return self.data_dir / "omi.db"

    @property
    def audio_dir(self) -> Path:
        return self.data_dir / "audio"

    def session_audio_dir(self, session_id: str) -> Path:
        return self.audio_dir / session_id

    def ensure_dirs(self) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.audio_dir.mkdir(parents=True, exist_ok=True)

    @classmethod
    def from_env(cls, **overrides) -> "Settings":
        values = dict(
            server_token=_env("SERVER_TOKEN", "change-me-please"),
            data_dir=Path(_env("DATA_DIR", "./data")).expanduser(),
            asr_provider=_env("ASR_PROVIDER", "mock").lower(),
            language=_env("LANGUAGE", "zh"),
            whisper_cpp_bin=_env("WHISPER_CPP_BIN", "whisper-cli"),
            whisper_cpp_model=_env("WHISPER_CPP_MODEL", ""),
            whisper_cpp_threads=_env_int("WHISPER_CPP_THREADS", 2),
            whisper_cpp_prompt=_env("WHISPER_CPP_PROMPT", ""),
            asr_openai_base_url=_env("ASR_OPENAI_BASE_URL").rstrip("/"),
            asr_openai_api_key=_env("ASR_OPENAI_API_KEY"),
            asr_openai_model=_env("ASR_OPENAI_MODEL", "whisper-1"),
            asr_mock_text=_env("ASR_MOCK_TEXT", "这是测试转写内容。"),
            llm_base_url=_env("LLM_BASE_URL").rstrip("/"),
            llm_api_key=_env("LLM_API_KEY"),
            llm_model=_env("LLM_MODEL", "deepseek-chat"),
            retention_days=_env_int("RETENTION_DAYS", 30),
            audio_keep=_env_bool("AUDIO_KEEP", True),
            max_session_frames=_env_int("MAX_SESSION_FRAMES", 400_000),
        )
        for key, value in overrides.items():
            if key not in values:
                raise TypeError(f"未知配置项: {key}")
            if key == "data_dir" and not isinstance(value, Path):
                value = Path(value).expanduser()
            values[key] = value
        settings = cls(**values)
        settings.ensure_dirs()
        return settings


def get_settings(**overrides) -> Settings:
    """进程级默认配置（测试可传 overrides 覆盖）。"""
    return Settings.from_env(**overrides)
