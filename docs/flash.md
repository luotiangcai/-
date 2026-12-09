# 刷机指南（DevKit 1 / XIAO nRF52840 Sense）

> 固件是 Zephyr。DevKit 1 虽然是 legacy，但官方固件仍放在 GitHub Releases。
> 官方说明：<https://docs.omi.me/doc/get_started/Flash_device.md>

## 1. 前置条件

- 硬件已焊好（或至少板子 + USB-C 数据线）。
- **USB-C 数据线**（能传数据，纯充电线不行）。
- 一台电脑（Windows / macOS / Linux 都行），无需装驱动工具——走 UF2 拖拽。
- 电脑上的下载目录。
- 建议电池有电 / 接 USB 供电；**没电或接触不良会导致刷机中断**。

## 2. 下载文件

1. **bootloader 0.9.0**
   <https://github.com/BasedHardware/omi/releases/download/v2.0.1-Omi/bootloader0.9.0.uf2>
2. **DevKit 1 固件（`.uf2`）**
   <https://github.com/BasedHardware/omi/releases?q=release_firmware+DK1>
   在列表里找文件名含 **DK1 / DevKit1** 的固件资源；Omi 还有其他硬件版本，别下错。

> release 可能被官方删除。下载后**立即本地存档**，并记下 SHA256（见第 6 节）。

## 3. 刷机步骤（UF2 拖拽）

1. USB-C 把 XIAO 连到电脑。
2. 用针**快速双击**板上的 `RST` 按钮。
3. 电脑出现一个名为 **`XIAO-SENSE`** 的 U 盘 → 说明进了 DFU 模式。
   - 没出现：先检查线，再重试双击（见第 5 节）。
4. 把 `bootloader0.9.0.uf2` 拖进 U 盘（如果这块板已刷过 bootloader，可跳过）。
5. 等它重启后，**再双击 RST** 重新进 `XIAO-SENSE` U 盘。
6. 把 DevKit 1 固件 `.uf2` 拖进去。
7. 设备自动重启。电脑可能提示 **transfer incomplete**——**属正常**，等 30 秒左右即可。

## 4. 成功标志

- 开机做**三色灯自检**。
- 未连接手机：**红灯**；已连接：**蓝灯**。
- 手机 BLE 扫描能看到名称 **`Omi`** 的设备。
- USB 供电充电时：**绿灯闪烁**。
- 设备信息里的固件版本（见第 6 节）能读到。

## 5. 常见失败

| 现象 | 可能原因 / 处理 |
|---|---|
| 电脑没出现 `XIAO-SENSE` U 盘 | 线是纯充电线；换数据线；换 USB 口；重试 RST 双击 |
| 双击 RST 没反应 | 节奏太快/太慢：像「嗒嗒」两下快速连按；用针尖按，别用指甲刮 |
| 拖完提示 transfer incomplete | 多数正常，等待自动重启；如果灯不亮，重新进 DFU 再拖一次 |
| 刷完不开机 | 电池没电或焊点虚接；接 USB 供电再试 |
| 刷完扫不到 `Omi` | 确认下的是 DevKit1 固件；先刷 bootloader 再刷固件；确认已开机 |
| 反复进入 DFU / 起不来 | 重新刷 bootloader，再刷固件；换一根数据线重来 |
| 充电没反应 | 设备**必须开机才能充电**，先把滑动开关拨到 ON |

## 6. 版本校验

刷完后用以下任一方式读设备信息（标准 BLE 服务 `0x180A`）：

| 特征 | UUID | 含义 |
|---|---|---|
| 固件版本 | `0x2A26` | 确认刷的是预期固件 |
| 型号 | `0x2A24` | 硬件型号 |
| 硬件版本 | `0x2A27` | 硬件版本 |
| 厂商 | `0x2A29` | 厂商名 |

- 手机 App：nRF Connect 或本项目 [tools/ble-probe](../tools/ble-probe/index.html) → 读 `0x2A26` 并记录。
- 记录建议格式：`固件文件名 | 版本号 | 刷机日期`。

## 7. 存档 / 校验

- 固件和 bootloader 下载后存到本地/网盘，**不要只留 URL**。
- 电脑上算 SHA256：

  ```bash
  sha256sum bootloader0.9.0.uf2
  sha256sum <DevKit1固件>.uf2
  ```

- 把结果记到 [firmware-sha256.txt](firmware-sha256.txt)（本仓库已留模板，由 Lead 补实际值）。
- 以后重刷、排障、给别人复现时，先用 SHA256 核对文件没被换过。

## 8. 万一 release 被删

官方固件需要从源码编译：用 **nRF Connect SDK 2.7.0** 拉 Omi 仓库的 DevKit1 固件源码构建 `.uf2`。
这条路会麻烦不少，所以**能存档就尽早存档**。
