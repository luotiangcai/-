"""omi-lite 后端入口。

启动：
    uvicorn app.main:app --host 127.0.0.1 --port 8787
或使用 run_local.sh（自动装依赖 + 读 .env）。
"""
from __future__ import annotations

import logging
from contextlib import asynccontextmanager

from fastapi import FastAPI

from .api import audio_ws, router
from .asr import ASRError, build_asr
from .config import Settings, get_settings
from .db import Database
from .llm import LLMClient
from .pipeline import Pipeline

VERSION = "0.1.0"

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s",
)


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or get_settings()
    settings.ensure_dirs()

    db = Database(settings.db_path)
    db.init()

    asr = build_asr(settings)
    try:
        asr.check()
    except ASRError as exc:
        logging.getLogger("omi.main").warning("ASR 配置检查失败，转写会报错: %s", exc)

    llm = LLMClient(settings)
    pipeline = Pipeline(settings, db, asr, llm)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        pipeline.apply_retention()
        try:
            recovered = pipeline.recover_pending()
            if recovered:
                logging.getLogger("omi.main").info("恢复了 %s 个未完成任务", recovered)
        except Exception:  # noqa: BLE001 - 恢复失败不阻止启动
            logging.getLogger("omi.main").exception("启动恢复失败")
        yield

    app = FastAPI(title="omi-lite", version=VERSION, lifespan=lifespan)
    app.state.settings = settings
    app.state.db = db
    app.state.asr = asr
    app.state.llm = llm
    app.state.pipeline = pipeline
    app.state.version = VERSION
    app.include_router(router)
    app.add_api_websocket_route("/ws/audio", audio_ws)
    return app


app = create_app()
