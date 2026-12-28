# 网易云音乐动态头像工具

一个 Windows 桌面小工具：选择 GIF / 动画 WebP / APNG，扫码登录网易云音乐，一键把头像换成保持动画的动态头像。

已构建的 Windows 版本见 [dist/Windows/网易云动态头像工具.exe](../dist/Windows/网易云动态头像工具.exe)。GitHub Release：[Windows Desktop 1.0.0](https://github.com/madefake67-sketch/netease-dynamic-avatar/releases/tag/desktop-v1.0.0)。

本仓库是独立 fork，与原仓库作者及网易云音乐官方均无隶属或背书关系；本工具只用于操作自己的账号。版权与第三方许可见 [NOTICE](../NOTICE) 和 [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt)。

- **不需要安装 Python**（发布版是单个 exe）
- 登录使用网易云音乐官方网页登录接口，二维码在本机生成
- 自动裁成 1:1、自动抽帧、自动压到 5 MB 以内
- 只操作**当前登录账号**，不会保存密码
- 登录状态保存在本机，可以一键退出登录

## 直接使用

双击 `网易云动态头像工具.exe`。首次启动需要几秒钟加载内嵌浏览器组件。

### 操作步骤

1. 点击「选择文件」，选一张会动的 GIF（也支持动画 WebP / APNG）。
2. 在右侧点击「登录网易云音乐」，用手机网易云音乐 App 或微信扫码并在手机上确认。
3. 点击「开始更换头像」。
4. 看到绿色「动态头像已设置成功」，并且原图 / 180 / 140 / 60 尺寸都显示 6 帧（以实际帧数为准）即可。
5. 如果网易云客户端仍显示旧头像，重新打开客户端，或稍等缓存刷新。

顺序也可以反过来：先登录，再选择动图。

### 运行要求

- Windows 10 / Windows 11，64 位
- Microsoft Edge WebView2 Runtime。Windows 11 和多数 Windows 10 已自带；缺少时工具会提示并给出微软官方下载入口
- 首次登录需要能访问 `music.163.com`

### 参数说明

- 输出尺寸：180 / 240 / 300 像素，默认 240
- 画质：55 / 65 / 75 / 85，默认 75
- 默认最多保留 27 帧；源动图帧数更多时会均匀抽帧，并保持总时长基本不变
- 源文件不是正方形时会居中裁成 1:1
- 输出始终是动画 WebP，会自动尝试压缩到 5 MB 以下

## 为什么最终是动画 WebP 而不是 GIF？

网易云网页版「更换头像」上传后会调用 `/upload/img/op` 裁切并重新编码，动图会被压成静态 JPEG。这个工具参考了
[`yuan-dev39/netease-dynamic-avatar`](https://github.com/yuan-dev39/netease-dynamic-avatar) 的方案：

1. 把 GIF 转成动画 WebP
2. 把原始动画字节直传网易云 NOS，跳过 `/upload/img/op`
3. 用原始 `docId` 调设置头像接口
4. 从 CDN 回读原图及多个尺寸，确认动画帧仍然存在

因此最终头像 URL 可能仍以 `.jpg` 结尾，但内容其实是动画 WebP，这是正常现象。

## 登录与隐私

- 二维码在本地生成，登录在工具内的隐藏 WebView2 中完成
- 只访问 `music.163.com`、网易云 NOS / CDN 等官方域名，不使用第三方的登录或上传服务
- 登录状态保存在 `%LOCALAPPDATA%\NetEaseDynamicAvatar\webview2`，相当于保存了网易云的浏览器登录 Cookie
- 点击「退出登录」会调用退出接口并清空工具内嵌浏览器的 Cookie
- 日志位于 `%LOCALAPPDATA%\NetEaseDynamicAvatar\logs`，不记录 Cookie、登录令牌或风控令牌
- 只用于你自己的账号；不要用它操作未授权的账号

## 常见问题

| 现象 | 处理 |
| --- | --- |
| Windows 提示“已保护你的电脑” | 这是未签名个人工具，点击「更多信息 → 仍要运行」 |
| 提示缺少 WebView2 Runtime | 按提示打开微软官方下载页面并安装，然后重启工具 |
| 二维码一直不显示 / 正在连接 | 检查网络，点击「重试连接」；确认 WebView2 Runtime 已安装 |
| 扫码后提示安全环境风险（8821） | 点击「刷新二维码」重试；仍有问题可稍后再试或更新网易云 App |
| 提示获取安全令牌失败 | 网易云风控参数可能已更新，请查看项目是否有新版本，或把日志反馈给开发者 |
| 更换成功后客户端仍是旧图 | 重新打开网易云客户端；手机端可能有本地头像缓存 |
| 登录状态失效 | 在工具中重新扫码登录即可 |
| 想彻底清除本机登录状态 | 退出工具后删除 `%LOCALAPPDATA%\NetEaseDynamicAvatar` 文件夹 |

日志目录里的 `app.log` 只包含流程日志和错误信息，不包含登录凭据。

## 从源码运行 / 重新打包

需要 Python 3.12（Windows 64 位）。

```powershell
python -m pip install -r requirements.txt
python app.py
```

打包：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

`build.ps1` 会把依赖安装到 `.\\libs`（不改动全局 Python 环境），再用 PyInstaller 输出 `dist\NetEaseDynamicAvatar.exe`。

> 如果打包后 exe 无法启动，请把它复制到普通的本地目录再运行，避免放在只读或受限目录中。

内部自检（不需要打开界面）：

```powershell
python app.py --selftest input.gif selftest.json
python app.py --smoke smoke.json
```

- `--selftest` 检查 GIF → 动画 WebP 转换、帧校验和二维码生成
- `--smoke` 用隐藏窗口检查 WebView2、网易云接口和风控令牌

### 文件结构

```
app.py             主程序、登录/上传流程、pywebview 窗口
avatar_core.py     GIF 转换、WebP 校验、二维码、NOS 上传、CDN 回读
ui.html            本地界面（内联 CSS/JS）
icon.ico / icon.png
make_icon.py       生成图标
build.ps1          一键打包
requirements.txt
version_info.txt   Windows 文件属性
```

## 参考与声明

- 方法来源：[`yuan-dev39/netease-dynamic-avatar`](https://github.com/yuan-dev39/netease-dynamic-avatar)，MIT License
- 界面使用了 [pywebview](https://pywebview.flowrl.com/)（BSD）和 [Pillow](https://python-pillow.org/)（MIT-CMU）
- 本项目与网易云音乐官方无关，仅用于个人账号的桌面小工具
- 请只更换自己的头像，并遵守网易云音乐的服务条款
