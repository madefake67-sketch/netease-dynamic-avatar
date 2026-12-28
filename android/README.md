# 网易云动态头像 · Android 版

这是 [netease-dynamic-avatar](https://github.com/yuan-dev39/netease-dynamic-avatar) 的 Android 实现，沿用同一套“跳过 `/upload/img/op`、直传动画 WebP、原始 docId 设头像”的方法。

本仓库是独立 fork，与原仓库作者及网易云音乐官方均无隶属或背书关系。它不是网易云音乐官方应用，只用于操作自己的账号；请遵守平台规则，不要上传违规内容。

![首页](docs/preview.png)

![裁剪界面](docs/crop-preview.png)

## 功能

- 图片输入：GIF、APNG、动态 WebP，自动抽出画面并编码为动画 WebP。
- 视频输入：选择 1–5 秒片段后，可先选择 1:1 裁剪区域，再生成 320×320、10 帧/秒、1:1 的 GIF；可保存到相册。
- 设为头像：把同一段内容转为动态 WebP（180/240/300 可选，默认 240，最多 27 帧），走现有 upload 流程。
- 手动裁剪：图片和视频都支持 1:1 裁剪区域，可拖动位置、双指缩放，或使用“缩小/重置/放大”按钮；视频在转换前先选裁剪区域，生成后仍可再次调整。
- 重新生成：调整输出尺寸/画质会保留当前裁剪；重新打开裁剪会回到上次选择的区域。
- 原有图片流程保留：GIF / APNG / 动态 WebP 仍可正常作为动图输入。

## 下载

`main` 中最新 1.4.0 签名 APK：[dist/Android/NetEaseAvatar-Android-1.4.0-release.apk](../dist/Android/NetEaseAvatar-Android-1.4.0-release.apk)（视频先裁剪再转换）。

GitHub Releases：[Android 1.4.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.4.0)、[Android 1.3.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/android-v1.3.0)。

Windows 桌面工具见 [desktop/README.md](../desktop/README.md)。

版权与第三方许可：[NOTICE](../NOTICE) · [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) · [LICENSES/](../LICENSES/)

## 环境

- Android 7.0（API 24）及以上
- JDK 17 或更高
- Android SDK 34、NDK 26.1.10909125、CMake 3.22.1
- Gradle 8.7（仓库带 wrapper，见 `gradlew` / `gradlew.bat`）

## 构建

```bash
cd android
./gradlew :app:assembleDebug
```

Windows：

```powershell
cd android
.\gradlew.bat :app:assembleDebug
```

调试构建不需要签名密钥。需要发布签名时：

1. 复制 `keystore.properties.example` 为 `keystore.properties`；
2. 填入自己的 keystore 路径、别名和密码；
3. `.\gradlew.bat :app:assembleRelease`。

`keystore.properties`、`*.jks`、`local.properties` 和构建产物都在 `.gitignore` 中；**不要把签名密钥或密码提交到 GitHub**。

## 使用

1. 选图片或“选择短视频转 GIF（1–5 秒）”。
2. 生成后先点“调整裁剪（拖动/缩放）”选择 1:1 区域（裁剪框固定 1:1；框内位置和缩放自由）。
3. 视频可保存裁剪后的 GIF 到 `Pictures/NetEaseAvatar`，也可以登录后设为头像。
4. 登录通过网易云官方页面完成；App 内不保存密码。未登录时也可以使用 GIF 生成/保存功能。

## 限制与注意

- 视频支持范围取决于手机系统解码能力（常见 MP4/MOV/3GP 等）；视频只在本机处理。
- GIF 当前只对“短视频输入”提供保存；图片裁剪作用于设为头像的动态 WebP。
- 裁剪框固定为 1:1，不支持任意比例；GIF 与头像输出都是 1:1。
- APNG 在部分相册中不显示，可用“从文件选择”选取。
- 短于 1 秒的视频不会生成 GIF；一次最多选 5 秒（最多 50 帧 GIF）。
- Android 7–9 保存 GIF 时需要存储权限；Android 10 及以上使用 MediaStore，无需额外权限。
- 实现依赖手机 WebView；很旧的 WebView 可能影响登录/上传风控检查，遇到问题请先更新 Android System WebView。
- 目前主要验证环境为 Android 9 模拟器；不同厂商设备和真实手机的流程可能还需要实测。

## 目录

```
android/
├── app/                     # Android 应用源码（Java + JNI + H5 UI）
│   └── src/main/cpp/libwebp-1.5.0/  # 内置 libwebp 源码
├── keystore.properties.example
├── build.gradle
├── settings.gradle
├── gradle.properties
├── gradlew / gradlew.bat
└── docs/                    # 界面截图
```

## 方法与许可

- 方法来源：[yuan-dev39/netease-dynamic-avatar](https://github.com/yuan-dev39/netease-dynamic-avatar)，原仓库 MIT License。
- 本目录沿用仓库根目录的 MIT License；内置的 libwebp 按其自身许可证分发，见 `app/src/main/cpp/libwebp-1.5.0/COPYING`。
- 第三方依赖：`pl.droidsonroids.gif:android-gif-drawable:1.2.34`，按其自身许可证分发。
