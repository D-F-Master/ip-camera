# IP Camera — Android RTSP Camera Server

**English** | [中文说明](README.zh-CN.md)

Turn an Android device into a LAN IP camera. The app encodes the camera feed with **H.265 (HEVC)** or **H.264 (AVC)** and serves it over a built-in **RTSP server** with authentication — playable in VLC, ffplay, OpenCV or any RTSP-capable client.

[Latest release (APK)](../../releases/latest)

## Features

- **Home screen**
  - Live camera preview — always on, independent of the RTSP service
  - Service status tag with color dot: green = running, gray = idle, red = error
  - Local clock overlay on the preview; same clock is burned into the **encoded stream** as a time watermark
  - RTSP address display and **online client count** (updates every second)
  - *Start service / Stop service* and *Switch camera* buttons
- **Settings screen**
  - Live preview with **rotation (0°/90°/180°/270°)** and **horizontal mirror** — applied instantly and synced to the home preview and the RTSP stream
  - RTSP port, username, password (Basic / Digest auth)
  - Codec selection: H.265 / HEVC or H.264 / AVC
  - Camera device, resolution, frame rate, bitrate, keyframe interval
  - Auto-skip black cameras (legacy HAL devices with dead sensors)
  - All settings persisted locally; a running service restarts automatically after saving

## Playback

1. Install the APK, grant camera permission, tap *Start service*.
2. Open the displayed RTSP URL from any device on the same LAN, e.g.:

```
rtsp://<device-ip>:8554/          (default: admin / 123456)
```

- VLC: Media → Open Network Stream
- ffplay: `ffplay -rtsp_transport tcp rtsp://admin:123456@<device-ip>:8554/`
- OpenCV: `cv2.VideoCapture("rtsp://admin:123456@<device-ip>:8554/", cv2.CAP_FFMPEG)`

## Codec notes

- The app defaults to **H.265**. If the device has no HEVC encoder, it automatically **falls back to H.264** and shows a toast.
- RTP packetization: H.265 per RFC 7798 (Single NAL / FU), H.264 per RFC 6184 (FU-A); payload type 96, 90 kHz clock, TCP interleaved and UDP transports.
- Parameter sets (VPS/SPS/PPS or SPS/PPS) are injected into SDP (`sprop-*`) and prepended to each keyframe, so clients can join mid-stream.

## Verified on

| Device | SoC | Codec | Result |
|---|---|---|---|
| RK3568 board (Android 13) | RK3568 | H.264 (auto fallback) | OpenCV decode OK, ~140 mean luminance |
| msm8953 board (Android 9) | MSM8953 | H.265 | OpenCV decode OK, 1280×720, watermark visible |

## Building

Open the project in Android Studio, or from the command line (JDK 17 + Android SDK required):

```bash
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

- minSdk 24 (Android 7.0) · targetSdk 34 (Android 14)
- No root required; only the runtime camera permission.

## Project structure

```
app/src/main/java/com/example/ipcamera/
├── MainActivity.kt                  # Home UI, permission, service lifecycle, status/clients
├── SettingsActivity.kt              # Settings with live preview, rotation/mirror
├── camera/CameraController.kt       # Camera2 capture + MediaCodec, preview/stream split
├── camera/GlCameraRenderer.kt       # GL renderer: OES texture → encoder surface + time watermark + rotation/mirror
├── rtsp/RtspServer.kt               # RTSP server (auth, SDP, sessions, client count)
├── rtsp/RtpPacketizer.kt            # RTP packetization (RFC 7798 / RFC 6184)
└── util/Preferences.kt              # SharedPreferences persistence
```

## Known limitations

- The service lives inside the Activity; backgrounding/lock screen may cause the system to reclaim the camera (no foreground service keep-alive yet).
- No RTCP feedback or congestion control — fine for LAN use.
- H.265 requires a device with a hardware HEVC encoder (auto-falls back to H.264 otherwise).
