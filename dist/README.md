# 已构建版本

GitHub Releases：[Android 1.4.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.4.0)、[Android 1.3.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.3.0)、[Windows Desktop 1.0.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/desktop-v1.0.0)。

本仓库同时包含 Android 客户端和 Windows 桌面工具；这里放的是可以直接使用的构建产物。它们都不是网易云音乐官方应用，只用于操作自己的账号。

## Android

### 1.4.0（已发布 GitHub Release）

- GitHub Release：[android-v1.4.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.4.0)
- 文件：[NetEaseAvatar-Android-1.4.0-release.apk](Android/NetEaseAvatar-Android-1.4.0-release.apk)
- 版本：1.4.0（versionCode 10）
- 系统：Android 7.0 及以上
- 功能：GIF / APNG / 动态 WebP；短视频先选 1–5 秒片段和 1:1 裁剪区域再生成、保存 GIF、设为动态头像
- 签名：项目自行生成的自签名证书；后续升级需要使用同一签名密钥（密钥不在仓库中）
- 源码与说明：[android/README.md](../android/README.md)

SHA-256：

```text
92EE116AB52C71E94A4FEADD0DB5D1A6FD4E6DC29B4E441AB3268095E4A48FF1
```

### 1.3.0（历史 Release）

- 文件：[NetEaseAvatar-Android-1.3.0-release.apk](Android/NetEaseAvatar-Android-1.3.0-release.apk)
- GitHub Release：[android-v1.3.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.3.0)
- 版本：1.3.0（versionCode 9）
- 功能：视频先生成再裁剪；其余功能与 1.4.0 相同
- 签名：同一套自签名证书

SHA-256：

```text
F1EB50FF4D320528CF524C9D7D9ED7611A9FAD6426BD90F8477F9267689B66DA
```

## Windows

- 文件：[网易云动态头像工具.exe](Windows/网易云动态头像工具.exe)
- 版本：1.0.0
- 系统：Windows 10 / 11 64 位，需要 Microsoft Edge WebView2 Runtime
- 功能：GIF / APNG / 动态 WebP 输入、扫码登录、自动 1:1 裁剪、设为动态头像
- 这是未签名的个人工具，Windows SmartScreen 可能提示“已保护你的电脑”
- 源码与说明：[desktop/README.md](../desktop/README.md)

SHA-256：

```text
D22631098A68A941419161A8E09926DD8C3D9A731F513F334C49A61CD03A5223
```

## 校验

本目录的 `SHA256SUMS.txt` 包含三个文件的校验值，可用 PowerShell 核对：

```powershell
Get-FileHash .\Android\NetEaseAvatar-Android-1.4.0-release.apk -Algorithm SHA256
Get-FileHash .\Android\NetEaseAvatar-Android-1.3.0-release.apk -Algorithm SHA256
Get-FileHash '.\Windows\网易云动态头像工具.exe' -Algorithm SHA256
```

仓库中不包含 Android 签名密钥、`keystore.properties` 或任何密码。Android 源码的签名配置在没有密钥时会生成未签名 release，调试构建不受影响。

## 版权与许可

- 本仓库是独立 fork，与原仓库作者及网易云音乐官方无隶属或背书关系；仅用于操作自己的账号。
- 原项目信息和版权归属：[NOTICE](../NOTICE)
- 第三方组件索引：[THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)
- Android 第三方声明：[android/THIRD_PARTY_NOTICES.md](../android/THIRD_PARTY_NOTICES.md)
- Windows 第三方声明：[desktop/THIRD_PARTY_NOTICES.txt](../desktop/THIRD_PARTY_NOTICES.txt)
- 完整许可证文本：[LICENSES/](../LICENSES/)

分发 APK/EXE 时，请将 `NOTICE`、第三方声明和对应许可证文本随二进制一起提供，或在 Release 页面明确链接它们。
