// JNI bridge for io.github.ruperstilcki.endoscopeviewer.camera.UvcCamera
#include "uvc_camera.h"

#include <android/bitmap.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <pthread.h>

namespace {

JavaVM *gVm = nullptr;
pthread_key_t gEnvKey;

/** Attaches the calling native thread once; detaches automatically when that thread exits. */
JNIEnv *envForThread() {
    JNIEnv *env = nullptr;
    if (gVm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_OK) return env;
    if (gVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return nullptr;
    pthread_setspecific(gEnvKey, env);
    return env;
}

struct Handle {
    UvcCamera camera;
    jobject owner = nullptr;  // global ref to the Kotlin UvcCamera
    jmethodID onRecordFrame = nullptr;
};

Handle *H(jlong h) { return reinterpret_cast<Handle *>(h); }

void throwIo(JNIEnv *env, const std::string &msg) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls) env->ThrowNew(cls, msg.c_str());
}

}  // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    gVm = vm;
    pthread_key_create(&gEnvKey, [](void *) { gVm->DetachCurrentThread(); });
    return JNI_VERSION_1_6;
}

#define JNI_FN(name) Java_io_github_ruperstilcki_endoscopeviewer_camera_UvcCamera_##name

extern "C" JNIEXPORT jlong JNICALL
JNI_FN(nativeOpen)(JNIEnv *env, jobject thiz, jint fd) {
    auto *h = new Handle();
    std::string err = h->camera.open(fd);
    if (!err.empty()) {
        delete h;
        throwIo(env, err);
        return 0;
    }
    h->owner = env->NewGlobalRef(thiz);
    jclass cls = env->GetObjectClass(thiz);
    h->onRecordFrame = env->GetMethodID(cls, "onRecordFrame", "(Ljava/nio/ByteBuffer;J)V");
    return reinterpret_cast<jlong>(h);
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeClose)(JNIEnv *env, jobject, jlong handle) {
    Handle *h = H(handle);
    if (!h) return;
    h->camera.close();
    if (h->owner) env->DeleteGlobalRef(h->owner);
    delete h;
}

/** Returns a flat array of (format, width, height, fps) quadruples. */
extern "C" JNIEXPORT jintArray JNICALL
JNI_FN(nativeGetModes)(JNIEnv *env, jobject, jlong handle) {
    auto modes = H(handle)->camera.modes();
    std::vector<jint> flat;
    flat.reserve(modes.size() * 4);
    for (const auto &m : modes) {
        flat.push_back(static_cast<jint>(m.format));
        flat.push_back(m.width);
        flat.push_back(m.height);
        flat.push_back(m.fps);
    }
    jintArray arr = env->NewIntArray(static_cast<jsize>(flat.size()));
    env->SetIntArrayRegion(arr, 0, static_cast<jsize>(flat.size()), flat.data());
    return arr;
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeStart)(JNIEnv *env, jobject, jlong handle, jint format, jint width, jint height, jint fps) {
    std::string err = H(handle)->camera.start({static_cast<StreamFormat>(format), width, height, fps});
    if (!err.empty()) throwIo(env, err);
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeStop)(JNIEnv *, jobject, jlong handle) {
    H(handle)->camera.stop();
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeSetSurface)(JNIEnv *env, jobject, jlong handle, jobject surface) {
    H(handle)->camera.setWindow(surface ? ANativeWindow_fromSurface(env, surface) : nullptr);
}

extern "C" JNIEXPORT jboolean JNICALL
JNI_FN(nativeCopyFrame)(JNIEnv *env, jobject, jlong handle, jobject bitmap) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    bool ok = H(handle)->camera.copyLatestFrame(static_cast<uint8_t *>(pixels),
                                                static_cast<int>(info.width),
                                                static_cast<int>(info.height),
                                                static_cast<int>(info.stride));
    AndroidBitmap_unlockPixels(env, bitmap);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
JNI_FN(nativeFrameCount)(JNIEnv *, jobject, jlong handle) {
    return H(handle)->camera.frameCount();
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeSetZoom)(JNIEnv *, jobject, jlong handle, jfloat zoom, jfloat cx, jfloat cy) {
    H(handle)->camera.setZoom(zoom, cx, cy);
}

extern "C" JNIEXPORT void JNICALL
JNI_FN(nativeSetRecording)(JNIEnv *, jobject, jlong handle, jboolean enabled, jboolean mirrorH,
                           jboolean mirrorV) {
    Handle *h = H(handle);
    if (!enabled) {
        h->camera.clearRecording();
        return;
    }
    h->camera.setRecording(
            [h](const uint8_t *data, size_t size, int64_t ptsUs) {
                JNIEnv *env = envForThread();
                if (!env) return;
                jobject buf = env->NewDirectByteBuffer(const_cast<uint8_t *>(data),
                                                       static_cast<jlong>(size));
                env->CallVoidMethod(h->owner, h->onRecordFrame, buf, static_cast<jlong>(ptsUs));
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(buf);
            },
            mirrorH, mirrorV);
}
