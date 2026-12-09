#!/usr/bin/env bash
# 本地/手机 Ubuntu 一键启动后端（proot 环境可用）。
set -euo pipefail

cd "$(dirname "$0")/.."

PYTHON="${PYTHON:-python3}"
VENV_DIR="${VENV_DIR:-.venv}"

if [ ! -x "$VENV_DIR/bin/python" ]; then
  echo "==> 创建虚拟环境 $VENV_DIR"
  "$PYTHON" -m venv "$VENV_DIR"
fi
if ! "$VENV_DIR/bin/python" -c "import fastapi, av" >/dev/null 2>&1; then
  echo "==> 安装依赖"
  "$VENV_DIR/bin/pip" install -q -r server/requirements.txt
fi

if [ ! -f server/.env ]; then
  echo "==> 未找到 server/.env，使用 .env.example 生成（记得改 SERVER_TOKEN）"
  cp server/.env.example server/.env
fi

HOST="${HOST:-127.0.0.1}"
PORT="${PORT:-8787}"
cd server
exec ../"$VENV_DIR"/bin/python -m uvicorn app.main:app --host "$HOST" --port "$PORT"
