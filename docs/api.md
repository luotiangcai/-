# 后端 API 契约（v1）

单用户自建后端。所有 HTTP 接口需要 Bearer Token：

```
Authorization: Bearer <SERVER_TOKEN>
```

WebSocket 用查询参数：`?token=<SERVER_TOKEN>`。

- Base URL：默认 `http://127.0.0.1:8787/`（手机本地）或你的 VPS/ Tailscale 地址
- JSON 全部 snake_case；错误统一 `{"detail": "..."}`，鉴权失败返回 401
- 音频只通过 WS 上传，HTTP 只做控制与读取

## 录制流程（App 侧）

1. `POST /api/v1/sessions` → 拿到 `session_id`
2. 连接 `WS /ws/audio?session_id=...&token=...`
3. 逐帧发送二进制消息：`2B 小端帧序号 + Opus 帧字节`（序号从 0 递增；服务端按序号去重/续传）
4. 结束：发送文本 `{"type":"end"}` → 服务端回 `{"type":"ack","frames":N,"frame_count":M,"last_seq":K}` → 关闭连接
   - `frames`：**本次连接**收到的二进制消息数（含被去重的重复帧）
   - `frame_count`/`last_seq`：服务端该会话已落盘的**去重总帧数**与最大序号；App 判断"已确认到哪一帧"应以 `last_seq` 为准
5. 服务端在后台解码 + 转写 + 摘要，`GET /api/v1/conversations` 里状态从 `processing` 变为 `done`
6. 异常掉线不发送 `end` 时，会话保持 `recording`；App 用同一 `session_id` 重连并继续发送剩余序号即可续传

## HTTP 接口

### `GET /api/v1/health`

```json
{"status":"ok","version":"0.1.0","asr":"mock","llm":"mock","retention_days":30}
```

### `POST /api/v1/sessions`

```jsonc
// 请求（都可省略）
{"device_name":"Omi","firmware":"1.0.3","model":""}
// 响应
{"session_id":"uuid","started_at":"2026-12-09T02:00:00+00:00","device_id":"Omi"}
```

### `POST /api/v1/sessions/{session_id}/end`

服务端处理完后才返回（可能几秒到几十秒，取决于 ASR）：

```json
{"conversation_id":"uuid","status":"done"}
```

幂等：同一会话重复调用返回同一个 conversation。

### `GET /api/v1/conversations?limit=50`

```json
{"items":[{"id":"uuid","session_id":"uuid","title":"周会","summary":"…","started_at":"…","duration_ms":182000,"status":"done","error":null,"created_at":"…"}],"next_cursor":null}
```

`status`: `processing` | `done` | `failed`。

### `GET /api/v1/conversations/{id}`

```json
{
  "id":"uuid","title":"周会","summary":"…","action_items":["写纪要"],
  "started_at":"…","duration_ms":182000,"status":"done","error":null,
  "segments":[{"seq":0,"start_ms":1200,"end_ms":5400,"text":"…"}]
}
```

### `DELETE /api/v1/conversations/{id}`

```json
{"deleted": true}
```

同时删除该会话音频。

### `POST /api/v1/conversations/{id}/retry`

重新处理失败会话（音频保留时可用）：`{"status":"done"}`

### `GET /api/v1/search?q=关键词&limit=20`

```json
{"items":[{"conversation_id":"uuid","title":"周会","snippet":"…","start_ms":1200}]}
```

### `POST /api/v1/chat`

```jsonc
{"question":"下周有什么安排？"}
// 响应
{"answer":"…","sources":[{"conversation_id":"uuid","title":"…","snippet":"…","start_ms":1200}]}
```

未配置 LLM 时返回检索到的原文片段。

## 记录（时间线）与总结 v2

### `GET /api/v1/conversations?limit=200&since=ISO&until=ISO`

在原参数基础上支持按 UTC 时间范围过滤（`started_at >= since`、`< until`），App 的「记录」页用它拉取近几个月数据后按本地日期分组。

### `GET /api/v1/summary/weekly?days=7&offset_minutes=480`

`offset_minutes` 是本地时区偏移（东八区 480），后端按它切分自然日。

```json
{
  "start": "2026-12-06T00:00:00+08:00",
  "end": "2026-12-13T00:00:00+08:00",
  "sessions": 12,
  "duration_ms": 540000,
  "per_day": [{"date": "2026-12-06", "sessions": 0, "duration_ms": 0}, "...共 days 项"],
  "todos": {"open": 3, "done": 5, "total": 8},
  "longest": {"title": "周会", "duration_ms": 180000}
}
```

### 待办

- `GET /api/v1/todos?status=all|open|done&limit=200` → `{"items":[todo...]}`
- `POST /api/v1/todos` body `{"text":"买牛奶"}` → todo
- `PATCH /api/v1/todos/{id}` body `{"done":true}` → todo（完成时间自动记录）
- `DELETE /api/v1/todos/{id}` → `{"deleted":true}`
- `POST /api/v1/todos/extract?days=7` → `{"created":N,"items":[todo...]}`（**无大模型时的规则提取**：从最近转写里找「动作词 + 时间线索」的句子；配置 LLM 后会自动写入更准的待办）

todo JSON：

```json
{"id":"uuid","text":"周五前发纪要","done":false,"due_at":null,
 "created_at":"...","done_at":null,"source":"manual|ai|rule","conversation_id":"uuid|null"}
```

### `GET /api/v1/devices` / `GET /api/v1/jobs` / `POST /api/v1/jobs/{id}/retry`

调试与运维用：设备最后在线时间、后台任务状态、失败任务重试。

## WebSocket `/ws/audio`

- 关闭码：`4401` token 错、`4404` 会话不存在、`4409` 会话超限/已结束
- 二进制消息：`<2B seq LE><Opus frame>`；`seq` 必须在 `0..65535`，服务端允许空洞但会记日志
- 文本消息：
  - `{"type":"end"}`：结束并触发处理（回 `{"type":"ack","frames":N,"frame_count":M,"last_seq":K}`）
  - `{"type":"ping"}`：调试用，强制落盘并回 `{"type":"pong","frames":N,"frame_count":M}`（App 可不用）
- 单帧长度上限 4096B；单会话默认最多 40 万帧（约 1 小时 6 分，见 `MAX_SESSION_FRAMES`）
- 任意一段的服务端异常不会让 App 崩溃：坏帧/短消息被忽略或计入错误

## 数据格式

- 设备音频：Opus 16kHz 单声道、10ms/帧、32kbps（BLE 通知为 3 字节头 + 负载）
- 落盘：`DATA_DIR/audio/<session_id>/frames.bin`，记录 `<2B seq LE><2B len LE><Opus frame>`
- 解析后的转写在 SQLite：`data/omi.db`（`conversations` / `segments` / `jobs` …）
