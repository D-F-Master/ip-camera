# IP Camera — Android RTSP 摄像头服务

[English](README.md) | **中文说明**

把一台 Android 设备变成局域网 IP 摄像头。应用将摄像头画面用 **H.265 (HEVC)** 或 **H.264 (AVC)** 编码，通过内置 **RTSP 服务**（带认证）提供给局域网内的播放器 —— 支持 VLC、ffplay、OpenCV 等任何 RTSP 客户端。

[最新版本下载 (APK)](../../releases/latest)

## 功能

- **首页**
  - 实时摄像头预览 —— 常驻显示，与 RTSP 服务无关
  - 服务状态 tag 带圆点：绿色 = 运行中，灰色 = 未启动，红色 = 错误
  - 预览右上角显示本地时钟；同一时钟以时间水印形式**烧入编码流**
  - 显示 RTSP 地址与**在线客户端数量**（每秒刷新）
  - 「开启服务 / 停止服务」「切换摄像头」按钮
- **设置页**
  - 实时预览 + **旋转（0°/90°/180°/270°）** 和 **水平镜像**，点击立即生效，并同步到首页预览和 RTSP 推流画面
  - RTSP 端口、用户名、密码（支持 Basic / Digest 认证）
  - 编码选择：H.265 / HEVC 或 H.264 / AVC
  - 摄像头设备、分辨率、帧率、码率、关键帧间隔
  - 自动跳过无画面摄像头（针对旧 HAL 有坏传感器的问题）
  - 所有配置本地持久化；保存后正在运行的服务自动重启生效

## 播放

1. 安装 APK，授予摄像头权限，点击「开启服务」。
2. 在同一局域网的设备上打开显示的 RTSP 地址，例如：

```
rtsp://<设备IP>:8554/          （默认账号 admin / 123456）
```

- VLC：媒体 → 打开网络串流
- ffplay：`ffplay -rtsp_transport tcp rtsp://admin:123456@<设备IP>:8554/`
- OpenCV：`cv2.VideoCapture("rtsp://admin:123456@<设备IP>:8554/", cv2.CAP_FFMPEG)`

## 编码说明

- 默认使用 **H.265**。设备没有 HEVC 编码器时自动**回退到 H.264** 并提示。
- RTP 打包：H.265 按 RFC 7798（Single NAL / FU），H.264 按 RFC 6184（FU-A）；动态负载 96，90kHz 时钟，支持 TCP interleaved 和 UDP 传输。
- 参数集（VPS/SPS/PPS 或 SPS/PPS）写入 SDP（`sprop-*`），并在每个关键帧前插入，客户端中途加入也能正常解码。

## 实测设备

| 设备 | SoC | 编码 | 结果 |
|---|---|---|---|
| RK3568 开发板（Android 13） | RK3568 | H.264（自动回退） | OpenCV 解码正常 |
| msm8953 开发板（Android 9） | MSM8953 | H.265 | OpenCV 解码正常，1280×720，水印清晰 |

## 编译

用 Android Studio 打开项目，或命令行编译（需 JDK 17 + Android SDK）：

```bash
./gradlew assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

- minSdk 24（Android 7.0）· targetSdk 34（Android 14）
- 不需要 root，仅需运行时相机权限。

## 目录结构

```
app/src/main/java/com/example/ipcamera/
├── MainActivity.kt                  # 首页 UI、权限、服务生命周期、状态/在线客户端
├── SettingsActivity.kt              # 设置页（实时预览、旋转/镜像）
├── camera/CameraController.kt       # Camera2 采集 + MediaCodec，预览/推流分离
├── camera/GlCameraRenderer.kt       # GL 渲染：OES 纹理 → 编码器输入面 + 时间水印 + 旋转/镜像
├── rtsp/RtspServer.kt               # RTSP 服务（认证、SDP、会话、在线客户端数）
├── rtsp/RtpPacketizer.kt            # RTP 打包（RFC 7798 / RFC 6184）
└── util/Preferences.kt              # SharedPreferences 持久化
```

## 已知限制

- 服务运行在 Activity 内，切后台或锁屏时系统可能回收摄像头（暂无前台 Service 保活）。
- 未实现 RTCP 反馈与拥塞控制，适用于局域网场景。
- H.265 需要设备有硬件 HEVC 编码器，否则自动回退 H.264。
