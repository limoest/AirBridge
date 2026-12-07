# 🍎 AirBridge

> 安卓原生 **Apple AirDrop（隔空投送）** 跨生态互传工具 · 单 APK 全合一，免在苹果端装任何软件。

[![Latest Release](https://img.shields.io/github/v/release/limoest/AirBridge?style=flat-square&color=007AFF)](https://github.com/limoest/AirBridge/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-green?style=flat-square)](LICENSE)

---

## ✨ 功能亮点

- 📡 **BLE 蓝牙唤醒 + AWDL 高速直连**：支持 Apple Continuity v3 蓝牙唤醒，秒扫附近 MacBook / iPhone / iPad
- 🟢 **苹果风格交互体验**：圆形设备网格、点击即发、长按备注、离线设备自动剔除
- 📲 **系统分享悬浮弹窗**：从相册、微信等应用直接分享，底部弹窗即选即发，不跳转主应用
- 🗂️ **传输记录即点即开**：接收的照片/视频自动存入相册（`Pictures/AirBridge`、`Movies/AirBridge`），其它文件存入 `Download/AirBridge`，发送与接收记录均可点击直接打开
- ⚡ **单 APK 全合一**：内置 Rust AWDL/AirDrop 引擎、快捷开关磁贴、首次引导与按需驱动下载（自动回退国内镜像）
- 🛡️ **省心细节**：关闭隔空投送自动恢复 Wi-Fi、无操作 5 分钟自动关闭开关、内置「检查更新」一键静默升级

---

## 📱 环境要求

- 🔑 已 Root 的 Android 13+ 设备（KernelSU / APatch / Magisk）
- 🍏 苹果端支持：**iOS / iPadOS 14+**、**macOS 11+**（兼容最新系统，无需安装任何软件）
- 📶 无线芯片与内核匹配 [drivers/drivers-manifest.json](drivers/drivers-manifest.json)（当前支持高通 `qca_cld3_kiwi_v2` + GKI `6.1.*-android14-11-*`）
- 🔵 建议开启系统蓝牙并授予「附近设备」权限，以秒速唤醒 MacBook
- 🧩 可选：在 LSPosed 中勾选 `AirBridge` 增强系统分享面板

---

## 🚀 安装与使用

1. 前往 [Releases](https://github.com/limoest/AirBridge/releases/latest) 下载安装 `AirBridge.apk`
2. 打开 App，按引导授予 Root、通知与附近设备权限，并下载校验底层驱动包
3. 开启隔空投送开关，将 iPhone / Mac 隔空投送设为 **「所有人」** 即可双向互传

---

## 🛠️ 本地构建

```bash
bash scripts/build-native.sh   # 编译 Rust 原生守护进程
bash scripts/build-apk.sh      # 打包并签名 dist/AirBridge.apk
```

---

## 🤝 申请适配新机型

在 App 内点击 **关于 → 申请适配新机型**，导出硬件探测包并提交 Issue，即可协助扩展更多无线芯片与内核分支。

---

## 📄 License

[MIT](LICENSE) · 第三方组件许可见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
