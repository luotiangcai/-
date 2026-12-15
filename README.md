# omi-lite

把开源 AI 录音吊坠 **Omi** 的 legacy DevKit（XIAO nRF52840 Sense + 3D 打印 triangle v1 外壳）
变成完全自用的版本：

```
Omi 吊坠(BLE, Opus 16k) → 自己的 Android App → 自己的服务器(转写/摘要/搜索)
```

**不经过 Omi 云、不依赖 Omi 官方 App、不需要 Omi 账号。** 数据落在自己的 VPS 或手机上。

> **0.3.x：Android App 改为「安卓版 Yuyin」** —— BLE 录音 / 离线队列 / 后台保活仍是自研，
> 上传与展示改为对接开源项目 [yuyin（余音）](https://github.com/leemingynng-create/yuyin) 的服务端
> （电脑端、本机转写、说话人识别、AI 可选）。详见 [docs/yuyin-android.md](docs/yuyin-android.md)。
> 旧的 `server/`（自建后端，8787）和 44 个测试保留，但 App 0.3.0 不再连它；旧数据仍在原处。

## 为什么

- 官方 Omi（CV1）成品 $129 + 订阅，且 App 发行版不能改后端
- 官方开源了硬件/固件/App/后端，但自建整套 Omi 后端重、官方明确不支持生产自建
- 所以走「官方固件 + 自研最小 App + 自研极简后端」：协议是公开的，数据完全自主

## 当前状态

| 模块 | 状态 |
| --- | --- |
| server 自建后端（WS 收流 / Opus 解码 / 整段转写 / 摘要 / 搜索 / 待办 / 周报 / SQLite） | ✅ 完成，44 个测试通过，端到端回放验证 |
| docs 硬件采购 / 刷机 / 上手 / 隐私 / 部署 | ✅ 完成 |
| tools/ble-probe（Web Bluetooth 调试页） | ✅ 完成（待真机验证） |
| app 安卓版 Yuyin 0.3.1（BLE + 离线队列 + 后台保活 + 设备/今日/总结/设置，上传到 Yuyin 服务端） | ✅ CI 编译通过；手机本机 Yuyin 服务端已部署并实测转写/配对；待真机装 App 验收 |
| 硬件采购 + 组装 + 刷机 | ⏳ 等用户购买/焊接（见 docs/bom.md、docs/flash.md） |
| 真机联调 | ⏳ 硬件到货后按 docs/bring-up.md 验收 |

**已实测（本机，非模拟）**：
- `pytest` 37 个测试全绿；WS 收流 → Opus 解码 → VAD → SQLite → 搜索全链路通过
- 本地 whisper.cpp（tiny 模型，8 核手机 CPU）：11 秒英文语音直接转写 1.4 秒；
  接入后端端到端（551 帧 → 转写+摘要）6.6 秒
- App 代码：tree-sitter Kotlin 语法树解析 0 错误；内部 import / manifest 组件 / R 资源引用静态检查通过；
  **尚未用 Android SDK 编译**（本机无 SDK），首次 CI `assembleDebug` 才是真正编译验证

## 快速开始

```bash
make setup    # 建 venv + 装依赖 + 生成 server/.env（改 SERVER_TOKEN）
make test     # 37 个测试
make run      # 启动后端 127.0.0.1:8787
make whisper  # 可选：装本地 whisper.cpp + tiny 模型
```

### 1. 跑后端（本机/手机，先不用硬件）

```bash
cd omi-lite
cp server/.env.example server/.env      # 改 SERVER_TOKEN
bash scripts/run_local.sh               # 默认 127.0.0.1:8787
```

另开终端验证（不需要真实录音）：

```bash
.venv/bin/python scripts/make_fixture.py --seconds 3
.venv/bin/python scripts/replay_fixture.py fixtures/test_3s.bin --token 你的token
```

跑测试：

```bash
cd server && ../.venv/bin/python -m pytest
```

### 2. 硬件

- 采购清单：[docs/bom.md](docs/bom.md)（约 ¥150–300）
- 组装 + 刷机：[docs/flash.md](docs/flash.md)
- 到货后自检：[docs/bring-up.md](docs/bring-up.md)
- 先验证 BLE：`cd tools/ble-probe && python3 -m http.server 8080`，手机 Chrome 打开 `http://127.0.0.1:8080/`

### 3. App

见 [app/README.md](app/README.md)。本机 proot 没有 Android SDK，用 GitHub Actions 编调试包：

- 推送到 GitHub 后，`.github/workflows/build-apk.yml` 会自动 `assembleDebug`
- 在 Actions → 对应 run → Artifacts 下载 `omi-lite-debug-apk`
- 用 Android Studio/命令行本地构建也可以（`gradle assembleDebug`，JDK 17 + SDK 35）

仓库还带 `.github/workflows/backend-tests.yml`，push 后端改动会自动跑 pytest。

## 目录

```
server/   FastAPI + SQLite + Opus(PyAV) + VAD + ASR(mock/whisper.cpp/OpenAI兼容) + LLM 摘要
app/      Android（Kotlin + Compose + 前台服务 + 离线队列）——待编译验证
tools/    ble-probe（单文件 Web Bluetooth 调试页）
docs/     bom / flash / bring-up / privacy / deploy / api 接口契约
scripts/  run_local / make_fixture / replay_fixture / install_whisper_cpp
fixtures/ 测试音频帧（make_fixture 生成）
```

## 文档索引

- 采购：[docs/bom.md](docs/bom.md) · 刷机：[docs/flash.md](docs/flash.md) · 到货自检：[docs/bring-up.md](docs/bring-up.md)
- 后端部署：[docs/deploy.md](docs/deploy.md) · 接口契约：[docs/api.md](docs/api.md) · 隐私合规：[docs/privacy.md](docs/privacy.md)
- BLE 协议要点见下，官方协议：[docs.omi.me Protocol](https://docs.omi.me/doc/developer/Protocol.md)

## 协议要点（自研 App/工具可复用）

- 服务 `19B10000-E8F2-537E-4F6C-D104768A1214`
  - 音频 `19B10001-...`（notify）
  - 编码 `19B10002-...`（read，20 = Opus 16kHz 单声道）
- 通知 = 3 字节头 + 负载：**2B 包号小端 + 1B 分片序号**；序号 0 表示新 Opus 帧开始
- 电量 `0x180F/0x2A19`；设备信息 `0x180A`；按钮 `23BA7924-...` / `23BA7925-...`
- 固件：DevKit1（Zephyr）Opus 16kHz、10ms 帧、32kbps
- 参考：[官方协议文档](https://docs.omi.me/doc/developer/Protocol.md)

## 安全与隐私

- 单用户 Bearer Token；默认只监听回环地址
- 音频与转写都在自己的 `data/` 目录；转写默认用本地 whisper.cpp
- 只有你显式配置云 ASR/LLM 时，音频/文本才会离开服务器
- 录音需遵守当地法律并告知在场人员，详见 [docs/privacy.md](docs/privacy.md)

## 不做（v1 边界）

CV1 成品支持、App 内固件 OTA、triangle v2 的 SD 卡同步、iOS、多用户、语音问答、Omi 云。

## 许可

自研代码：MIT。Omi 项目的固件/硬件/App 分别遵循其各自许可（Omi 仓库为 MIT）。
