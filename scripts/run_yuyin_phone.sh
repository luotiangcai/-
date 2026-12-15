#!/usr/bin/env bash
# 在手机上启动 Yuyin 服务端：ASR(127.0.0.1:4411) + 主服务(127.0.0.1:4450)
# 仅用 SenseVoice 快引擎（config.json 里 engine=fast），不加载 Qwen3-ASR。
set -uo pipefail
ROOT=/root/workspace/yuyin
cd "$ROOT" || exit 1
if [ ! -x .venv/bin/python ]; then
  echo "缺少 $ROOT/.venv —— 先在 yuyin 目录执行: python3 -m venv .venv && .venv/bin/pip install aiohttp numpy sherpa-onnx qrcode"
  exit 1
fi
mkdir -p /root/workspace/yuyin-data
ASR_PID=""
cleanup() { [ -n "$ASR_PID" ] && kill "$ASR_PID" 2>/dev/null; }
trap cleanup EXIT INT TERM
.venv/bin/python asr/server.py &
ASR_PID=$!
sleep 2
.venv/bin/python server/yuyin_server.py
