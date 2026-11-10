# USB Endoscope Camera Viewer

Free, open-source Android app for **USB endoscope / borescope / inspection cameras**.
No ads, no tracking, no internet permission.

## Features
- Live preview from any **UVC** (USB Video Class) camera over USB-C / micro-USB OTG
- MJPEG, YUYV, UYVY and NV12 formats; pick any resolution / frame rate the camera offers
- Rotate, mirror horizontally / vertically, pinch-to-zoom (double-tap to reset)
- Take photos (`Pictures/Endoscope`) and record H.264 MP4 video (`Movies/Endoscope`)
- Opens automatically when the camera is plugged in
- Works on Android 8.0+ without root

> WiFi endoscopes are not supported — only cameras that connect by USB cable.

## How it works
Most Android phones (including Xiaomi) don't expose external USB cameras through the Camera2 API,
so the app talks to the camera directly:

```
UsbManager (permission + file descriptor)
  → libusb (wrap fd, no device discovery)
    → libuvc (UVC negotiation + streaming)
      → libjpeg-turbo / YUV converters → RGBA
        → ANativeWindow (TextureView)   preview, transform via matrix
        → I420 → MediaCodec H.264 → MediaMuxer   recording
```

| Path | What |
| --- | --- |
| `app/src/main/cpp/uvc_camera.cpp` | Native camera: open, enumerate modes, stream, decode, render |
| `app/src/main/cpp/uvc_jni.cpp` | JNI bridge |
| `app/src/main/cpp/third_party/` | libusb, libuvc, libjpeg-turbo (git submodules, built from source) |
| `app/src/main/java/.../usb/UsbCameraManager.kt` | Detection, attach/detach, USB permission |
| `app/src/main/java/.../ui/ViewerViewModel.kt` | Connection state machine, capture, recording |
| `app/src/main/java/.../camera/VideoRecorder.kt` | MediaCodec + MediaMuxer MP4 writer |

## Building
```bash
git clone --recursive https://github.com/ruperstilcki/ruperstilcki-usb-endoscope-camera-viewer.git
cd ruperstilcki-usb-endoscope-camera-viewer
./gradlew assembleDebug        # needs Android SDK; NDK + CMake are installed automatically
```
Or open the folder in Android Studio. Release builds read signing config from an untracked
`keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).

## License
Apache License 2.0 — see [LICENSE](LICENSE).

Third-party: [libusb](https://libusb.info) (LGPL-2.1, shipped as a separate replaceable
`libusb-1.0.so`), [libuvc](https://github.com/libuvc/libuvc) (BSD-3-Clause),
[libjpeg-turbo](https://libjpeg-turbo.org) (IJG, BSD-3-Clause, zlib).
