"""录音会话处理流水线：落盘 → Opus 解码 → VAD → ASR → 摘要 → SQLite。"""
from __future__ import annotations

import logging
import shutil
import threading
from pathlib import Path

from .asr import ASRBase
from .audio import OpusDecoder, normalize_pcm, pcm_duration_ms
from .config import Settings
from .db import Database, utcnow
from .frames import append_frames as store_frames
from .frames import iter_frames
from .llm import LLMClient

logger = logging.getLogger("omi.pipeline")


class SessionNotFound(LookupError):
    pass


class SessionBusy(RuntimeError):
    pass


class Pipeline:
    def __init__(self, settings: Settings, db: Database, asr: ASRBase, llm: LLMClient):
        self.settings = settings
        self.db = db
        self.asr = asr
        self.llm = llm
        self._locks: dict[str, threading.Lock] = {}
        self._locks_guard = threading.Lock()

    # ---------- 写入路径 ----------
    def _lock(self, key: str) -> threading.Lock:
        with self._locks_guard:
            lock = self._locks.get(key)
            if lock is None:
                lock = threading.Lock()
                self._locks[key] = lock
            return lock

    def frames_path(self, session_id: str) -> Path:
        return self.settings.session_audio_dir(session_id) / "frames.bin"

    def append_frames(self, session_id: str, frames: list[tuple[int, bytes]]) -> tuple[int, int]:
        """追加帧并更新 DB 进度，返回 (last_seq, frame_count)。

        请求的序号小于等于已收到序号时视为重复，直接丢弃（断线重连补发场景）。
        允许序号有空洞（BLE 丢包），但空洞会被记入日志。
        """
        session = self.db.get_session(session_id)
        if not session:
            raise SessionNotFound(session_id)
        if session["status"] not in {"recording", "processing"}:
            raise SessionBusy(f"会话已结束: {session['status']}")

        last_seq = int(session["last_seq"])
        frame_count = int(session["frame_count"])
        fresh: list[tuple[int, bytes]] = []
        for seq, payload in frames:
            if seq <= last_seq:
                continue
            if seq > last_seq + 1:
                logger.info(
                    "会话 %s 帧空洞: %s -> %s（丢 %s 帧）",
                    session_id, last_seq, seq, seq - last_seq - 1,
                )
            fresh.append((seq, payload))
            last_seq = seq
            frame_count += 1
            if frame_count > self.settings.max_session_frames:
                raise SessionBusy("会话帧数超过上限，已拒绝继续写入")

        if fresh:
            with self._lock(session_id):
                store_frames(self.frames_path(session_id), fresh)
                self.db.append_session_progress(session_id, last_seq, frame_count)
        return last_seq, frame_count

    # ---------- 处理路径 ----------
    def finalize_session(self, session_id: str) -> dict | None:
        """幂等：已有 done/failed 会话直接返回；并发调用串行化。"""
        session = self.db.get_session(session_id)
        if not session:
            raise SessionNotFound(session_id)
        with self._lock(session_id):
            existing = self.db.get_conversation_by_session(session_id)
            if existing and existing["status"] in {"done", "failed"}:
                # 统一返回带 segments 的完整详情
                return self.db.get_conversation(existing["id"])
            if existing is None:
                conversation = self.db.create_conversation(
                    session_id=session_id,
                    started_at=session["started_at"],
                    duration_ms=int(session["duration_ms"] or 0),
                )
                conversation_id = conversation["id"]
            else:
                conversation_id = existing["id"]
                self.db.clear_segments(conversation_id)
                self.db.update_conversation(
                    conversation_id, status="processing", error=None, summary="", title=""
                )
            job_id = self.db.create_job(session_id, conversation_id)
            self._process(session_id, conversation_id, job_id)
            return self.db.get_conversation(conversation_id)

    def retry_conversation(self, conversation_id: str) -> dict | None:
        conversation = self.db.get_conversation(conversation_id)
        if not conversation:
            return None
        session_id = conversation["session_id"]
        if self.db.get_session(session_id) is None:
            raise SessionNotFound(session_id)
        with self._lock(session_id):
            self.db.clear_segments(conversation_id)
            self.db.update_conversation(
                conversation_id, status="processing", error=None, summary="", title=""
            )
            job_id = self.db.create_job(session_id, conversation_id)
            self._process(session_id, conversation_id, job_id)
        return self.db.get_conversation(conversation_id)

    def _process(self, session_id: str, conversation_id: str, job_id: str) -> None:
        frames = list(iter_frames(self.frames_path(session_id)))
        try:
            if not frames:
                raise RuntimeError("没有收到任何音频帧")
            decoder = OpusDecoder()
            pcm = bytearray()
            for _seq, payload in frames:
                pcm.extend(decoder.decode(payload))
            pcm_bytes = bytes(pcm)
            if not pcm_bytes:
                raise RuntimeError(f"Opus 解码失败（坏帧 {decoder.errors} 个）")

            duration_ms = pcm_duration_ms(pcm_bytes)
            self.db.mark_session(
                session_id, "processing", ended_at=utcnow(), duration_ms=duration_ms
            )
            self.db.update_conversation(conversation_id, duration_ms=duration_ms)

            # 音量偏小的录音先放大到合适电平，再整段交给 ASR（whisper 自带时间戳分段）
            pcm_for_asr = normalize_pcm(pcm_bytes)
            segments = self.asr.transcribe_segments(pcm_for_asr, self.settings.language)
            texts: list[str] = []
            seq = 0
            for segment in segments:
                text = _normalize_text(segment.get("text") or "", self.settings.language)
                if not text:
                    continue
                start_ms = int(segment.get("start_ms") or 0)
                end_ms = max(start_ms, int(segment.get("end_ms") or start_ms))
                self.db.add_segment(conversation_id, seq, start_ms, end_ms, text)
                texts.append(text)
                seq += 1

            transcript = "\n".join(texts).strip()
            meta = self.llm.summarize(transcript)
            self.db.update_conversation(
                conversation_id,
                title=meta["title"],
                summary=meta["summary"],
                action_items=meta["action_items"],
                status="done",
                error=None,
            )
            for item in meta.get("action_items") or []:
                text = str(item).strip()
                if text and not self.db.todo_text_exists(text):
                    self.db.create_todo(text, source="ai", conversation_id=conversation_id)
            self.db.mark_session(session_id, "done", duration_ms=duration_ms)
            self.db.update_job(job_id, "done")
            logger.info(
                "会话处理完成 %s：%s 帧，%s 段，%s ms",
                session_id, len(frames), len(texts), duration_ms,
            )
            if not self.settings.audio_keep:
                self._purge_audio(session_id)
        except Exception as exc:  # noqa: BLE001 - 失败要落库，保留音频以便重试
            logger.exception("会话处理失败 %s", session_id)
            message = str(exc)[:500]
            self.db.update_conversation(conversation_id, status="failed", error=message)
            self.db.mark_session(session_id, "failed", error=message)
            self.db.update_job(job_id, "failed", message)

    # ---------- 维护 ----------
    def _purge_audio(self, session_id: str) -> None:
        shutil.rmtree(self.settings.session_audio_dir(session_id), ignore_errors=True)
        self.db.mark_audio_purged(session_id)

    def apply_retention(self) -> int:
        purged = 0
        for session in self.db.expired_sessions(self.settings.retention_days):
            self._purge_audio(session["id"])
            purged += 1
        if purged:
            logger.info("按保留策略清理了 %s 个会话音频", purged)
        return purged

    def recover_pending(self) -> int:
        """服务重启后把 pending/processing 的任务重跑一遍。"""
        recovered = 0
        for job in self.db.list_jobs(limit=50):
            if job["status"] not in {"pending", "processing"}:
                continue
            conversation = self.db.get_conversation(job["conversation_id"]) if job["conversation_id"] else None
            if conversation and conversation["status"] in {"done", "failed"}:
                continue
            session = self.db.get_session(job["session_id"]) if job["session_id"] else None
            if not session:
                continue
            try:
                self.retry_conversation(job["conversation_id"])
                recovered += 1
            except Exception:  # noqa: BLE001
                logger.exception("恢复任务失败: %s", job["id"])
        return recovered


def _normalize_text(text: str, language: str) -> str:
    """去掉多余空白；中文统一转简体，避免模型输出繁体。"""
    cleaned = " ".join(str(text).replace("\r", "\n").split()).strip()
    if not cleaned:
        return ""
    if (language or "").lower().startswith("zh"):
        try:
            import zhconv  # 纯 Python 依赖，失败时不影响主流程

            cleaned = zhconv.convert(cleaned, "zh-cn")
        except Exception:  # noqa: BLE001
            pass
    return cleaned
