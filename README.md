# AirBridge · 空桥

> Universal AOSP-native **Apple AirDrop** bridge for rooted Android devices — zero HyperOS / `MIShare` dependency, single lightweight APK, on-demand hardware driver packs via GitHub Releases, and optional embedded LSPosed ShareSheet enhancement.

[English](#features) | [中文说明](#功能特性)

---

## 功能特性

* **原生 iOS / macOS 隔空投送互通**：无需在 iPhone / iPad / Mac 上安装任何软件，直接相互发现、发送和接收照片、视频与任意文件（接收的图片与视频自动存入系统相册及 `Download/AirBridge`）。
* **单 APK 全合一（All-in-One）**：只需安装一个轻量级 `AirBridge.apk`（无需额外刷入 KernelSU 模块 `.zip`）。同一个 APK 内包含：
  * Material 风格主控界面
  * 状态栏快捷开关磁贴（Quick Settings Tile）
  * 系统级分享面板入口（`ACTION_SEND` / `ACTION_SEND_MULTIPLE`）
  * 可选内置 LSPosed 模块（用于置顶系统分享入口）
  * 通用 Rust AWDL + AirDrop 引擎（`airbridged`）
* **按硬件与内核自动适配**：不写死机型白名单，启动时自动探测无线芯片模块（如 `qca_cld3_kiwi_v2`）与内核 KMI 分支（如 `6.1.*-android14-11-*`），按需从 GitHub Releases 下载并校验 SHA-256 与内核符号 CRC（支持国内镜像加速）。
* **多机型社区贡献**：App 内置硬件诊断导出与「贡献驱动 / 申请适配」入口，配合仓库内的驱动打包脚本与 GitHub Actions 工作流，方便社区开发者安全扩展更多芯片与内核分支。

---

## 环境要求

1. **已 Root 的 Android 设备**（Android 13–17，已测试 Xiaomi 14 `houji` · Pixel OS Android 17 + KernelSU 3.3.0）。
2. **硬件与内核匹配** [drivers/drivers-manifest.json](drivers/drivers-manifest.json) 中的驱动包（首发支持高通 `qca_cld3_kiwi_v2` + GKI `6.1.*-android14-11-*`）。
3. **可选 LSPosed 增强**：在 LSPosed 管理器中勾选 `AirBridge 空桥`（默认作用域已预置系统分享面板 `com.android.intentresolver`）。

---

## 架构概览

```text
+---------------------------------------------------------------+
|  AirBridge.apk (dev.limoest.airbridge)                        |
|  - MainActivity / ShareTargetActivity / AirBridgeTileService  |
|  - AirBridgeService (Foreground + MediaStore Export + Notif)  |
|  - DriverManager (Probe + GitHub Releases + CRC Verify)       |
|  - ShareSheetHook (Embedded Optional LSPosed Module)          |
+------------------------------+--------------------------------+
                               | Root (su) + JSON IPC
                               v
+---------------------------------------------------------------+
|  airbridged (Rust Daemon, bundled inside APK native libs)     |
|  - owly-awdl (8-slot dynamic multi-peer, VHT80 2SS MCS9 SGI)  |
|  - owly-airdrop (mDNS _airdrop._tcp + TLS /Discover /Ask /Up) |
|  - TAP airbridge0 + IPv6 NDP Responder + sysfs Peer Sync      |
+------------------------------+--------------------------------+
                               | On-demand Driver Pack (.tar.gz)
                               v
+---------------------------------------------------------------+
|  Hardware Driver Pack (GitHub Releases, SHA-256 + CRC Audited)|
|  - qca_cld3_kiwi_v2-three-findings.ko / wonder.ko / bridge    |
|  - EZIF radio firmware + wonder-init + radio-ctl.sh           |
+---------------------------------------------------------------+
```

---

## 本地构建

```bash
# 1. 编译 Rust 原生守护进程 (aarch64-linux-android)
bash scripts/build-native.sh

# 2. 编译并签名单合一 APK (生成 dist/AirBridge.apk)
bash scripts/build-apk.sh

# 3. (可选) 打包驱动包并更新 drivers/drivers-manifest.json
python3 scripts/package-driver-pack.py --blobs-dir /path/to/blobs
```

---

## 贡献新机型驱动

在 AirBridge App 中点击 **「导出硬件报告 / 贡献驱动」**，支持两种方式：

1. **免登录一键上传**：通过 [worker/upload-worker.js](worker/upload-worker.js)（Cloudflare Worker，见 [worker/README.md](worker/README.md)）把设备探测包上传并自动创建带下载链接的 GitHub Issue，普通用户无需登录 GitHub 账号。
2. **导出本地包并提交 Issue**：自动生成 `Download/AirBridge/airbridge-request-<device>.tar.gz`（含机型信息、内核配置与原厂无线 `.ko`）并复制报告，登录 GitHub 后直接拖入 Issue 提交即可。

开发者也可使用 `scripts/check-ko-crc.sh` 与 `scripts/package-driver-pack.py` 生成 `.tar.gz` 驱动包并更新 `drivers/drivers-manifest.json` 提 PR。

---

## 开源许可

AirBridge 自有代码采用 **MIT License**（见 [LICENSE](LICENSE)）；底层协议栈与驱动工具链许可详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
