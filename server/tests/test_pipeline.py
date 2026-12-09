import pytest
from app.config import Settings
from app.main import create_app
from app.pipeline import Pipeline, SessionBusy

from .conftest import make_opus_frames, make_pcm


def _pipeline(settings) -> Pipeline:
    app = create_app(settings)
    return app.state.pipeline


def test_append_frames_dedupes_and_counts(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    frames = [(0, b"\x01\x02"), (1, b"\x03\x04")]
    last_seq, count = pipeline.append_frames(session_id, frames)
    assert (last_seq, count) == (1, 2)
    # 重复帧不应重复计数
    last_seq, count = pipeline.append_frames(session_id, [(0, b"\x01\x02"), (1, b"\x03\x04")])
    assert (last_seq, count) == (1, 2)
    # 序号空洞仍接收
    last_seq, count = pipeline.append_frames(session_id, [(5, b"\x05\x06")])
    assert (last_seq, count) == (5, 3)


def test_finalize_and_retention(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    pipeline.append_frames(session_id, list(enumerate(make_opus_frames(make_pcm(1.0)))))
    conversation = pipeline.finalize_session(session_id)
    assert conversation["status"] == "done"
    audio_dir = settings.session_audio_dir(session_id)
    assert audio_dir.exists()

    # 把会话时间改到很久以前，保留 1 天的策略应清理音频但保留转写
    with pipeline.db.connect() as conn:
        conn.execute(
            "UPDATE sessions SET started_at=? WHERE id=?",
            ("2020-01-01T00:00:00+00:00", session_id),
        )
    short = Settings.from_env(
        data_dir=settings.data_dir,
        server_token="test-token",
        asr_provider="mock",
        retention_days=1,
    )
    purged = _pipeline(short).apply_retention()
    assert purged >= 1
    assert not audio_dir.exists()
    session = pipeline.db.get_session(session_id)
    assert session["audio_purged"] == 1
    assert pipeline.db.get_conversation(conversation["id"])["segments"]


def test_finalize_empty_session_fails(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    conversation = pipeline.finalize_session(session_id)
    assert conversation["status"] == "failed"
    assert "音频" in conversation["error"]


def test_append_rejected_after_end(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    pipeline.append_frames(session_id, [(0, b"\x01\x02")])
    pipeline.finalize_session(session_id)
    with pytest.raises(SessionBusy):
        pipeline.append_frames(session_id, [(1, b"\x03\x04")])


def test_recover_pending_job(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    pipeline.append_frames(session_id, list(enumerate(make_opus_frames(make_pcm(1.0)))))
    # 手工造一个“处理中”的会话，模拟处理到一半服务被杀
    conversation = pipeline.db.create_conversation(session_id, "2026-12-09T00:00:00+00:00")
    pipeline.db.create_job(session_id, conversation["id"])
    recovered = pipeline.recover_pending()
    assert recovered == 1
    done = pipeline.db.get_conversation(conversation["id"])
    assert done["status"] == "done"
    assert done["segments"]


def test_pipeline_idempotent_finalize(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    pipeline.append_frames(session_id, list(enumerate(make_opus_frames(make_pcm(1.0)))))
    first = pipeline.finalize_session(session_id)
    second = pipeline.finalize_session(session_id)
    assert first["id"] == second["id"]
    assert len(second["segments"]) == len(first["segments"])


def test_retention_only_purges_old(settings):
    pipeline = _pipeline(settings)
    session_id = pipeline.db.create_session("Omi", "")["session_id"]
    pipeline.append_frames(session_id, [(0, b"\x01\x02")])
    # 30 天保留期内不清理
    assert pipeline.apply_retention() == 0
    assert settings.session_audio_dir(session_id).exists()
