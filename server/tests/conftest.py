import math
import struct

import pytest
from app.config import Settings
from app.main import create_app
from fastapi.testclient import TestClient


@pytest.fixture()
def settings(tmp_path) -> Settings:
    return Settings.from_env(
        data_dir=tmp_path,
        server_token="test-token",
        asr_provider="mock",
        language="zh",
        llm_base_url="",
        llm_api_key="",
        retention_days=30,
        audio_keep=True,
    )


@pytest.fixture()
def client(settings):
    app = create_app(settings)
    with TestClient(app) as test_client:
        test_client.headers["Authorization"] = "Bearer test-token"
        yield test_client


def make_pcm(seconds: float = 1.0, freq: float = 440.0, amp: int = 12000, rate: int = 16_000) -> bytes:
    samples = int(seconds * rate)
    return b"".join(
        struct.pack("<h", int(amp * math.sin(2 * math.pi * freq * i / rate))) for i in range(samples)
    )


def make_silence(seconds: float = 1.0, rate: int = 16_000) -> bytes:
    return b"\x00\x00" * int(seconds * rate)


def make_opus_frames(pcm: bytes) -> list[bytes]:
    from app.audio import encode_pcm_to_opus_frames

    return list(encode_pcm_to_opus_frames(pcm))


def ws_message(seq: int, frame: bytes) -> bytes:
    return seq.to_bytes(2, "little") + frame


def start_session(client, device_name: str = "Omi") -> str:
    response = client.post("/api/v1/sessions", json={"device_name": device_name})
    assert response.status_code == 200, response.text
    return response.json()["session_id"]


def upload_frames(client, session_id: str, frames: list[bytes], *, end: bool = True) -> dict | None:
    with client.websocket_connect(
        f"/ws/audio?session_id={session_id}&token=test-token"
    ) as websocket:
        for seq, frame in enumerate(frames):
            websocket.send_bytes(ws_message(seq, frame))
        if end:
            websocket.send_json({"type": "end"})
            return websocket.receive_json()
    return None

