from datetime import datetime, timedelta, timezone

from .conftest import make_opus_frames, make_pcm, start_session, upload_frames


def test_todo_crud(client):
    created = client.post("/api/v1/todos", json={"text": "买牛奶"}).json()
    assert created["text"] == "买牛奶"
    assert created["done"] is False
    todo_id = created["id"]

    items = client.get("/api/v1/todos").json()["items"]
    assert len(items) == 1

    updated = client.patch(f"/api/v1/todos/{todo_id}", json={"done": True}).json()
    assert updated["done"] is True
    assert updated["done_at"]

    assert len(client.get("/api/v1/todos", params={"status": "open"}).json()["items"]) == 0
    assert len(client.get("/api/v1/todos", params={"status": "done"}).json()["items"]) == 1

    assert client.delete(f"/api/v1/todos/{todo_id}").json() == {"deleted": True}
    assert client.get("/api/v1/todos").json()["items"] == []
    assert client.delete(f"/api/v1/todos/{todo_id}").status_code == 404


def _seed_conversation(db, started_at: str, duration_ms: int, title: str = "测试会话") -> str:
    session = db.create_session("Omi", "")
    conversation = db.create_conversation(session["session_id"], started_at, duration_ms)
    db.update_conversation(conversation["id"], title=title, summary="摘要", status="done")
    return conversation["id"]


def test_weekly_summary(client):
    db = client.app.state.db
    now_local = datetime.now(timezone(timedelta(hours=8)))
    today_utc = now_local.astimezone(timezone.utc).isoformat(timespec="seconds")
    yesterday_utc = (now_local - timedelta(days=1)).astimezone(timezone.utc).isoformat(
        timespec="seconds"
    )
    old_utc = "2020-01-01T00:00:00+00:00"
    _seed_conversation(db, today_utc, 3000, "今天的会话")
    _seed_conversation(db, yesterday_utc, 9000, "昨天的会话")
    _seed_conversation(db, old_utc, 5000, "很久以前")

    client.post("/api/v1/todos", json={"text": "待办A"})
    todo_b = client.post("/api/v1/todos", json={"text": "待办B"}).json()
    client.patch(f"/api/v1/todos/{todo_b['id']}", json={"done": True})

    summary = client.get(
        "/api/v1/summary/weekly", params={"days": 7, "offset_minutes": 480}
    ).json()
    assert summary["sessions"] == 2
    assert summary["duration_ms"] == 12000
    assert len(summary["per_day"]) == 7
    assert summary["per_day"][-1]["date"] == now_local.date().isoformat()
    assert summary["per_day"][-1]["sessions"] == 1
    assert summary["todos"] == {"open": 1, "done": 1, "total": 2}
    assert summary["longest"]["duration_ms"] == 9000


def test_conversations_time_range(client):
    db = client.app.state.db
    _seed_conversation(db, "2020-01-01T00:00:00+00:00", 1000)
    recent = client.get("/api/v1/conversations").json()["items"]
    assert len(recent) == 1
    filtered = client.get(
        "/api/v1/conversations", params={"since": "2026-01-01T00:00:00+00:00"}
    ).json()["items"]
    assert filtered == []


def test_extract_todos_from_transcripts(client):
    db = client.app.state.db
    conversation_id = _seed_conversation(
        db, datetime.now(timezone.utc).isoformat(timespec="seconds"), 4000, "语音会话"
    )
    db.add_segment(conversation_id, 0, 0, 2000, "记得明天买牛奶。")
    db.add_segment(conversation_id, 1, 2000, 4000, "今天天气不错。")

    result = client.post("/api/v1/todos/extract", params={"days": 7}).json()
    assert result["created"] >= 1
    texts = [item["text"] for item in result["items"]]
    assert any("牛奶" in text for text in texts)
    assert all("天气" not in text for text in texts)

    # 重复提取不应重复创建
    again = client.post("/api/v1/todos/extract", params={"days": 7}).json()
    assert again["created"] == 0


def test_pipeline_creates_todos_from_ai_action_items(settings):
    """LLM 提取的待办应写入 todos（当前 mock 摘要没有待办，这里直接验证 db 层去重逻辑）。"""
    from app.main import create_app

    app = create_app(settings)
    db = app.state.db
    text = "周五前发纪要"
    assert not db.todo_text_exists(text)
    db.create_todo(text, source="ai")
    assert db.todo_text_exists(text)


def test_ws_conversation_still_works_with_new_fields(client):
    frames = make_opus_frames(make_pcm(1.0))
    session_id = start_session(client)
    upload_frames(client, session_id, frames)
    items = client.get("/api/v1/conversations").json()["items"]
    assert len(items) == 1
    summary = client.get(
        "/api/v1/summary/weekly", params={"days": 7, "offset_minutes": 480}
    ).json()
    assert summary["sessions"] == 1
