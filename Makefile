# omi-lite 常用命令（在项目根目录执行）
PY := .venv/bin/python
PYTEST := cd server && ../.venv/bin/python -m pytest

.PHONY: help setup test run fixture replay whisper clean

help:
	@echo "make setup       创建 venv 并安装后端依赖"
	@echo "make test        跑后端测试"
	@echo "make run         启动后端（127.0.0.1:8787）"
	@echo "make fixture     生成 3 秒测试音频帧"
	@echo "make replay      回放测试音频（需先 make run）"
	@echo "make whisper     安装本地 whisper.cpp + tiny 模型"
	@echo "make clean       删除本地 data/ 与缓存（不动源码）"

setup:
	python3 -m venv .venv
	.venv/bin/pip install -q -r server/requirements-dev.txt
	@test -f server/.env || cp server/.env.example server/.env

test:
	$(PYTEST)

run:
	bash scripts/run_local.sh

fixture:
	$(PY) scripts/make_fixture.py --seconds 3 --out fixtures/test_3s.bin

replay:
	$(PY) scripts/replay_fixture.py fixtures/test_3s.bin --token "$${SERVER_TOKEN:-change-me-please}"

whisper:
	bash scripts/install_whisper_cpp.sh tiny

clean:
	rm -rf server/data data .pytest_cache server/.pytest_cache
