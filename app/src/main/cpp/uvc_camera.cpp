#include "uvc_camera.h"

#include "image_convert.h"

#include <android/log.h>
#include <turbojpeg.h>

#include <cstring>
#include <ctime>

#define TAG "UvcCamera"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

int64_t nowUs() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000 + ts.tv_nsec / 1000;
}

uvc_frame_format toUvc(StreamFormat f) {
    switch (f) {
        case StreamFormat::MJPEG: return UVC_FRAME_FORMAT_MJPEG;
        case StreamFormat::YUYV: return UVC_FRAME_FORMAT_YUYV;
        case StreamFormat::UYVY: return UVC_FRAME_FORMAT_UYVY;
        case StreamFormat::NV12: return UVC_FRAME_FORMAT_NV12;
    }
    return UVC_FRAME_FORMAT_ANY;
}

bool fromFormatDesc(const uvc_format_desc_t *fmt, StreamFormat *out) {
    if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG) {
        *out = StreamFormat::MJPEG;
        return true;
    }
    if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED) {
        switch (uvc_frame_format_for_guid(const_cast<uint8_t *>(fmt->guidFormat))) {
            case UVC_FRAME_FORMAT_YUYV: *out = StreamFormat::YUYV; return true;
            case UVC_FRAME_FORMAT_UYVY: *out = StreamFormat::UYVY; return true;
            case UVC_FRAME_FORMAT_NV12: *out = StreamFormat::NV12; return true;
            default: return false;
        }
    }
    return false;
}

}  // namespace

UvcCamera::~UvcCamera() { close(); }

std::string UvcCamera::open(int fd) {
    close();

    // Android apps cannot enumerate /dev/bus/usb; we only ever wrap the fd UsbManager gave us.
    libusb_init_option opts[2];
    opts[0].option = LIBUSB_OPTION_NO_DEVICE_DISCOVERY;
    opts[0].value.ival = 0;
    opts[1].option = LIBUSB_OPTION_LOG_LEVEL;
    opts[1].value.ival = LIBUSB_LOG_LEVEL_WARNING;  // USB errors show up in logcat (tag "libusb")
    int r = libusb_init_context(&usb_, opts, 2);
    if (r != LIBUSB_SUCCESS) {
        usb_ = nullptr;
        return std::string("libusb init failed: ") + libusb_error_name(r);
    }

    uvc_error_t ur = uvc_init(&uvc_, usb_);
    if (ur != UVC_SUCCESS) {
        uvc_ = nullptr;
        close();
        return std::string("UVC init failed: ") + uvc_strerror(ur);
    }

    // libuvc only spawns its own event thread when it owns the libusb context; we pump events.
    eventsRunning_ = true;
    eventThread_ = std::thread([this] {
        while (eventsRunning_) {
            timeval tv{0, 100 * 1000};
            libusb_handle_events_timeout_completed(usb_, &tv, nullptr);
        }
    });

    ur = uvc_wrap(fd, uvc_, &devh_);
    if (ur != UVC_SUCCESS) {
        devh_ = nullptr;
        close();
        return std::string("Not a supported UVC camera (") + uvc_strerror(ur) + ")";
    }

    jpeg_ = tj3Init(TJINIT_DECOMPRESS);
    LOGI("camera opened, %zu modes", modes().size());
    return "";
}

void UvcCamera::close() {
    stop();
    if (devh_) {
        uvc_close(devh_);
        devh_ = nullptr;
    }
    if (eventThread_.joinable()) {
        eventsRunning_ = false;
        if (usb_) libusb_interrupt_event_handler(usb_);
        eventThread_.join();
    }
    if (uvc_) {
        uvc_exit(uvc_);  // does not free usb_ because we own it
        uvc_ = nullptr;
    }
    if (usb_) {
        libusb_exit(usb_);
        usb_ = nullptr;
    }
    if (jpeg_) {
        tj3Destroy(static_cast<tjhandle>(jpeg_));
        jpeg_ = nullptr;
    }
    setWindow(nullptr);
}

std::vector<StreamMode> UvcCamera::modes() const {
    std::vector<StreamMode> out;
    if (!devh_) return out;
    for (const uvc_format_desc_t *fmt = uvc_get_format_descs(devh_); fmt; fmt = fmt->next) {
        StreamFormat sf;
        if (!fromFormatDesc(fmt, &sf)) continue;
        for (const uvc_frame_desc_t *fr = fmt->frame_descs; fr; fr = fr->next) {
            if (fr->intervals) {
                for (const uint32_t *iv = fr->intervals; *iv; ++iv) {
                    out.push_back({sf, fr->wWidth, fr->wHeight, static_cast<int>(10000000 / *iv)});
                }
            } else if (fr->dwMinFrameInterval) {
                out.push_back({sf, fr->wWidth, fr->wHeight,
                               static_cast<int>(10000000 / fr->dwMinFrameInterval)});
            }
        }
    }
    return out;
}

std::string UvcCamera::start(const StreamMode &mode) {
    if (!devh_) return "Camera not open";
    stop();

    uvc_stream_ctrl_t ctrl;
    uvc_error_t r = uvc_get_stream_ctrl_format_size(devh_, &ctrl, toUvc(mode.format),
                                                    mode.width, mode.height, mode.fps);
    if (r != UVC_SUCCESS) {
        return std::string("Mode not supported: ") + uvc_strerror(r);
    }

    mode_ = mode;
    {
        std::lock_guard<std::mutex> lock(frameMutex_);
        frameW_ = mode.width;
        frameH_ = mode.height;
        rgba_.assign(static_cast<size_t>(frameW_) * frameH_ * 4, 0);
    }
    {
        std::lock_guard<std::mutex> lock(windowMutex_);
        windowW_ = windowH_ = 0;  // force geometry update
    }

    r = uvc_start_streaming(devh_, &ctrl, &UvcCamera::frameCallback, this, 0);
    if (r != UVC_SUCCESS) {
        return std::string("Could not start stream: ") + uvc_strerror(r);
    }
    streaming_ = true;
    LOGI("streaming %dx%d@%d fmt=%d", mode.width, mode.height, mode.fps, (int) mode.format);
    return "";
}

void UvcCamera::stop() {
    if (streaming_.exchange(false) && devh_) {
        uvc_stop_streaming(devh_);
    }
    clearRecording();
}

void UvcCamera::setWindow(ANativeWindow *window) {
    std::lock_guard<std::mutex> lock(windowMutex_);
    if (window_) ANativeWindow_release(window_);
    window_ = window;
    windowW_ = windowH_ = 0;
}

void UvcCamera::frameCallback(uvc_frame_t *frame, void *user) {
    static_cast<UvcCamera *>(user)->onFrame(frame);
}

void UvcCamera::onFrame(uvc_frame_t *frame) {
    if (!streaming_) return;
    if (static_cast<int>(frame->width) != frameW_ || static_cast<int>(frame->height) != frameH_) {
        errorCount_++;
        return;
    }
    if (!decode(frame)) {
        errorCount_++;
        return;
    }
    frameCount_++;
    render();

    std::lock_guard<std::mutex> lock(recordMutex_);
    if (record_) {
        const int64_t now = nowUs();
        if (recStartUs_ < 0) recStartUs_ = now;
        const size_t size = static_cast<size_t>(frameW_) * frameH_ * 3 / 2;
        i420_.resize(size);
        {
            std::lock_guard<std::mutex> fl(frameMutex_);
            const float zoom = zoom_.load();
            const uint8_t *src = rgba_.data();
            if (zoom > 1.01f) {
                zoomed_.resize(rgba_.size());
                convert::zoomRgba(rgba_.data(), zoomed_.data(), frameW_, frameH_, zoom, zoomCx_.load(), zoomCy_.load());
                src = zoomed_.data();
            }
            convert::rgbaToI420(src, i420_.data(), frameW_, frameH_, recMirrorH_, recMirrorV_);
        }
        record_(i420_.data(), size, now - recStartUs_);
    }
}

bool UvcCamera::decode(uvc_frame_t *frame) {
    std::lock_guard<std::mutex> lock(frameMutex_);
    auto *src = static_cast<const uint8_t *>(frame->data);
    switch (frame->frame_format) {
        case UVC_FRAME_FORMAT_MJPEG: {
            auto tj = static_cast<tjhandle>(jpeg_);
            if (!tj || frame->data_bytes < 4) return false;
            if (tj3DecompressHeader(tj, src, frame->data_bytes) != 0) return false;
            if (tj3Get(tj, TJPARAM_JPEGWIDTH) != frameW_ || tj3Get(tj, TJPARAM_JPEGHEIGHT) != frameH_) {
                return false;
            }
            // Cheap cameras often send slightly corrupt frames; accept warnings, reject fatal errors.
            if (tj3Decompress8(tj, src, frame->data_bytes, rgba_.data(), frameW_ * 4, TJPF_RGBA) != 0 &&
                tj3GetErrorCode(tj) == TJERR_FATAL) {
                return false;
            }
            return true;
        }
        case UVC_FRAME_FORMAT_YUYV:
            if (frame->data_bytes < static_cast<size_t>(frameW_) * frameH_ * 2) return false;
            convert::yuyvToRgba(src, frame->step ? frame->step : frameW_ * 2, rgba_.data(), frameW_, frameH_);
            return true;
        case UVC_FRAME_FORMAT_UYVY:
            if (frame->data_bytes < static_cast<size_t>(frameW_) * frameH_ * 2) return false;
            convert::uyvyToRgba(src, frame->step ? frame->step : frameW_ * 2, rgba_.data(), frameW_, frameH_);
            return true;
        case UVC_FRAME_FORMAT_NV12:
            if (frame->data_bytes < static_cast<size_t>(frameW_) * frameH_ * 3 / 2) return false;
            convert::nv12ToRgba(src, rgba_.data(), frameW_, frameH_);
            return true;
        default:
            return false;
    }
}

void UvcCamera::render() {
    std::lock_guard<std::mutex> lock(windowMutex_);
    if (!window_) return;
    if (windowW_ != frameW_ || windowH_ != frameH_) {
        if (ANativeWindow_setBuffersGeometry(window_, frameW_, frameH_, WINDOW_FORMAT_RGBA_8888) != 0) {
            return;
        }
        windowW_ = frameW_;
        windowH_ = frameH_;
    }
    ANativeWindow_Buffer buf;
    if (ANativeWindow_lock(window_, &buf, nullptr) != 0) return;
    {
        std::lock_guard<std::mutex> fl(frameMutex_);
        const int rows = buf.height < frameH_ ? buf.height : frameH_;
        const int cols = buf.width < frameW_ ? buf.width : frameW_;
        auto *dst = static_cast<uint8_t *>(buf.bits);
        for (int y = 0; y < rows; ++y) {
            memcpy(dst + static_cast<size_t>(y) * buf.stride * 4,
                   rgba_.data() + static_cast<size_t>(y) * frameW_ * 4,
                   static_cast<size_t>(cols) * 4);
        }
    }
    ANativeWindow_unlockAndPost(window_);
}

bool UvcCamera::copyLatestFrame(uint8_t *dst, int width, int height, int dstStride) {
    std::lock_guard<std::mutex> lock(frameMutex_);
    if (width != frameW_ || height != frameH_ || rgba_.empty() || frameCount_ == 0) return false;
    for (int y = 0; y < height; ++y) {
        memcpy(dst + static_cast<size_t>(y) * dstStride,
               rgba_.data() + static_cast<size_t>(y) * width * 4,
               static_cast<size_t>(width) * 4);
    }
    return true;
}

void UvcCamera::setRecording(RecordCallback cb, bool mirrorH, bool mirrorV) {
    std::lock_guard<std::mutex> lock(recordMutex_);
    record_ = std::move(cb);
    recMirrorH_ = mirrorH;
    recMirrorV_ = mirrorV;
    recStartUs_ = -1;
}

void UvcCamera::clearRecording() {
    std::lock_guard<std::mutex> lock(recordMutex_);
    record_ = nullptr;
    recStartUs_ = -1;
}
