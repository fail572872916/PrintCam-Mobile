# PrintCam Mobile

把闲置安卓手机变成 3D 打印机的监控摄像头，用另一部手机远程看进度。摄像头端和观看端安装同一个 APK，局域网使用不需要账号或额外服务器。

**[下载最新 APK](https://github.com/fail572872916/PrintCam-Mobile/releases/latest)** · 最低 Android 8.0（API 26）

在发布页的 **Assets** 中下载 `.apk`，两台手机建议安装相同版本。当前提供的是可直接安装的调试签名包；如果旧版签名不同，需先备份录像和照片再卸载旧版。

## 快速开始

1. **摄像头手机**：连接家中 Wi-Fi，选择「这台手机作为摄像头」，授予相机权限，点「启动摄像头服务」。Android 13 及以上建议同时允许通知，便于查看运行状态。
2. **观看手机**：连接同一局域网，选择「这台手机用于查看」，扫描摄像头端的局域网二维码，或粘贴完整连接链接。保存设备后，下次打开会尝试连接上一次使用的摄像头。
3. **开始看画面**：在「监控」页确认「传输实时画面」开关已开启。点击画面可全屏，支持横竖屏；拍照、补光、对焦和录像在「控制」，照片与录像分别在「时间线」和「视频」。

同一网络内也可以用浏览器打开完整连接链接，使用内置的 MJPEG 监控页面。

## 画质和远程观看

| 场景 | 推荐设置 |
| --- | --- |
| 家中 Wi-Fi | 从 720p / 15 fps / 1600 Kbps 开始 |
| 移动网络或弱网 | 在「设置 → H.264实时视频」开启「公网省流」，默认 360p / 8 fps / 600 Kbps，可在 360p/480p、8～10 fps、500～800 Kbps 内调整 |

监控画面显示分辨率、渲染帧率、接收码率、估算延迟和丢帧统计。码率是编码目标，不是带宽上限；延迟依赖两端时间同步，不代表从相机到屏幕的完整耗时；丢帧读数用于看趋势，不等同于网络丢包数。若延迟越积越大或丢帧持续增长，先调低一级分辨率或码率。H.264 暂时无法出帧时，观看端会尝试用 JPEG 快照显示画面。

**外网观看**：两台手机安装并连接 [Tailscale](https://tailscale.com/)，确保在同一 Tailnet 中且互相可访问。将摄像头二维码切换到「Tailscale/VPN」，用观看手机扫码，再切到移动网络测试。**不要把 `8080` 转发到公网，也不要分享带访问令牌的链接或二维码。** 服务本身使用 HTTP，请仅在可信的局域网或私有 VPN 内访问。

## 长期运行与媒体

- 准备熄屏常开时，在摄像头端开启「长期运行模式」，将电池策略设为「不限制」，并在系统提供此选项时允许自启动。开机启动和异常恢复受 Android 版本及厂商后台策略限制；重启或强制停止后可能要手动打开应用并重新启动服务。
- 支持手动拍照、定时拍照、自动补光、录像和 5 秒短片。时间线只保留最近约 10 分钟的进度照片；重要媒体请及时保存到应用外。部分旧手机不支持直播时同时录像。
- 只需要间隔照片时可启用「省电定时拍照模式」；切换回实时观看时，观看端会尝试退出该模式。
- 长时间插电时请保持通风，不要使用电池鼓包或异常发热的设备，也不建议持续点亮手机闪光灯。

## 从源码构建

安装 JDK 17 和 Android SDK 35，用 Android Studio 打开项目并配置 SDK，或设置 `ANDROID_HOME`。仓库自带 Gradle 8.13 Wrapper。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

macOS/Linux 使用 `./gradlew testDebugUnitTest assembleDebug`。生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。

## HTTP API

所有接口均通过查询参数或请求头认证：

```text
?token=<访问令牌>
Authorization: Bearer <访问令牌>
```

| 路径 | 功能 |
|---|---|
| `/` | 响应式监控与控制页面 |
| `/stream` | MJPEG 实时流 |
| `/stream.h264` | H.264 低延迟实时流（PC26 v2 协议） |
| `/snapshot.jpg` | 当前 JPEG |
| `/api/status` | 摄像头、录像和设置状态 |
| `/api/settings?fps=10&quality=72&timelapse=60&torch=false` | 更新 JPEG、定时拍照与补光设置 |
| `/api/settings?videoHeight=720&videoFps=15&videoBitrateKbps=1600&publicLowData=false` | 更新 H.264 设置 |
| `/api/settings?eco=true&timelapse=300` | 关闭实时摄像头，每5分钟临时开启拍一张 |
| `/api/focus` | 中心自动对焦/测光 |
| `/api/capture` | 立即保存一张进度照片 |
| `/api/record/start` | 开始录像 |
| `/api/record/stop` | 停止录像 |
| `/api/clip/start?seconds=5` | 创建1～30秒的自动短片任务 |
| `/api/clip/status?id=...` | 查询短片任务，完成后自动下载 |
| `/api/clips` | 列出摄像头端保留的短片，断线后可再次下载 |
| `/api/timeline` | 列出进度照片 |
| `/api/recordings` | 列出录像 |

## 数据位置

照片和录像存放在应用专属外部目录，卸载应用时系统会一并删除：

```text
Android/data/com.codex.printcam/files/Pictures/PrintCam/timelapse
Android/data/com.codex.printcam/files/Movies/PrintCam/recordings
Android/data/com.codex.printcam/files/Movies/PrintCam/clips
```

## 后续路线

- 评估 WebRTC，改善跨公网延迟和弱网恢复。
- 增加多摄像头同屏、存储空间提醒和媒体管理。
- 探索打印状态接入和打印异常告警。
