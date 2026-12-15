#!/usr/bin/env bash
# 生成一个 Yuyin 配对码（60 分钟内有效，只能配一台手机）；把输出的配对码填进 App 设置页。
set -uo pipefail
cd /root/workspace/yuyin || exit 1
.venv/bin/python server/yuyin_server.py pair http://127.0.0.1:4450
