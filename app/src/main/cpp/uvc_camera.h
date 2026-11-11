#pragma once

#include <android/native_window.h>

#include <atomic>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

extern "C" {
#include <libusb.h>
#include <libuvc/libuvc.h>
}

// Pixel formats exposed to Kotlin (must match UvcCamera.kt).
enum class StreamFormat : int {
    MJPEG = 1,
    YUYV = 2,
    UYVY = 3,
    NV12 = 4,
};

struct StreamMode {
    StreamFormat format;
    int width;
    int height;
    int fps;
};

/** Called with an I420 frame while recording is enabled. Runs on libuvc's callback thread. */
using RecordCallback = std::function<void(const uint8_t *i420, size_t size, int64_t ptsUs)>;

class UvcCamera {
public:
    UvcCamera() = default;
    ~UvcCamera();

    UvcCamera(const UvcCamera &) = delete;
    UvcCamera &operator=(const UvcCamera &) = delete;

    /** Opens the device from an Android UsbDeviceConnection file descriptor. Returns "" on success. */
    std::string open(int fd);
    void close();

    std::vector<StreamMode> modes() const;

    /** Returns "" on success, otherwise a human readable error. */
    std::string start(const StreamMode &mode);
    void stop();

    void setWindow(ANativeWindow *window);  // takes ownership of one reference

    /** Copies the latest decoded RGBA frame into dst (width*height*4). */
    bool copyLatestFrame(uint8_t *dst, int width, int height, int dstStride);

    void setRecording(RecordCallback cb, bool mirrorH, bool mirrorV);
    void clearRecording();

    /** Digital zoom for recorded video around (cx, cy) in 0..1 frame coordinates. */
    void setZoom(float zoom, float cx, float cy) {
        zoomCx_.store(cx);
        zoomCy_.store(cy);
        zoom_.store(zoom < 1.f ? 1.f : zoom);
    }

    int64_t frameCount() const { return frameCount_.load(); }
    int64_t errorCount() const { return errorCount_.load(); }

private:
    static void frameCallback(uvc_frame_t *frame, void *user);
    void onFrame(uvc_frame_t *frame);
    bool decode(uvc_frame_t *frame);
    void render();

    libusb_context *usb_ = nullptr;
    uvc_context_t *uvc_ = nullptr;
    uvc_device_handle_t *devh_ = nullptr;

    std::thread eventThread_;
    std::atomic<bool> eventsRunning_{false};
    std::atomic<bool> streaming_{false};

    StreamMode mode_{};
    void *jpeg_ = nullptr;  // tjhandle

    std::mutex frameMutex_;  // guards rgba_
    std::vector<uint8_t> rgba_;
    int frameW_ = 0, frameH_ = 0;

    std::mutex windowMutex_;
    ANativeWindow *window_ = nullptr;
    int windowW_ = 0, windowH_ = 0;

    std::mutex recordMutex_;
    RecordCallback record_;
    bool recMirrorH_ = false, recMirrorV_ = false;
    std::vector<uint8_t> i420_;
    std::vector<uint8_t> zoomed_;
    std::atomic<float> zoom_{1.f};
    std::atomic<float> zoomCx_{0.5f};
    std::atomic<float> zoomCy_{0.5f};
    int64_t recStartUs_ = -1;

    std::atomic<int64_t> frameCount_{0};
    std::atomic<int64_t> errorCount_{0};
};
