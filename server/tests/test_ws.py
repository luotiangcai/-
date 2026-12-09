from .conftest import make_opus_frames, make_pcm, start_session, ws_message

TOKEN = "test-token"


def _ws_path(session_id: str) -> str:
    return f"/ws/audio?session_id={session_id}&token={TOKEN}"


def _ping(ws) -> dict:
    ws.send_json({"type": "ping"})
    return ws.receive_json()


def test_ws_upload_and_reconnect(client):
    frames = make_opus_frames(make_pcm(1.0))
    session_id = start_session(client)
    half = len(frames) // 2

    # 第一次连接只传一半，然后掉线（不发送 end）
    with client.websocket_connect(_ws_path(session_id)) as ws:
        for seq, frame in enumerate(frames[:half]):
            ws.send_bytes(ws_message(seq, frame))
        pong = _ping(ws)
        assert pong["type"] == "pong"
        assert pong["frame_count"] == half

    session = client.app.state.db.get_session(session_id)
    assert session["status"] == "recording"
    assert session["frame_count"] == half

    # 重连后重发最后 5 帧（重复）+ 剩余帧，服务端去重
    resume = max(0, half - 5)
    with client.websocket_connect(_ws_path(session_id)) as ws:
        sent = 0
        for seq in range(resume, len(frames)):
            ws.send_bytes(ws_message(seq, frames[seq]))
            sent += 1
        pong = _ping(ws)
        assert pong["frame_count"] == len(frames)
        ws.send_json({"type": "end"})
        ack = ws.receive_json()
    assert ack["type"] == "ack"
    assert ack["frames"] == sent
    assert ack["frame_count"] == len(frames)
    assert ack["last_seq"] == len(frames) - 1

    session = client.app.state.db.get_session(session_id)
    assert session["status"] == "done"
    assert session["frame_count"] == len(frames)
    assert session["last_seq"] == len(frames) - 1

    items = client.get("/api/v1/conversations").json()["items"]
    assert len(items) == 1 and items[0]["status"] == "done"
    conversation = client.get(f"/api/v1/conversations/{items[0]['id']}").json()
    assert conversation["segments"]


def test_ws_rejects_bad_token(client):
    session_id = start_session(client)
    try:
        with client.websocket_connect(f"/ws/audio?session_id={session_id}&token=bad") as ws:
            ws.receive_json()
    except Exception:  # noqa: BLE001 - 服务端会直接关闭连接
        pass
    session = client.app.state.db.get_session(session_id)
    assert session["frame_count"] == 0


def test_ws_unknown_session(client):
    try:
        with client.websocket_connect(_ws_path("does-not-exist")) as ws:
            ws.receive_json()
    except Exception:  # noqa: BLE001
        pass


def test_ws_short_binary_messages_ignored(client):
    frames = make_opus_frames(make_pcm(1.0))
    session_id = start_session(client)
    with client.websocket_connect(_ws_path(session_id)) as ws:
        ws.send_bytes(b"\x00\x00")  # 少于 3 字节，应忽略
        for seq, frame in enumerate(frames):
            ws.send_bytes(ws_message(seq, frame))
        ws.send_json({"type": "end"})
        ack = ws.receive_json()
    assert ack["frames"] == len(frames)
    items = client.get("/api/v1/conversations").json()["items"]
    assert len(items) == 1 and items[0]["status"] == "done"
