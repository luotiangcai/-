from .conftest import make_opus_frames, make_pcm, start_session, upload_frames


def test_health(client):
    body = client.get("/api/v1/health").json()
    assert body["status"] == "ok"
    assert body["asr"] == "mock"


def test_auth_required(client):
    assert client.get("/api/v1/health").status_code == 200
    response = client.get("/api/v1/health", headers={"Authorization": "Bearer wrong"})
    assert response.status_code == 401


def test_session_without_audio_fails(client):
    session_id = start_session(client)
    response = client.post(f"/api/v1/sessions/{session_id}/end")
    assert response.status_code == 200
    conversation_id = response.json()["conversation_id"]
    conversation = client.get(f"/api/v1/conversations/{conversation_id}").json()
    assert conversation["status"] == "failed"
    assert "音频" in conversation["error"]


def test_conversation_lifecycle(client):
    frames = make_opus_frames(make_pcm(1.0))
    session_id = start_session(client)
    ack = upload_frames(client, session_id, frames)
    assert ack["type"] == "ack"
    assert ack["frames"] == len(frames)
    assert ack["frame_count"] == len(frames)

    items = client.get("/api/v1/conversations").json()["items"]
    assert len(items) == 1
    conversation_id = items[0]["id"]
    conversation = client.get(f"/api/v1/conversations/{conversation_id}").json()
    assert conversation["status"] == "done"
    assert conversation["segments"], "应至少有一段转写"
    assert conversation["segments"][0]["text"] == "这是测试转写内容。"
    assert conversation["title"]
    assert 900 <= conversation["duration_ms"] <= 1500

    # 幂等：再次 end 返回同一个会话
    again = client.post(f"/api/v1/sessions/{session_id}/end").json()
    assert again["conversation_id"] == conversation_id
    assert len(client.get("/api/v1/conversations").json()["items"]) == 1

    # 搜索（长词走 FTS，短词走 LIKE）
    for query in ("测试转写", "测试"):
        items = client.get("/api/v1/search", params={"q": query}).json()["items"]
        assert items, f"搜索 {query} 应有结果"
        assert items[0]["conversation_id"] == conversation_id

    # 问答（未配置 LLM 时返回检索片段）
    chat = client.post("/api/v1/chat", json={"question": "刚才说了什么"}).json()
    assert "answer" in chat and chat["sources"]

    # 删除
    assert client.delete(f"/api/v1/conversations/{conversation_id}").json() == {"deleted": True}
    assert client.get(f"/api/v1/conversations/{conversation_id}").status_code == 404
    assert client.get("/api/v1/conversations").json()["items"] == []


def test_devices_and_jobs(client):
    session_id = start_session(client, device_name="Omi")
    upload_frames(client, session_id, make_opus_frames(make_pcm(1.0)))
    devices = client.get("/api/v1/devices").json()["items"]
    assert devices and devices[0]["id"] == "Omi"
    jobs = client.get("/api/v1/jobs").json()["items"]
    assert jobs and jobs[0]["status"] == "done"


def test_retry_endpoint(client):
    session_id = start_session(client)
    conversation_id = client.post(f"/api/v1/sessions/{session_id}/end").json()["conversation_id"]
    response = client.post(f"/api/v1/conversations/{conversation_id}/retry")
    assert response.status_code == 200
    assert response.json()["status"] == "failed"
