# 安卓版 Yuyin（对接余音服务端）—— 设计与接口

目标：保留我们自己的 BLE 录音/本地队列/后台保活（0.2.1 修复），把上传与展示改成
[Yuyin 余音](https://github.com/leemingynng-create/yuyin) 服务端的模式：**设备 / 今日 / 总结 / 设置** 四页。

## 部署 Yuyin 服务端（电脑端，遵循上游）

Yuyin 官方只支持 macOS / Linux 服务端（Windows 可 WSL2），模型约 1.3GB，Qwen3-ASR 约占 3GB 内存。
在最常开的机器上：

```bash
git clone https://github.com/leemingynng-create/yuyin && cd yuyin
./setup.sh                      # 装依赖、下模型、写 server/.env、打印配对二维码/配对命令
# 需要配对码时：
.venv/bin/python server/yuyin_server.py pair   # 打印配对码（默认 60 分钟、一次性）
```

关键信息：
- 服务端口默认 `4450`；数据在 `~/yuyin-data/`；主令牌 `~/yuyin-data/token`
- 手机端：设置页填服务器地址 + 用配对码换取 token（或直接填主令牌）
- AI 总结可选：`YUYIN_LLM_PROVIDER=anthropic|openai|claude-cli` + 对应 key，或本地 Ollama；
  不配置也能本地转写 + 看「今日」时间线，只是没有 AI 总结/洞察

## 安卓端调用到的 Yuyin 接口

鉴权：`Authorization: Bearer <token>`（除 `/health`、`/v1/pair`）。

| 用途 | 请求 | 响应要点 |
|---|---|---|
| 健康检查 | `GET /health` | `{"ok":true,"service":"yuyin","version":"..."}` |
| 配对 | `POST /v1/pair` body `{"code","name"}` | `{"token":"...","device_id":12,"endpoints":[...]}` |
| 配置/测试 | `GET /v1/config` | `version / engine / retain_days / voice.enrolled / model / endpoints` |
| 上传录音 | `POST /v1/chunks?device=<id>&start_ms=<ms>&final=0\|1` | body 连续 `[2B 小端长度][Opus 帧]`；每帧 10ms；`final=1` 结束；成功 `{"ok":true,"frames":N,"lost":k}`，重复 `{"duplicate":true}` |
| 今日 | `GET /v1/day?date=YYYY-MM-DD` | `day_ai.headline`、`vs_usual`、`scenes[]`、`segments[].lines[]`、`sentenced/recorded_ms/speech_ms/unclear` |
| 总结 | `GET /v1/summary?date=` | `busy`、`model`、`scenes[].sum{title,gist,points,todos}`（`state` 表进度） |

### 上传约定（安卓端实现）

- 每 1000 帧（10 秒）发一个 chunk（与官方 App 一致）；`start_ms = 录音开始时刻 + 已确认帧数 × 10ms`
- 一个 chunk 成功后把本地水位 `ackedFrames` 前移；失败指数退避重发；服务端按 `(device, start_ms)` 去重
- 停止录音时最后一块带 `final=1`；进程被杀/断网留下的队列在下次打开 App 或服务重启后自动补传（同样带 `final=1`）
- 沿用 0.2.1 的 `START_STICKY` / `stopWithTask=false` / 自动补传 / 记录页待上传提示

## 已知限制（第一版安卓版 Yuyin）

- 只上传声音；**位置/心率/日历**（`/v1/track`、`/v1/hr`、`/v1/calendar`）与手表健康数据尚未接入
- 未做语音注册（`/v1/voice/enroll`）、提问（`/v1/ask`）、音频回放（`/v1/audio`）、洞察/灵感卡片
- 使用官方 DevKit1 固件（未刷 Yuyin 加密固件）；蓝牙链路未加密
- 帧序号不记录丢帧时长，BLE 丢帧时时间戳会略微压缩（正常丢帧率下可忽略）

## 后续路线

1. 位置/日历/心率采集（Android Location + CalendarContract + Health Connect）
2. 语音注册「是我说的」、提问、音频回放、洞察/灵感
3. 刷 Yuyin 加密固件并实现 BLE LESC 配对（怕被陌生人偷听时再做）
