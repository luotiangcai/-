#!/usr/bin/env bash
# 安装本地 whisper.cpp（VPS / 手机 proot Ubuntu 均可）。
#
# 用法：
#   bash scripts/install_whisper_cpp.sh            # 默认 tiny 模型（~75MB）
#   bash scripts/install_whisper_cpp.sh small      # 中文推荐 small（~466MB，需 2GB+ 内存）
#   bash scripts/install_whisper_cpp.sh medium
#
# 完成后在 server/.env 里设置：
#   ASR_PROVIDER=whisper_cpp
#   WHISPER_CPP_BIN=<项目根>/models/whisper.cpp/build/bin/whisper-cli
#   WHISPER_CPP_MODEL=<项目根>/models/ggml-small.bin
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODEL_NAME="${1:-tiny}"
MODELS_DIR="$ROOT/models"
WHISPER_DIR="$MODELS_DIR/whisper.cpp"
MODEL_PATH="$MODELS_DIR/ggml-${MODEL_NAME}.bin"
PYTHON="${PYTHON:-python3}"

mkdir -p "$MODELS_DIR"

if [ ! -d "$WHISPER_DIR/.git" ]; then
  echo "==> 克隆 whisper.cpp"
  git clone --depth 1 https://github.com/ggml-org/whisper.cpp.git "$WHISPER_DIR"
else
  echo "==> reuse 已有 whisper.cpp 源码"
fi

if ! command -v cmake >/dev/null 2>&1; then
  echo "==> 安装 cmake（pip 预编译版）"
  "$PYTHON" -m pip install --user --quiet cmake
  export PATH="$HOME/.local/bin:$PATH"
fi

echo "==> 编译 whisper.cpp（8 线程，几分钟）"
cmake -S "$WHISPER_DIR" -B "$WHISPER_DIR/build" -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=ON
cmake --build "$WHISPER_DIR/build" -j"$(nproc)" --config Release

BIN="$WHISPER_DIR/build/bin/whisper-cli"
if [ ! -x "$BIN" ]; then
  echo "!! 没找到 $BIN，请检查编译输出" >&2
  exit 1
fi

if [ ! -f "$MODEL_PATH" ]; then
  echo "==> 下载模型 ggml-${MODEL_NAME}.bin"
  if command -v curl >/dev/null 2>&1; then
    curl -L --retry 3 -o "$MODEL_PATH" \
      "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-${MODEL_NAME}.bin"
  else
    "$PYTHON" - "$MODEL_PATH" "$MODEL_NAME" <<'PY'
import sys, urllib.request
out, name = sys.argv[1], sys.argv[2]
url = f"https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-{name}.bin"
urllib.request.urlretrieve(url, out)
print("saved", out)
PY
  fi
fi

echo
echo "==> 安装完成："
echo "BIN:   $BIN"
echo "MODEL: $MODEL_PATH"
echo
echo "把下面两行写进 server/.env："
echo "WHISPER_CPP_BIN=$BIN"
echo "WHISPER_CPP_MODEL=$MODEL_PATH"
echo "ASR_PROVIDER=whisper_cpp"
