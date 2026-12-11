"""REST + WebSocket 接口。"""
from __future__ import annotations

import json
import logging
from typing import Any

from fastapi import (
    APIRouter,
    Depends,
    HTTPException,
    Query,
    Request,
    WebSocket,
    WebSocketDisconnect,
)
from fastapi.concurrency import run_in_threadpool
from pydantic import BaseModel, Field

from .auth import check_ws_token, require_auth
from .todo_extract import extract_todo_candidates

logger = logging.getLogger("omi.api")

router = APIRouter(prefix="/api/v1", dependencies=[Depends(require_auth)])


class SessionCreate(BaseModel):
    device_name: str = Field(default="Omi", max_length=120)
    firmware: str = Field(default="", max_length=120)
    model: str = Field(default="", max_length=120)


class ChatRequest(BaseModel):
    question: str = Field(min_length=1, max_length=2000)


class TodoCreate(BaseModel):
    text: str = Field(min_length=1, max_length=200)
    due_at: str | None = None


class TodoUpdate(BaseModel):
    done: bool


# ----------------------------- 基建 -----------------------------
@router.get("/health")
def health(request: Request) -> dict[str, Any]:
    state = request.app.state
    return {
        "status": "ok",
        "version": state.version,
        "asr": state.settings.asr_provider,
        "llm": "configured" if state.llm.enabled else "mock",
        "retention_days": state.settings.retention_days,
    }


# ----------------------------- 会话录制 -----------------------------
@router.post("/sessions")
def create_session(request: Request, body: SessionCreate | None = None) -> dict[str, Any]:
    body = body or SessionCreate()
    state = request.app.state
    device_id = state.db.upsert_device(body.device_name, body.model, body.firmware)
    session = state.db.create_session(device_name=body.device_name, firmware=body.firmware)
    return {**session, "device_id": device_id}


@router.post("/sessions/{session_id}/end")
async def end_session(request: Request, session_id: str) -> dict[str, Any]:
    state = request.app.state
    session = state.db.get_session(session_id)
    if not session:
        raise HTTPException(status_code=404, detail="session not found")
    conversation = await run_in_threadpool(state.pipeline.finalize_session, session_id)
    if conversation is None:
        raise HTTPException(status_code=500, detail="failed to finalize session")
    return {"conversation_id": conversation["id"], "status": conversation["status"]}


# ----------------------------- 会话列表 / 详情 -----------------------------
@router.get("/conversations")
def list_conversations(
    request: Request,
    limit: int = Query(default=50, ge=1, le=500),
    since: str | None = Query(default=None),
    until: str | None = Query(default=None),
) -> dict[str, Any]:
    items = request.app.state.db.list_conversations(limit, since=since, until=until)
    return {"items": items, "next_cursor": None}


@router.get("/conversations/{conversation_id}")
def get_conversation(request: Request, conversation_id: str) -> dict[str, Any]:
    conversation = request.app.state.db.get_conversation(conversation_id)
    if not conversation:
        raise HTTPException(status_code=404, detail="conversation not found")
    return conversation


@router.delete("/conversations/{conversation_id}")
def delete_conversation(request: Request, conversation_id: str) -> dict[str, Any]:
    state = request.app.state
    conversation = state.db.get_conversation(conversation_id)
    if not conversation:
        raise HTTPException(status_code=404, detail="conversation not found")
    state.db.delete_conversation(conversation_id)
    state.pipeline._purge_audio(conversation["session_id"])  # noqa: SLF001
    return {"deleted": True}


@router.post("/conversations/{conversation_id}/retry")
async def retry_conversation(request: Request, conversation_id: str) -> dict[str, Any]:
    state = request.app.state
    conversation = state.db.get_conversation(conversation_id)
    if not conversation:
        raise HTTPException(status_code=404, detail="conversation not found")
    try:
        updated = await run_in_threadpool(state.pipeline.retry_conversation, conversation_id)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=500, detail=str(exc)) from exc
    return {"status": updated["status"] if updated else "failed"}


# ----------------------------- 待办 -----------------------------
@router.get("/todos")
def list_todos(
    request: Request,
    status: str = Query(default="all", pattern="^(all|open|done)$"),
    limit: int = Query(default=200, ge=1, le=500),
) -> dict[str, Any]:
    return {"items": request.app.state.db.list_todos(status, limit)}


@router.post("/todos")
def create_todo(request: Request, body: TodoCreate) -> dict[str, Any]:
    return request.app.state.db.create_todo(body.text, source="manual", due_at=body.due_at)


@router.patch("/todos/{todo_id}")
def update_todo(request: Request, todo_id: str, body: TodoUpdate) -> dict[str, Any]:
    todo = request.app.state.db.set_todo_done(todo_id, body.done)
    if todo is None:
        raise HTTPException(status_code=404, detail="todo not found")
    return todo


@router.delete("/todos/{todo_id}")
def delete_todo(request: Request, todo_id: str) -> dict[str, Any]:
    if not request.app.state.db.delete_todo(todo_id):
        raise HTTPException(status_code=404, detail="todo not found")
    return {"deleted": True}


@router.post("/todos/extract")
def extract_todos(
    request: Request, days: int = Query(default=7, ge=1, le=90)
) -> dict[str, Any]:
    state = request.app.state
    texts = state.db.recent_segment_texts(days)
    candidates = extract_todo_candidates(texts)
    created: list[dict] = []
    for candidate in candidates:
        if state.db.todo_text_exists(candidate):
            continue
        created.append(state.db.create_todo(candidate, source="rule"))
    return {"created": len(created), "items": created}


# ----------------------------- 总结 / 统计 -----------------------------
@router.get("/summary/weekly")
def weekly_summary(
    request: Request,
    days: int = Query(default=7, ge=1, le=31),
    offset_minutes: int = Query(default=0, ge=-720, le=840),
) -> dict[str, Any]:
    return request.app.state.db.weekly_summary(days=days, offset_minutes=offset_minutes)


# ----------------------------- 搜索 / 问答 -----------------------------
@router.get("/search")
def search(
    request: Request,
    q: str = Query(min_length=1, max_length=200),
    limit: int = Query(default=20, ge=1, le=100),
) -> dict[str, Any]:
    items = request.app.state.db.search(q, limit)
    return {"items": items}


@router.post("/chat")
def chat(request: Request, body: ChatRequest) -> dict[str, Any]:
    state = request.app.state
    context = state.db.conversation_context()
    matches = state.db.search(body.question, limit=5)
    if not matches:
        matches = state.db.recent_sources(limit=3)
    if matches:
        context += "\n\n【检索到的片段】\n" + "\n".join(
            f"- {item['title']}: {item['snippet']}" for item in matches
        )
    try:
        answer = state.llm.answer(body.question, context)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=502, detail=f"LLM 调用失败: {exc}") from exc
    return {"answer": answer, "sources": matches}


# ----------------------------- 设备 / 任务 -----------------------------
@router.get("/devices")
def list_devices(request: Request) -> dict[str, Any]:
    return {"items": request.app.state.db.list_devices()}


@router.get("/jobs")
def list_jobs(request: Request, limit: int = Query(default=50, ge=1, le=200)) -> dict[str, Any]:
    return {"items": request.app.state.db.list_jobs(limit)}


@router.post("/jobs/{job_id}/retry")
async def retry_job(request: Request, job_id: str) -> dict[str, Any]:
    state = request.app.state
    job = state.db.get_job(job_id)
    if not job:
        raise HTTPException(status_code=404, detail="job not found")
    if not job["conversation_id"]:
        raise HTTPException(status_code=400, detail="job has no conversation")
    updated = await run_in_threadpool(state.pipeline.retry_conversation, job["conversation_id"])
    return {"status": updated["status"] if updated else "failed"}


# ----------------------------- WebSocket 音频上传 -----------------------------
async def audio_ws(websocket: WebSocket) -> None:
    state = websocket.app.state
    if not check_ws_token(websocket, state.settings):
        await websocket.close(code=4401)
        return
    session_id = websocket.query_params.get("session_id") or ""
    session = state.db.get_session(session_id)
    if not session:
        await websocket.close(code=4404)
        return
    await websocket.accept()

    pipeline = state.pipeline
    pending: list[tuple[int, bytes]] = []
    ended = False
    accepted = 0
    try:
        while True:
            message = await websocket.receive()
            if message["type"] == "websocket.disconnect":
                break
            data = message.get("bytes")
            if data is not None:
                if len(data) < 3:
                    continue
                seq = int.from_bytes(data[:2], "little")
                pending.append((seq, data[2:]))
                accepted += 1
                if len(pending) >= 10:
                    await run_in_threadpool(pipeline.append_frames, session_id, pending)
                    pending.clear()
                continue
            text = message.get("text")
            if text:
                try:
                    payload = json.loads(text)
                except json.JSONDecodeError:
                    continue
                if payload.get("type") == "end":
                    ended = True
                    break
                if payload.get("type") == "ping":
                    # 调试/测试用：强制 flush 并返回已接收帧数
                    if pending:
                        await run_in_threadpool(pipeline.append_frames, session_id, pending)
                        pending.clear()
                    session = state.db.get_session(session_id) or {}
                    try:
                        await websocket.send_text(
                            json.dumps(
                                {
                                    "type": "pong",
                                    "frames": accepted,
                                    "frame_count": int(session.get("frame_count") or 0),
                                }
                            )
                        )
                    except Exception:  # noqa: BLE001
                        pass
    except WebSocketDisconnect:
        ended = False
    except Exception as exc:  # noqa: BLE001 - 会话上限等错误
        logger.warning("WS 收流异常 %s: %s", session_id, exc)
        try:
            await websocket.close(code=4409)
        except Exception:  # noqa: BLE001
            pass
        return
    finally:
        if pending:
            try:
                await run_in_threadpool(pipeline.append_frames, session_id, pending)
            except Exception:  # noqa: BLE001
                logger.exception("收尾写入帧失败 %s", session_id)

    if not ended:
        # 客户端掉线（非正常结束）：保留会话，等待 App 重连续传
        try:
            await websocket.close()
        except Exception:  # noqa: BLE001
            pass
        return

    try:
        final = state.db.get_session(session_id) or {}
        await websocket.send_text(
            json.dumps(
                {
                    "type": "ack",
                    # frames: 本次连接收到的二进制消息数（含被去重的重复帧）
                    "frames": accepted,
                    # frame_count / last_seq: 服务端该会话已落盘的去重帧数与最大序号
                    "frame_count": int(final.get("frame_count") or 0),
                    "last_seq": int(final.get("last_seq") or -1),
                }
            )
        )
    except Exception:  # noqa: BLE001
        pass
    try:
        conversation = await run_in_threadpool(pipeline.finalize_session, session_id)
        logger.info("WS 会话完成 %s -> %s", session_id, conversation["id"] if conversation else None)
    except Exception:  # noqa: BLE001
        logger.exception("WS 结束处理失败 %s", session_id)
    try:
        await websocket.close()
    except Exception:  # noqa: BLE001
        pass
