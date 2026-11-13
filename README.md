# USB Endoscope Camera Viewer

Free, open-source Android app for **USB endoscope / borescope / inspection cameras**.
Plug the camera into your phone and see the live picture. No ads, no tracking, no internet permission.

<p>
  <img src="docs/store/screenshot-1.png" width="49%" alt="Live view of a circuit board connector">
  <img src="docs/store/screenshot-2.png" width="49%" alt="Live view of a sink drain">
  <img src="docs/store/screenshot-3.png" width="49%" alt="Live view inside a pipe">
  <img src="docs/store/screenshot-4.png" width="49%" alt="Photo and video capture">
</p>

## Download
- **Google Play** — coming soon.
- **APK** — from the [Releases](https://github.com/ruperstilcki/ruperstilcki-usb-endoscope-camera-viewer/releases) page.
  Open the `.apk` on your phone and allow installing from that source when Android asks.

> If you installed the APK from GitHub and later want the Google Play version, uninstall the
> APK first: the two builds are signed with different keys, so Android won't update one with the other.

## Features
- Live preview from any **UVC** (USB Video Class) camera over USB-C or a micro-USB OTG adapter
- MJPEG, YUYV, UYVY and NV12 formats; pick any resolution / frame rate the camera offers
- Take photos (`Pictures/Endoscope`) and record H.264 MP4 video (`Movies/Endoscope`)
- Digital zoom 1× / 2× / 4×, pinch to zoom, drag to move around, double-tap a spot to zoom in on it
- Rotate 90° and mirror horizontally / vertically; settings are remembered
- Portrait and landscape layouts
- Choose which app opens your photos and videos (long-press a thumbnail for a one-time choice)
- Opens automatically when the camera is plugged in
- Android 8.0+ without root

> Wi-Fi endoscopes are not supported — only cameras that connect by USB cable.

## Usage
1. Plug the endoscope into the phone (directly or through a USB OTG adapter).
2. Android asks which app should handle the camera — pick **USB Endoscope Camera Viewer**.
3. Allow **Camera** and **USB** access. Android requires the Camera permission before any app may
   open a USB video camera; the app never uses the phone's built-in cameras.
4. Tap the chip in the top-left corner to change resolution / frame rate, and the options button
   to rotate, mirror or set default viewer apps.

### Troubleshooting
| Problem | Try |
| --- | --- |
| Nothing happens when plugging in | Turn on **OTG** in phone settings (some Xiaomi, Oppo, Vivo, Realme phones switch it off automatically after a few minutes). |
| Image is choppy or low fps | Pick a lower resolution or the **MJPEG** format from the top-left chip. |
| "No frames from the camera" | Try a lower resolution or another OTG adapter / cable. |
| Camera is not detected at all | It may not be a UVC camera. Please open an issue with the camera model. |

Tested cameras and phones are welcome as [issues](https://github.com/ruperstilcki/ruperstilcki-usb-endoscope-camera-viewer/issues) —
please include the phone model, Android version and camera name shown in the app.

## Privacy
The app has no internet permission and collects no data. See the [privacy policy](docs/privacy-policy.md).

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
| `app/src/main/java/.../ui/MediaOpener.kt` | Opening photos/videos in the chosen viewer app |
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
