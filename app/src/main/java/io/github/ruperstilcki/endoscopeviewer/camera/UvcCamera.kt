package io.github.ruperstilcki.endoscopeviewer.camera

import android.graphics.Bitmap
import android.view.Surface
import java.io.IOException
import java.nio.ByteBuffer

enum class PixelFormat(val id: Int, val label: String) {
    MJPEG(1, "MJPEG"),
    YUYV(2, "YUYV"),
    UYVY(3, "UYVY"),
    NV12(4, "NV12");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id }
    }
}

data class StreamMode(val format: PixelFormat, val width: Int, val height: Int, val fps: Int) {
    val label: String get() = "${width}×$height · $fps fps · ${format.label}"
    val key: String get() = "${format.id}:$width:$height:$fps"

    companion object {
        fun fromKey(key: String): StreamMode? {
            val p = key.split(':').mapNotNull { it.toIntOrNull() }
            if (p.size != 4) return null
            return PixelFormat.fromId(p[0])?.let { StreamMode(it, p[1], p[2], p[3]) }
        }
    }
}

/** Receives I420 frames while recording. Called on a native thread; the buffer is only valid during the call. */
fun interface RecordSink {
    fun onFrame(i420: ByteBuffer, ptsUs: Long)
}

/**
 * Thin Kotlin wrapper over the native libuvc camera. Methods are synchronized so the UI thread
 * can swap the preview surface while the camera thread opens, starts or closes the stream.
 */
class UvcCamera private constructor() {
    private var handle = 0L

    @Volatile
    private var recordSink: RecordSink? = null

    val isOpen: Boolean get() = handle != 0L

    val modes: List<StreamMode>
        @Synchronized get() {
            check(isOpen)
            val flat = nativeGetModes(handle)
            return (flat.indices step 4).mapNotNull { i ->
                PixelFormat.fromId(flat[i])?.let { StreamMode(it, flat[i + 1], flat[i + 2], flat[i + 3]) }
            }.distinct()
        }

    val frameCount: Long @Synchronized get() = if (isOpen) nativeFrameCount(handle) else 0L

    @Synchronized
    @Throws(IOException::class)
    fun start(mode: StreamMode) {
        check(isOpen)
        nativeStart(handle, mode.format.id, mode.width, mode.height, mode.fps)
    }

    @Synchronized
    fun stop() {
        if (isOpen) nativeStop(handle)
    }

    @Synchronized
    fun setSurface(surface: Surface?) {
        if (isOpen) nativeSetSurface(handle, surface)
    }

    /** Copies the newest frame into [bitmap] (ARGB_8888, same size as the stream). */
    @Synchronized
    fun copyFrame(bitmap: Bitmap): Boolean = isOpen && nativeCopyFrame(handle, bitmap)

    /** Digital zoom for recorded video around ([cx], [cy]) in 0..1 frame coordinates. */
    @Synchronized
    fun setZoom(zoom: Float, cx: Float, cy: Float) {
        if (isOpen) nativeSetZoom(handle, zoom, cx, cy)
    }

    @Synchronized
    fun startRecording(sink: RecordSink, mirrorH: Boolean, mirrorV: Boolean) {
        check(isOpen)
        recordSink = sink
        nativeSetRecording(handle, true, mirrorH, mirrorV)
    }

    /** Blocks until any in-flight frame callback has returned. */
    @Synchronized
    fun stopRecording() {
        if (isOpen) nativeSetRecording(handle, false, false, false)
        recordSink = null
    }

    @Synchronized
    fun close() {
        if (isOpen) {
            nativeClose(handle)
            handle = 0L
        }
        recordSink = null
    }

    // Called from native code.
    @Suppress("unused")
    private fun onRecordFrame(buffer: ByteBuffer, ptsUs: Long) {
        recordSink?.onFrame(buffer, ptsUs)
    }

    private external fun nativeOpen(fd: Int): Long
    private external fun nativeClose(handle: Long)
    private external fun nativeGetModes(handle: Long): IntArray
    private external fun nativeStart(handle: Long, format: Int, width: Int, height: Int, fps: Int)
    private external fun nativeStop(handle: Long)
    private external fun nativeSetSurface(handle: Long, surface: Surface?)
    private external fun nativeCopyFrame(handle: Long, bitmap: Bitmap): Boolean
    private external fun nativeFrameCount(handle: Long): Long
    private external fun nativeSetZoom(handle: Long, zoom: Float, cx: Float, cy: Float)
    private external fun nativeSetRecording(handle: Long, enabled: Boolean, mirrorH: Boolean, mirrorV: Boolean)

    companion object {
        init {
            System.loadLibrary("endoscope")
        }

        /** Opens a UVC camera from a UsbDeviceConnection file descriptor. */
        @Throws(IOException::class)
        fun open(fd: Int): UvcCamera = UvcCamera().apply { handle = nativeOpen(fd) }

        /** Picks a sensible default: MJPEG preferred, largest size up to 1080p, highest fps up to 30. */
        fun defaultMode(modes: List<StreamMode>): StreamMode? {
            val maxArea = 1920 * 1080
            return modes.maxWithOrNull(
                // Smooth (>= 15 fps) beats a bigger slideshow (typical for YUYV at high res).
                compareBy<StreamMode> { it.fps >= 15 }
                    .thenBy { it.width * it.height <= maxArea }
                    .thenBy { it.format == PixelFormat.MJPEG }
                    .thenBy { val a = it.width * it.height; if (a <= maxArea) a else -a }
                    .thenBy { minOf(it.fps, 30) }
            )
        }
    }
}
