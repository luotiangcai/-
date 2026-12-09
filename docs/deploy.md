# 部署与运维（自建后端）

后端是单个 Python 进程 + SQLite + 音频目录，没有外部数据库、没有 Omi 云依赖。
两种部署方式：**VPS（推荐日常用）** 和 **手机本地（离线/隐私优先）**。

---

## 1. 前置

- Python 3.11+（本机/手机）或 Docker（VPS）
- 一个 `SERVER_TOKEN`：生成方式 `python3 -c "import secrets;print(secrets.token_urlsafe(32))"`
- 转写二选一：
  - **本地 whisper.cpp**：不联网、免费（推荐 VPS/手机）
  - **OpenAI 兼容转写 API**：填 `ASR_OPENAI_BASE_URL/KEY/MODEL`
- 摘要可选：OpenAI 兼容 LLM（DeepSeek / 硅基流动 / Ollama 等）；不配也能用，只是摘要变成简单截断

## 2. 方式 A：VPS + Docker（推荐）

```bash
# 1) 上传项目到服务器（或 git clone 你自己的仓库）
cd omi-lite

# 2) 配置
cp server/.env.example server/.env
vim server/.env          # 至少改 SERVER_TOKEN；可选 ASR/LLM

# 3) 启动
docker compose up -d --build
docker compose logs -f   # 看到 "Uvicorn running" 即成功

# 4) 自检
curl -s http://127.0.0.1:8787/api/v1/health \
  -H "Authorization: Bearer $SERVER_TOKEN"
```

安全建议：
- compose 默认只监听 `127.0.0.1:8787`，**不要直接开公网端口**
- 手机访问方式二选一：
  - **Tailscale**：VPS 和手机装 Tailscale，手机 App 里填 `http://100.x.y.z:8787/`（或 Tailscale 内网域名），最省事
  - **Caddy/Nginx 反代 + HTTPS**：给域名加 `reverse_proxy 127.0.0.1:8787`，App 填 `https://你的域名/`
- 令牌泄露就改 `.env` 里 `SERVER_TOKEN` 并重启（App 同步改）

whisper.cpp（可选，VPS 本地转写）：

```bash
bash scripts/install_whisper_cpp.sh small   # 10-30 分钟，取决于机器/网络
# 把输出的 WHISPER_CPP_BIN / WHISPER_CPP_MODEL 写进 server/.env，并设 ASR_PROVIDER=whisper_cpp
docker compose up -d
```

模型选择：
- `tiny`：最快，中文准确率一般
- `small`：中文可用，约 466MB，建议 ≥2GB 内存
- `medium`/`large`：更准，但 CPU 慢、内存高

LLM 摘要示例（DeepSeek）：

```ini
LLM_BASE_URL=https://api.deepseek.com/v1
LLM_API_KEY=sk-...
LLM_MODEL=deepseek-chat
```

## 3. 方式 B：手机本地（proot Ubuntu）

适合"尽量离线"：手机既是录音端也是服务端，音频不出手机。

```bash
cd omi-lite
bash scripts/run_local.sh          # 自动建 venv、装依赖、生成 .env（记得改 SERVER_TOKEN）
```

- 服务默认监听 `127.0.0.1:8787`，同一台手机上的 App 填 `http://127.0.0.1:8787/` 即可
- 想在**电脑**上跑、手机通过同一 Wi-Fi 连：`HOST=0.0.0.0 bash scripts/run_local.sh`，
  App 填电脑局域网 IP（如 `http://192.168.1.10:8787/`），并注意电脑防火墙放行 8787
- 本地转写建议 `tiny`（速度快），或直接用录音结束后补转写
- 注意：手机系统会杀后台进程；需要保持 Ubuntu/Termux 环境存活（可配合唤醒锁/前台终端），耗电和发热会明显增加
- 实践建议：**VPS 为主，手机本地作为离线备份/敏感内容专用**

## 4. 首次验收

```bash
# 单元测试（37 个）
cd server && ../.venv/bin/python -m pytest

# 端到端回放：造一段 3 秒测试音频 → 发给服务 → 检查会话
cd .. && .venv/bin/python scripts/make_fixture.py --seconds 3 --out fixtures/test_3s.bin
.venv/bin/python scripts/replay_fixture.py fixtures/test_3s.bin --token "$SERVER_TOKEN"
```

## 5. 数据、备份、清理

- 全部数据在 `DATA_DIR`（默认 `./data`）：`omi.db`（会话/转写/摘要）+ `audio/<session>/frames.bin`（原始 Opus）
- 备份：停服后打包整个 `data/` 目录即可；恢复同理
- 保留策略：`RETENTION_DAYS=30` 到期删音频（保留文字）；`AUDIO_KEEP=0` 则转写完成立即删音频
- 删除单条会话：App 里删除，或 `DELETE /api/v1/conversations/{id}`（会同时删音频）
- 换机/换服务器：把 `server/.env` 和 `data/` 一起搬走

## 6. 常见问题

| 现象 | 排查 |
| --- | --- |
| App 里 `401` | App 的 token 与服务端 `SERVER_TOKEN` 不一致（注意不要带多余空格） |
| `502` / 连不上 | 服务没起、端口不对、VPS 安全组/Tailscale 路由、反代没配 |
| 会话 `failed`，错误含「没有收到任何音频」 | App 没连上设备/没订阅音频；先用 `tools/ble-probe` 验证 BLE |
| 会话 `failed`，错误含「whisper.cpp」 | 模型/二进制路径错、内存不足、超时；看 `docker compose logs` |
| 转写很慢 | CPU 不够，换 `tiny` 模型，或改用云 ASR（`openai_compatible`） |
| 摘要为空/只有截断 | 没配 `LLM_BASE_URL`/`LLM_API_KEY`，或模型报错（看日志） |
| 音频占空间 | 32kbps 约 14MB/小时；调小 `RETENTION_DAYS` 或 `AUDIO_KEEP=0` |

## 7. 升级

```bash
git pull
docker compose up -d --build     # VPS
# 手机：重启 run_local.sh
```

数据库结构升级目前是"只添加不破坏"；升级前建议先备份 `data/`。
