<div align="center">

<img src="docs/icon.svg" width="96" height="96" alt="AirBridge Icon" />

# AirBridge

让你的安卓设备用上苹果 **隔空投送（AirDrop）**。

[![Latest Release](https://img.shields.io/github/v/release/limoest/AirBridge?style=flat-square&color=007AFF)](https://github.com/limoest/AirBridge/releases/latest)
&nbsp;
[![License](https://img.shields.io/badge/license-MIT-green?style=flat-square)](LICENSE)

</div>

---

## 📱 环境要求

- 📱 当前设备已被本项目适配（查看 [已适配机型列表](#已适配机型列表)，未适配机型可在 App 内或 [Issues](https://github.com/limoest/AirBridge/issues) 申请）
- 🔑 已 Root 的 Android 13+ 设备（KernelSU / APatch / Magisk）
- 🍏 苹果端支持：**iOS / iPadOS 14+**、**macOS 11+**
- 🧩 可选：LSPosed 勾选 `AirBridge` 增强系统分享面板

---

## ✨ 核心功能

- 📡 **BLE 唤醒 + AWDL 直连**：原生互通 MacBook / iPhone / iPad
- 🟢 **苹果风格交互**：圆形设备网格、点击即发、长按备注、离线自动清理
- 📲 **系统分享悬浮弹窗**：相册/微信直接分享，底部弹窗即选即发
- 🗂️ **自动归类与即点即开**：照片/视频自动存系统相册，文件存 `Download/AirBridge`，传输记录点击直开

---

## 🚀 安装与使用

1. 前往 [Releases](https://github.com/limoest/AirBridge/releases/latest) 下载安装 `AirBridge.apk`
2. 按引导授予权限并下载底层驱动包
3. 开启隔空投送开关，将 iPhone / Mac 设为 **「所有人」** 即可双向互传

---

## 🤝 申请适配新机型

在 App 内点击 **关于 → 申请适配新机型** 导出探测包并提交 Issue。

<a id="已适配机型列表"></a>
<details>
<summary>📋 点击展开 / 收起已适配机型列表</summary>

<br/>

| 处理器 | 无线芯片 / 驱动 | 内核分支 | 代表机型 | 状态 |
| :--- | :--- | :--- | :--- | :--- |
| 高通骁龙 8 Gen 3 | WCN7850 (`qca_cld3_kiwi_v2`) | `6.1.*-android14-11-*` | 小米 14 (`houji`)<br/>小米 14 Pro (`shennong`)<br/>小米 14 Ultra (`aurora`)<br/>Redmi K70 Pro (`manet`) | ✅ 已实测 / 同平台兼容 |

> 💡 只要**无线芯片 + 内核分支**同时匹配即可自动下载使用，不限系统 ROM。

</details>

---

## 📄 License

[MIT](LICENSE) · [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
