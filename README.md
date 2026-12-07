<div align="center">

<img src="docs/icon.svg" width="96" height="96" alt="AirBridge Icon" />

# AirBridge

安卓原生 **Apple AirDrop（隔空投送）** 跨生态互传工具。

[![Latest Release](https://img.shields.io/github/v/release/limoest/AirBridge?style=flat-square&color=007AFF)](https://github.com/limoest/AirBridge/releases/latest)
&nbsp;
[![License](https://img.shields.io/badge/license-MIT-green?style=flat-square)](LICENSE)

</div>

---

## 📱 环境要求

- 🔑 已 Root 的 Android 13+ 设备（KernelSU / APatch / Magisk）
- 🍏 苹果端支持：**iOS / iPadOS 14+**、**macOS 11+**
- 📶 无线芯片与内核匹配 [drivers/drivers-manifest.json](drivers/drivers-manifest.json)（当前支持高通 `qca_cld3_kiwi_v2` + GKI `6.1.*-android14-11-*`）
- 🔵 开启系统蓝牙并授予「附近设备」权限（用于唤醒 MacBook）
- 🧩 可选：LSPosed 勾选 `AirBridge` 增强系统分享面板

---

## 🚀 安装与使用

1. 前往 [Releases](https://github.com/limoest/AirBridge/releases/latest) 下载安装 `AirBridge.apk`
2. 按引导授予 Root、通知与附近设备权限，并下载底层驱动包
3. 开启隔空投送开关，将 iPhone / Mac 设为 **「所有人」** 即可双向互传

---

## ✨ 核心功能

- 📡 **BLE 唤醒 + AWDL 直连**：原生互通 MacBook / iPhone / iPad
- 🟢 **苹果风格交互**：圆形设备网格、点击即发、长按备注、离线自动清理
- 📲 **系统分享悬浮弹窗**：相册/微信直接分享，底部弹窗即选即发
- 🗂️ **自动归类与即点即开**：照片/视频自动存系统相册，文件存 `Download/AirBridge`，传输记录点击直开

---

## 🤝 申请适配新机型

在 App 内点击 **关于 → 申请适配新机型** 导出探测包并提交 Issue。

---

## 📄 License

[MIT](LICENSE) · [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
