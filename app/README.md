# Omi Lite — Android App

手机端 **Kotlin + Jetpack Compose** App：连接 Omi 吊坠（BLE），把 Opus 音频帧落盘到本地队列，并上传到自建后端做转写/摘要/检索。

> **⚠️ 本工程未在本机编译验证。**
> 开发环境（手机上的 proot Ubuntu）没有 Android SDK / NDK，无法运行 Gradle 或 `assembleDebug`。
> 代码按固定版本依赖保守编写（Compose 稳定 API、无实验性 opt-in、不引用未声明依赖），并做了静态交叉检查；
> **实际可编译性以 GitHub Actions 的 `assembleDebug` 结果为准**（见下文 CI 一节）。首次在 CI 跑通时请把第一条
> 失败日志反馈给 App 负责人。

---

## 0.3.1 安卓版 Yuyin

上传与页面改为对接 Yuyin（余音）服务端；`BackendClient` / 旧「记录·召回·问答·导出」页面已删除。
详见仓库根 `docs/yuyin-android.md` 与 `docs/使用说明-0.3.0.md`。

- 四页签：设备（BLE + 录音控制）/ 今日（`/v1/day` 场景+句子+AI 日总结）/ 总结（`/v1/summary` 场景总结）/ 设置
- 上传：`POST /v1/chunks?device=&start_ms=&final=`（每 1000 帧 / 10 秒一块，每帧 `[2B LE 长度][Opus 帧]`，每帧 10ms）；
  本地队列 + acked 水位 + 自动补传保留
- 设置页：服务器地址、TOKEN、配对码（`POST /v1/pair`）、`/v1/config` 测试连接、后台录音保护
- 固定调试签名：`app/debug.keystore`（公开测试 key，密码 android，只用于侧载测试包），
  以后 CI 构建可直接覆盖安装
- 版本 0.3.1 / versionCode 5；调试包名 `com.omilite.app.preview`，App 名「Yuyin 安卓」

## 0.2.1 修复（后台录音 / 录音丢失）

- 服务 `START_STICKY` + `android:stopWithTask="false"` + `onTaskRemoved` 保留：划掉最近任务尽量不中断录音
- 打开 App 自动补传本地待上传队列；服务被系统重启（intent=null）时也自动补传
- 记录页顶部显示「本地还有 N 段录音未上传」+「立即上传」；录音页原有重试入口保留
- 设置页新增「后台录音保护」：允许后台运行（忽略电池优化）+ 应用信息（自启动/省电/加锁）
- 说明：部分国产 ROM 仍会强制清理后台；此时已录到的帧在本地队列里，下次打开 App 会自动补传

## 功能

| 页面 | 作用 |
| --- | --- |
| 设备 | 连接状态 hero 卡（呼吸状态点、设备名/型号/固件、电量百分比+细长电量条），设备信息/权限（缺失列表+去授权）/使用提示/调试日志（默认折叠）分区卡 |
| 录音 | 大圆形录音按钮（未录音蓝色渐变、录音中红色渐变+Canvas 双脉冲环）、38sp 等宽计时、连接/录制/上传状态行、已收帧/丢包/待上传/上传状态 chips；实时统计、上传状态、本地队列重试 |
| 记录 | 日期卡（`◀ 12月12日 周五 ▶` +「今天」快捷、未来不可翻）、统计 chips、时间线列表（HH:mm 主色列 + 竖线/状态圆点 + 圆角卡片：标题/2 行摘要/时长/状态角标），点条目进入详情；切日期只做本地过滤，刷新或下拉重新拉取 `GET /api/v1/conversations?limit=200` |
| 总结 | 本周 hero 卡（周范围 + 录音次数/总时长/待办未完成三列大数字）、Compose `Canvas` 7 天柱状图卡（今天主色、最长柱强调、柱顶时长）、待办卡（勾选/删除乐观更新、失败回滚提示、添加输入框在卡底、空态友好）、「从最近 7 天录音提取待办」 |
| 详情 | 标题/时间/状态/摘要/待办/分段转写（`[mm:ss] text`）；删除；失败时「重试」 |
| 设置 | 服务器 / 录音与上传 / 关于 分组卡，输入框带说明文字；「保存并测试连接」主按钮（保存后立即 `/health`），结果显示为状态横幅 |

### 界面风格

- 深色单主题：背景 `#0B0F14`、卡片 `#121821`、1dp `#223043` 描边、主色 `#5AA9FF`、正文 `#E6EDF7` / 次要文字 `#8FA3BF`；
- 公共组件集中在 `ui/components/Common.kt`：`ScreenHeader`（可带右侧动作）、`SectionCard`（18dp 圆角 + 细描边）、`InfoRow`、`StatusBanner`（带状态图标）、`EmptyHint`（圆底 emoji 空态）、`StatChip`、`PrimaryButton` / `SecondaryButton`；
- `ui/theme/OmiLiteTheme.kt` 提供 `OmiColors`（success / warning / chartBar / recordRed 等语义色）、`OmiCardShape` / `OmiButtonShape` / `OmiChipShape` 与统一 Typography；
- 底部 5 页签：卡片色底 + 顶部 1dp 分隔线、22dp 图标 + 11sp 标签、选中主色 pill 指示器、图标/文字颜色动画过渡，页面切换 `Crossfade`；
- 全部使用 Compose 稳定 API（`Canvas` 手绘柱状图/脉冲环/电量条），未新增任何依赖。

录音链路：

1. Android 12+ 授予「附近的设备」权限（`BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`），Android 13+ 再授予通知权限；
2. 打开吊坠滑动开关让其广播，设备页点「扫描并连接」；连接后协商 MTU 并订阅音频通知（无需配对）；
3. 录音页「开始录音」→ 前台服务（`connectedDevice|dataSync`）持续收帧：
   - 3 字节通知头（2B 包号小端 + 1B 分片序号，0 = 新帧）在 `FrameAssembler` 中重组为完整 Opus 帧；
   - 帧以追加写方式落盘到 `files/pending/<recordingId>/frames.bin`（带 6B 头 `[4B 帧号][2B 长度]`），`meta.json` 记录上传水位；
   - 同时通过 WebSocket 向 `POST /api/v1/sessions` 得到的 `session_id` 上传：每帧发 `2B 小端序号 + Opus 帧` 二进制；
   - 断线用指数退避（1s→30s）重连，**复用同一个 `session_id`**，从服务端已确认的帧号继续；
4. 「停止录音」→ 冲刷最后一个帧 → 发送文本 `{"type":"end"}` → 等服务端 `{"type":"ack",...,"last_seq":K}`，
   用 `last_seq` 精确更新本地水位（服务端真正落盘的最大帧号）→ 调 `POST /api/v1/sessions/{id}/end`
   （可能耗时几十秒触发转写，读超时 120s）→ 成功后清掉本地队列目录；
5. 上传失败/服务端不可达：本地队列保留，录音页「重试上传待处理队列」按录制时间顺序补传（同一 session 续传）。

常驻通知显示「记录中 mm:ss · 已收 N 帧 · 待上传 M 帧」，并带「停止」按钮；退出 Activity 不影响录音。
Android 14+ 前台服务类型已在 Manifest 声明（`connectedDevice|dataSync`），需要 `FOREGROUND_SERVICE_CONNECTED_DEVICE` / `FOREGROUND_SERVICE_DATA_SYNC` 权限（已声明）。

---

## 工程结构

```
app/                        # Gradle 根工程（settings.gradle.kts 在这里）
├── build.gradle.kts        # 根构建脚本，锁定 AGP 8.7.3 / Kotlin 2.0.21 版本
├── settings.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties   # 仅保留 wrapper 配置（无 gradlew/jar，见下）
├── ci/
│   ├── build-apk.yml       # 复制到仓库根 .github/workflows/build-apk.yml
│   └── check_kt_refs.py    # 静态自检：package/import/manifest 类引用
├── README.md               # 本文件
└── app/                    # :app 模块
    ├── build.gradle.kts    # compileSdk 35 / minSdk 26 / targetSdk 35 / JDK 17
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── res/...         # strings/themes/drawable（无二进制资源）
        └── java/com/omilite/app/
            ├── MainActivity.kt / OmiLiteApp.kt
            ├── ble/        # OmiBleClient（扫描/GATT/通知）、BleManager（单例+自动重连）
            ├── audio/      # FrameAssembler（3B 头重组 Opus 帧）
            ├── core/       # OmiProtocol、SettingsStore、Format、NotificationHelper、AppPermissions
            ├── storage/    # FrameStore（append-only 帧队列 + meta.json 水位）
            ├── repo/       # RecordingRepository（服务 ↔ UI 的 StateFlow 桥 + 命令）
            ├── network/    # BackendClient（REST + WS 上传，OkHttp + org.json）
            ├── service/    # RecordingService（前台服务、落盘、上传、通知）
            └── ui/         # AppRoot、theme、screens（设备/录音/记录/总结/设置 + 详情）、components
```

依赖版本（`app/app/build.gradle.kts`）：AGP 8.7.3、Kotlin 2.0.21、Compose BOM 2024.09.00、
OkHttp 4.12.0、coroutines 1.8.1、activity-compose 1.9.2；**没有** Gson/Moshi/WorkManager/Room/Navigation，
JSON 用系统自带 `org.json`，导航用 `when` + `rememberSaveable` 手写。

---

## 构建

### Android Studio（推荐）

1. Android Studio Ladybug 或更新版本，SDK 安装 **Android 15 (API 35)** 与 Build-Tools 35.x，JDK 17（Studio 自带）；
2. `File → Open` 选择 **`app/` 目录**（注意不是仓库根目录，`settings.gradle.kts` 在 `app/` 下）；
3. 等 Gradle Sync 完成后，运行配置选 `app`，点 Run / Build → Build APK(s)；
4. debug APK 产物：`app/app/build/outputs/apk/debug/app-debug.apk`。

### 命令行

需要 **JDK 17** 和 **Gradle 8.9**（与 AGP 8.7.3 匹配）。仓库只保留了 `gradle/wrapper/gradle-wrapper.properties`，
没有提交 `gradlew` 脚本与 `gradle-wrapper.jar`，所以：

```bash
cd app
gradle --version          # 确认是 8.9
gradle assembleDebug      # 产物 app/build/outputs/apk/debug/app-debug.apk
```

如果本机没有 Gradle 8.9：

```bash
# 任选其一
#   a) 用 sdkman / brew / apt 安装 Gradle 8.9
#   b) 在 app/ 目录执行 gradle wrapper --gradle-version 8.9 生成包装器（需要本机先有任意 gradle），
#      之后改用 ./gradlew assembleDebug
```

Release APK 目前关闭了混淆（`isMinifyEnabled = false`），签名需自行配置 `signingConfigs`。

### CI（GitHub Actions）

仓库根**已内置** `.github/workflows/build-apk.yml`（内容与 `app/ci/build-apk.yml` 一致，另加了一步静态引用检查），
无需再复制：直接 push 即可触发。

Workflow 在 push / PR / 手动 `workflow_dispatch` 时触发：checkout → Temurin JDK 17 → `gradle/actions/setup-gradle@v4`
（自动安装 Gradle 8.9 并缓存）→ `working-directory: app` 下执行 `gradle --no-daemon assembleDebug` →
`upload-artifact` 上传 `**/app-debug.apk`（artifact 名：`omi-lite-debug-apk`）。
在 Actions 运行页下载 artifact 即可安装。

---

## 安装与首次使用

1. 安装 APK：`adb install -r app-debug.apk`，或把 APK 传到手机后点击安装（需允许「安装未知来源应用」）；
2. 打开 App → **设备**页点「去授权」，授予「附近的设备」权限（Android 13+ 再授予通知权限）；
3. 打开吊坠的滑动开关让其广播，点「扫描并连接」；连接成功后设备页显示固件、电量与 `Opus 16 kHz（20）`；
4. **设置**页填写：
   - 服务器地址：默认 `http://127.0.0.1:8787/`。注意 **手机上的 `127.0.0.1` 指手机自己**；后端跑在电脑上时请填
     电脑的局域网 IP，例如 `http://192.168.1.10:8787/`（手机与电脑同一 Wi-Fi，且后端监听 `0.0.0.0`）。
     App 会自动补 `http://` 和末尾 `/`；
   - TOKEN：后端 `Authorization: Bearer <TOKEN>` 使用的令牌；
   - 设备备注（`device_name` 会随 `POST /api/v1/sessions` 发给后端）；
   - 是否上传（关闭后只落盘本地）；
   - 点「保存」，再点「测试连接」：成功会显示 `后端状态 ok` 与后端版本；401 表示 TOKEN 不对；
5. **录音**页点「开始录音」（需已连接、已授权），通知栏出现常驻通知；说话结束点「停止录音」，
   服务会在后台上传并等后端转写，完成后到「记录」页按天查看，或在「总结」页看本周统计与待办。

---

## 后端契约（App 侧实现摘要）

- 所有 HTTP 请求带 `Authorization: Bearer <TOKEN>`；WebSocket 用 `?token=`；
- `GET /api/v1/health`、`POST /api/v1/sessions`、`WS /ws/audio?session_id=&token=`、
  `POST /api/v1/sessions/{id}/end`（读超时 120s）、`GET /api/v1/conversations?limit=50`、
  `GET /api/v1/conversations/{id}`、`DELETE /api/v1/conversations/{id}`、
  `POST /api/v1/conversations/{id}/retry`、`GET /api/v1/search?q=`、`POST /api/v1/chat`；
- v2 新增（App 已对接，后端 snake_case）：
  `GET /api/v1/summary/weekly?days=7&offset_minutes=480`（周报：`start`/`end`/`sessions`/`duration_ms`/
  `per_day[]`/`todos{open,done,total}`/`longest{title,duration_ms}`，`offset_minutes` 为设备本地时区偏移）、
  `GET /api/v1/todos?status=all|open|done`、`POST /api/v1/todos`（body `{"text":"..."}`）、
  `PATCH /api/v1/todos/{id}`（body `{"done":true|false}`）、`DELETE /api/v1/todos/{id}`（`{"deleted":true}`）、
  `POST /api/v1/todos/extract?days=7`（`{"created":N,"items":[...]}`，可能为 0）；
  `conversations` 列表保持兼容（时间线条目字段：`id/session_id/title/summary/started_at/duration_ms/status/error/created_at`）；
- 客户端上行帧格式：`2B 小端序号 + Opus 帧字节`；序号为 App 侧重组后的帧序号，每次录音从 0 递增；
- 结束标记：文本 `{"type":"end"}`；服务端回 `{"type":"ack","frames":N,"frame_count":M,"last_seq":K}`，
  App 用 `last_seq` 作为「服务端已落盘最大帧号」更新本地水位（保留未确认帧）；
- 统一错误体 `{"detail":"..."}`。

---

## 常见问题

**扫不到 Omi**
- 确认吊坠滑动开关已打开、电量充足、手机蓝牙已开启；
- Android 12+ 必须授予「附近的设备」权限；Android 11 及以下需要位置权限并打开系统定位开关；
- 已在系统蓝牙设置里配对过也没关系，App 直接通过 GATT 连接，不使用绑定；
- 设备页底部有 BLE 调试日志（扫描/连接/MTU/服务发现/CCCD 失败原因）。

**连接失败 / 反复断开**
- 靠近吊坠（<1m），远离 Wi-Fi 2.4G 干扰源；
- 重连是自动的（录音中每 1s→30s 退避重试），BLE 断开不会让 App 崩溃；
- MTU 协商失败会自动降级到当前 MTU，不影响收帧（帧由服务端按分片重组协议处理，App 侧只做 3B 头重组）。

**录音页提示未连接**
开始录音按钮需要「已连接」状态；先去设备页连上。录音中如果断连，服务会自动重连并继续收帧。

**上传失败 / 服务端不可达**
- 帧不会丢：保留在 `files/pending/<recordingId>/`，磁盘紧张时可在系统设置里清 App 数据（会一并清掉未上传录音）；
- 恢复网络后在录音页点「重试上传待处理队列」；
- 401 检查 TOKEN；测试连接通过但上传失败时看通知/录音页的详细错误。

**Android 13+ 看不到通知**
授予通知权限；即使没有通知权限，前台服务仍会运行（系统限制可能影响可见性），但建议授权。

**127.0.0.1 连不上**
手机上的回环地址是手机自己；后端在电脑/服务器上时用局域网或公网地址，并确认防火墙放行 8787。

---

## 已知限制（MVP）

- 本地队列只用于上传重试，**没有播放/导出**功能；关闭上传时录音会一直留在 App 私有目录；
- 设置页没有「清空本地缓存」按钮（可用系统「清除存储」）；
- 记录页「下拉刷新」用 `NestedScrollConnection` 手写实现，交互较朴素；时间线一次性拉取最近 200 条，
  更早的记录需要后端分页/时间过滤（后端已支持 `since`/`until`，App 暂未接入）；
- 总结页的 7 天柱状图用 Compose `Canvas` 手绘，没有坐标轴/数值刻度；周报时间窗由后端按
  `offset_minutes` 计算，App 不缓存历史周；
- 待办的勾选/删除是乐观更新：失败会回滚并弹 `StatusBanner`，但同一时刻只允许一个待办操作；
- 旧的「会话」列表页已删除：会话详情改为从「记录」时间线或「总结」待办点进去查看；
- 搜索/问答（`/search`、`/chat`）与设备重命名等接口已经在 `BackendClient` 中实现，但 MVP 界面暂未接入；
- 未做单元测试/仪器测试，编译与冒烟验证依赖 CI + 真机；v2 新增的「记录/总结」页与本轮 UI 视觉优化
  （theme/Common/各页布局）同样**未经本机编译验证**（开发环境无 Android SDK），首次 CI 构建如报错请把日志反馈给 App 负责人。
