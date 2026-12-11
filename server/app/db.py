"""SQLite 数据层：单用户、无外部数据库。

表：devices / sessions / conversations / segments / jobs，外加 segments_fts（全文检索）。
"""
from __future__ import annotations

import json
import sqlite3
import uuid
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any, Iterator, Optional

SCHEMA = """
CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    name TEXT,
    model TEXT,
    firmware TEXT,
    last_seen TEXT
);

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY,
    device_name TEXT NOT NULL DEFAULT '',
    firmware TEXT NOT NULL DEFAULT '',
    started_at TEXT NOT NULL,
    ended_at TEXT,
    status TEXT NOT NULL DEFAULT 'recording',
    last_seq INTEGER NOT NULL DEFAULT -1,
    frame_count INTEGER NOT NULL DEFAULT 0,
    duration_ms INTEGER,
    audio_purged INTEGER NOT NULL DEFAULT 0,
    error TEXT
);

CREATE TABLE IF NOT EXISTS conversations (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL DEFAULT '',
    summary TEXT NOT NULL DEFAULT '',
    action_items TEXT NOT NULL DEFAULT '[]',
    started_at TEXT NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'processing',
    error TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS segments (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    conversation_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    start_ms INTEGER NOT NULL,
    end_ms INTEGER NOT NULL,
    text TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_segments_conversation ON segments(conversation_id, seq);

CREATE TABLE IF NOT EXISTS todos (
    id TEXT PRIMARY KEY,
    text TEXT NOT NULL,
    done INTEGER NOT NULL DEFAULT 0,
    source TEXT NOT NULL DEFAULT 'manual',
    conversation_id TEXT,
    due_at TEXT,
    created_at TEXT NOT NULL,
    done_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_todos_done ON todos(done, created_at);

CREATE TABLE IF NOT EXISTS jobs (
    id TEXT PRIMARY KEY,
    kind TEXT NOT NULL DEFAULT 'process_session',
    session_id TEXT,
    conversation_id TEXT,
    status TEXT NOT NULL DEFAULT 'pending',
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
"""

FTS_SCHEMA_TRIGRAM = (
    "CREATE VIRTUAL TABLE IF NOT EXISTS segments_fts USING fts5("
    "text, conversation_id UNINDEXED, start_ms UNINDEXED, tokenize='trigram')"
)


def utcnow() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def new_id() -> str:
    return str(uuid.uuid4())


class Database:
    def __init__(self, path: Path):
        self.path = Path(path)

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(self.path, timeout=15)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA synchronous=NORMAL")
        try:
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    def init(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self.connect() as conn:
            conn.executescript(SCHEMA)
            try:
                conn.execute(FTS_SCHEMA_TRIGRAM)
            except sqlite3.OperationalError:
                # 老版本 SQLite 没有 trigram，退回 unicode61
                conn.execute(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS segments_fts USING fts5("
                    "text, conversation_id UNINDEXED, start_ms UNINDEXED)"
                )

    # ---------- devices ----------
    def upsert_device(self, name: str, model: str = "", firmware: str = "") -> str:
        device_id = name or "unknown"
        with self.connect() as conn:
            conn.execute(
                """INSERT INTO devices(id, name, model, firmware, last_seen)
                   VALUES(?,?,?,?,?)
                   ON CONFLICT(id) DO UPDATE SET
                     model=excluded.model, firmware=excluded.firmware, last_seen=excluded.last_seen""",
                (device_id, name, model, firmware, utcnow()),
            )
        return device_id

    def list_devices(self) -> list[dict]:
        with self.connect() as conn:
            rows = conn.execute("SELECT * FROM devices ORDER BY last_seen DESC").fetchall()
        return [dict(r) for r in rows]

    # ---------- sessions ----------
    def create_session(self, device_name: str = "", firmware: str = "") -> dict:
        session_id = new_id()
        started_at = utcnow()
        with self.connect() as conn:
            conn.execute(
                "INSERT INTO sessions(id, device_name, firmware, started_at, status) VALUES(?,?,?,?,?)",
                (session_id, device_name, firmware, started_at, "recording"),
            )
        return {"session_id": session_id, "started_at": started_at}

    def get_session(self, session_id: str) -> Optional[dict]:
        with self.connect() as conn:
            row = conn.execute("SELECT * FROM sessions WHERE id=?", (session_id,)).fetchone()
        return dict(row) if row else None

    def append_session_progress(self, session_id: str, last_seq: int, frame_count: int) -> None:
        with self.connect() as conn:
            conn.execute(
                "UPDATE sessions SET last_seq=?, frame_count=? WHERE id=?",
                (last_seq, frame_count, session_id),
            )

    def mark_session(self, session_id: str, status: str, *, ended_at: str | None = None,
                     duration_ms: int | None = None, error: str | None = None) -> None:
        with self.connect() as conn:
            conn.execute(
                "UPDATE sessions SET status=?, ended_at=COALESCE(?, ended_at), "
                "duration_ms=COALESCE(?, duration_ms), error=? WHERE id=?",
                (status, ended_at, duration_ms, error, session_id),
            )

    # ---------- conversations ----------
    def get_conversation_by_session(self, session_id: str) -> Optional[dict]:
        with self.connect() as conn:
            row = conn.execute(
                "SELECT * FROM conversations WHERE session_id=?", (session_id,)
            ).fetchone()
        return self._conversation_row(row) if row else None

    def create_conversation(self, session_id: str, started_at: str, duration_ms: int = 0) -> dict:
        conversation_id = new_id()
        created_at = utcnow()
        with self.connect() as conn:
            conn.execute(
                "INSERT INTO conversations(id, session_id, started_at, duration_ms, status, created_at) "
                "VALUES(?,?,?,?,?,?)",
                (conversation_id, session_id, started_at, duration_ms, "processing", created_at),
            )
        return {"id": conversation_id, "session_id": session_id, "status": "processing"}

    def update_conversation(self, conversation_id: str, **fields: Any) -> None:
        allowed = {"title", "summary", "action_items", "status", "error", "duration_ms"}
        updates = {k: v for k, v in fields.items() if k in allowed}
        if not updates:
            return
        if "action_items" in updates and not isinstance(updates["action_items"], str):
            updates["action_items"] = json.dumps(updates["action_items"], ensure_ascii=False)
        columns = ", ".join(f"{k}=?" for k in updates)
        with self.connect() as conn:
            conn.execute(
                f"UPDATE conversations SET {columns} WHERE id=?",
                (*updates.values(), conversation_id),
            )

    def add_segment(self, conversation_id: str, seq: int, start_ms: int, end_ms: int, text: str) -> int:
        with self.connect() as conn:
            cur = conn.execute(
                "INSERT INTO segments(conversation_id, seq, start_ms, end_ms, text) VALUES(?,?,?,?,?)",
                (conversation_id, seq, start_ms, end_ms, text),
            )
            segment_id = int(cur.lastrowid)
            conn.execute(
                "INSERT INTO segments_fts(rowid, text, conversation_id, start_ms) VALUES(?,?,?,?)",
                (segment_id, text, conversation_id, start_ms),
            )
        return segment_id

    def get_conversation(self, conversation_id: str) -> Optional[dict]:
        with self.connect() as conn:
            row = conn.execute("SELECT * FROM conversations WHERE id=?", (conversation_id,)).fetchone()
            if not row:
                return None
            segments = conn.execute(
                "SELECT seq, start_ms, end_ms, text FROM segments WHERE conversation_id=? ORDER BY seq",
                (conversation_id,),
            ).fetchall()
        data = self._conversation_row(row)
        data["segments"] = [dict(s) for s in segments]
        return data

    def list_conversations(
        self, limit: int = 50, since: str | None = None, until: str | None = None
    ) -> list[dict]:
        clauses = []
        params: list = []
        if since:
            clauses.append("started_at >= ?")
            params.append(since)
        if until:
            clauses.append("started_at < ?")
            params.append(until)
        where = (" WHERE " + " AND ".join(clauses)) if clauses else ""
        params.append(limit)
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT id, session_id, title, summary, started_at, duration_ms, status, error, created_at "
                "FROM conversations" + where + " ORDER BY started_at DESC, id DESC LIMIT ?",
                tuple(params),
            ).fetchall()
        return [self._conversation_row(r) for r in rows]

    def clear_segments(self, conversation_id: str) -> None:
        with self.connect() as conn:
            segment_ids = [
                r[0] for r in conn.execute(
                    "SELECT id FROM segments WHERE conversation_id=?", (conversation_id,)
                ).fetchall()
            ]
            for segment_id in segment_ids:
                conn.execute("DELETE FROM segments_fts WHERE rowid=?", (segment_id,))
            conn.execute("DELETE FROM segments WHERE conversation_id=?", (conversation_id,))

    def delete_conversation(self, conversation_id: str) -> bool:
        with self.connect() as conn:
            exists = conn.execute(
                "SELECT 1 FROM conversations WHERE id=?", (conversation_id,)
            ).fetchone()
            if not exists:
                return False
            segment_ids = [
                r[0] for r in conn.execute(
                    "SELECT id FROM segments WHERE conversation_id=?", (conversation_id,)
                ).fetchall()
            ]
            for segment_id in segment_ids:
                conn.execute("DELETE FROM segments_fts WHERE rowid=?", (segment_id,))
            conn.execute("DELETE FROM segments WHERE conversation_id=?", (conversation_id,))
            conn.execute("DELETE FROM conversations WHERE id=?", (conversation_id,))
        return True

    def search(self, query: str, limit: int = 20) -> list[dict]:
        query = (query or "").strip()
        if not query:
            return []
        rows: list[sqlite3.Row] = []
        with self.connect() as conn:
            if len(query) >= 3:
                fts_query = '"' + query.replace('"', '""') + '"'
                try:
                    rows = conn.execute(
                        "SELECT conversation_id, start_ms, text FROM segments_fts "
                        "WHERE segments_fts MATCH ? ORDER BY rank LIMIT ?",
                        (fts_query, limit),
                    ).fetchall()
                except sqlite3.OperationalError:
                    rows = []
            if not rows:
                like = f"%{query}%"
                rows = conn.execute(
                    "SELECT conversation_id, start_ms, text FROM segments "
                    "WHERE text LIKE ? ORDER BY start_ms LIMIT ?",
                    (like, limit),
                ).fetchall()
            results = []
            for row in rows:
                conv = conn.execute(
                    "SELECT id, title FROM conversations WHERE id=?", (row["conversation_id"],)
                ).fetchone()
                if not conv:
                    continue
                results.append(
                    {
                        "conversation_id": conv["id"],
                        "title": conv["title"],
                        "snippet": row["text"],
                        "start_ms": row["start_ms"],
                    }
                )
        return results

    def conversation_context(self, limit: int = 5, max_chars: int = 6000) -> str:
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT c.title, c.summary, c.started_at FROM conversations c "
                "WHERE c.status='done' ORDER BY c.started_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
        parts = []
        for row in rows:
            parts.append(f"- {row['started_at']} {row['title']}: {row['summary']}")
        return "\n".join(parts)[:max_chars]

    def recent_sources(self, limit: int = 3) -> list[dict]:
        """没有命中检索词时，用最近几段录音作为问答出处。"""
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT id, title, summary FROM conversations WHERE status='done' "
                "ORDER BY started_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
        return [
            {
                "conversation_id": row["id"],
                "title": row["title"],
                "snippet": (row["summary"] or "")[:200],
                "start_ms": None,
            }
            for row in rows
        ]

    # ---------- jobs ----------
    def create_job(self, session_id: str, conversation_id: str) -> str:
        job_id = new_id()
        now = utcnow()
        with self.connect() as conn:
            conn.execute(
                "INSERT INTO jobs(id, kind, session_id, conversation_id, status, created_at, updated_at) "
                "VALUES(?,?,?,?,?,?,?)",
                (job_id, "process_session", session_id, conversation_id, "pending", now, now),
            )
        return job_id

    def update_job(self, job_id: str, status: str, error: str | None = None) -> None:
        with self.connect() as conn:
            conn.execute(
                "UPDATE jobs SET status=?, last_error=?, attempts=attempts+1, updated_at=? WHERE id=?",
                (status, error, utcnow(), job_id),
            )

    def get_job(self, job_id: str) -> Optional[dict]:
        with self.connect() as conn:
            row = conn.execute("SELECT * FROM jobs WHERE id=?", (job_id,)).fetchone()
        return dict(row) if row else None

    def list_jobs(self, limit: int = 50) -> list[dict]:
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM jobs ORDER BY created_at DESC LIMIT ?", (limit,)
            ).fetchall()
        return [dict(r) for r in rows]

    # ---------- retention ----------
    def expired_sessions(self, retention_days: int) -> list[dict]:
        cutoff = (datetime.now(timezone.utc) - timedelta(days=max(0, retention_days))).isoformat(
            timespec="seconds"
        )
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM sessions WHERE audio_purged=0 AND started_at < ?", (cutoff,)
            ).fetchall()
        return [dict(r) for r in rows]

    def mark_audio_purged(self, session_id: str) -> None:
        with self.connect() as conn:
            conn.execute("UPDATE sessions SET audio_purged=1 WHERE id=?", (session_id,))

    # ---------- todos ----------
    def create_todo(
        self,
        text: str,
        source: str = "manual",
        conversation_id: str | None = None,
        due_at: str | None = None,
    ) -> dict:
        todo_id = new_id()
        created_at = utcnow()
        with self.connect() as conn:
            conn.execute(
                "INSERT INTO todos(id, text, done, source, conversation_id, due_at, created_at) "
                "VALUES(?,?,?,?,?,?,?)",
                (todo_id, text.strip(), 0, source, conversation_id, due_at, created_at),
            )
        return self.get_todo(todo_id) or {}

    def get_todo(self, todo_id: str) -> dict | None:
        with self.connect() as conn:
            row = conn.execute("SELECT * FROM todos WHERE id=?", (todo_id,)).fetchone()
        return self._todo_row(row) if row else None

    def list_todos(self, status: str = "all", limit: int = 200) -> list[dict]:
        clause = ""
        if status == "open":
            clause = " WHERE done=0"
        elif status == "done":
            clause = " WHERE done=1"
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM todos" + clause + " ORDER BY done ASC, created_at DESC LIMIT ?",
                (limit,),
            ).fetchall()
        return [self._todo_row(r) for r in rows]

    def set_todo_done(self, todo_id: str, done: bool) -> dict | None:
        with self.connect() as conn:
            if done:
                conn.execute(
                    "UPDATE todos SET done=1, done_at=? WHERE id=?", (utcnow(), todo_id)
                )
            else:
                conn.execute(
                    "UPDATE todos SET done=0, done_at=NULL WHERE id=?", (todo_id,)
                )
        return self.get_todo(todo_id)

    def delete_todo(self, todo_id: str) -> bool:
        with self.connect() as conn:
            cursor = conn.execute("DELETE FROM todos WHERE id=?", (todo_id,))
            return cursor.rowcount > 0

    def todo_stats(self) -> dict:
        with self.connect() as conn:
            row = conn.execute(
                "SELECT COUNT(*) AS total, "
                "SUM(CASE WHEN done=0 THEN 1 ELSE 0 END) AS open_count, "
                "SUM(CASE WHEN done=1 THEN 1 ELSE 0 END) AS done_count FROM todos"
            ).fetchone()
        return {
            "open": int(row["open_count"] or 0),
            "done": int(row["done_count"] or 0),
            "total": int(row["total"] or 0),
        }

    def recent_segment_texts(self, days: int = 7, limit: int = 500) -> list[str]:
        cutoff = (datetime.now(timezone.utc) - timedelta(days=max(1, days))).isoformat(
            timespec="seconds"
        )
        with self.connect() as conn:
            rows = conn.execute(
                "SELECT s.text FROM segments s JOIN conversations c ON c.id = s.conversation_id "
                "WHERE c.started_at >= ? ORDER BY c.started_at DESC, s.seq ASC LIMIT ?",
                (cutoff, limit),
            ).fetchall()
        return [row["text"] for row in rows if row["text"]]

    def todo_text_exists(self, text: str) -> bool:
        with self.connect() as conn:
            row = conn.execute("SELECT 1 FROM todos WHERE text=?", (text,)).fetchone()
        return row is not None

    # ---------- weekly summary ----------
    def weekly_summary(self, days: int = 7, offset_minutes: int = 0) -> dict:
        days = max(1, min(int(days), 31))
        tz = timezone(timedelta(minutes=int(offset_minutes)))
        now_local = datetime.now(tz)
        end_local = datetime.combine(
            now_local.date() + timedelta(days=1), datetime.min.time(), tzinfo=tz
        )
        start_local = end_local - timedelta(days=days)
        start_utc = start_local.astimezone(timezone.utc).isoformat(timespec="seconds")
        end_utc = end_local.astimezone(timezone.utc).isoformat(timespec="seconds")

        with self.connect() as conn:
            rows = conn.execute(
                "SELECT title, started_at, duration_ms, status FROM conversations "
                "WHERE started_at >= ? AND started_at < ? ORDER BY started_at ASC",
                (start_utc, end_utc),
            ).fetchall()

        per_day_map = {
            (start_local + timedelta(days=index)).date().isoformat(): {"sessions": 0, "duration_ms": 0}
            for index in range(days)
        }
        total_duration = 0
        longest = None
        for row in rows:
            try:
                local_dt = datetime.fromisoformat(row["started_at"]).astimezone(tz)
            except (ValueError, TypeError):
                continue
            day_key = local_dt.date().isoformat()
            if day_key in per_day_map:
                per_day_map[day_key]["sessions"] += 1
                per_day_map[day_key]["duration_ms"] += int(row["duration_ms"] or 0)
            duration = int(row["duration_ms"] or 0)
            total_duration += duration
            if longest is None or duration > int(longest["duration_ms"] or 0):
                longest = row

        return {
            "start": start_local.isoformat(timespec="seconds"),
            "end": end_local.isoformat(timespec="seconds"),
            "sessions": len(rows),
            "duration_ms": total_duration,
            "per_day": [
                {"date": day, "sessions": value["sessions"], "duration_ms": value["duration_ms"]}
                for day, value in per_day_map.items()
            ],
            "todos": self.todo_stats(),
            "longest": {
                "title": (longest["title"] if longest else ""),
                "duration_ms": int(longest["duration_ms"] or 0) if longest else 0,
            },
        }

    # ---------- helpers ----------
    @staticmethod
    def _todo_row(row: sqlite3.Row) -> dict:
        data = dict(row)
        data["done"] = bool(data.get("done"))
        return data

    @staticmethod
    def _conversation_row(row: sqlite3.Row) -> dict:
        data = dict(row)
        try:
            data["action_items"] = json.loads(data.get("action_items") or "[]")
        except (json.JSONDecodeError, TypeError):
            data["action_items"] = []
        return data
