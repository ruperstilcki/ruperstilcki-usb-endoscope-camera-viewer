package io.github.ruperstilcki.endoscopeviewer.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer

/**
 * H.264/MP4 recorder fed with I420 frames from the native camera thread.
 * [onFrame] and [finish] are synchronised, so frames never race with shutdown.
 */
class VideoRecorder(
    private val width: Int,
    private val height: Int,
    fps: Int,
    rotationDegrees: Int,
    output: FileDescriptor,
) : RecordSink {

    private val codec: MediaCodec
    private val muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxerStarted = false
    private var lastPtsUs = -1L
    private var finished = false
    private val frameRate = fps.coerceIn(1, 60)

    init {
        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(width, height, frameRate))
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
            ?: throw IOException("This phone can't encode ${width}×$height H.264 video")
        codec = MediaCodec.createByCodecName(name)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            muxer.release()
            throw IOException("Could not start video encoder", e)
        }
        muxer.setOrientationHint(((rotationDegrees % 360) + 360) % 360)
    }

    @Synchronized
    override fun onFrame(i420: ByteBuffer, ptsUs: Long) {
        if (finished) return
        try {
            // Encoder must see strictly increasing timestamps.
            val pts = if (ptsUs <= lastPtsUs) lastPtsUs + 1 else ptsUs
            val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) {
                val image = codec.getInputImage(index)
                if (image != null) {
                    copyI420(i420, image)
                    codec.queueInputBuffer(index, 0, width * height * 3 / 2, pts, 0)
                } else {
                    val buf = codec.getInputBuffer(index)!!
                    buf.clear()
                    i420.rewind()
                    buf.put(i420)
                    codec.queueInputBuffer(index, 0, width * height * 3 / 2, pts, 0)
                }
                lastPtsUs = pts
            }
            drain(false)
        } catch (e: Exception) {
            Log.e(TAG, "encode failed", e)
        }
    }

    /** Flushes the encoder and finalises the MP4. Returns true if a playable file was written. */
    @Synchronized
    fun finish(): Boolean {
        if (finished) return muxerStarted
        finished = true
        var ok = false
        try {
            val index = codec.dequeueInputBuffer(EOS_TIMEOUT_US)
            if (index >= 0) {
                codec.queueInputBuffer(index, 0, 0, lastPtsUs + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(true)
            }
            ok = muxerStarted
        } catch (e: Exception) {
            Log.e(TAG, "finish failed", e)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) {
                ok = runCatching { muxer.stop() }.isSuccess && ok
            }
            runCatching { muxer.release() }
        }
        return ok
    }

    private fun drain(endOfStream: Boolean) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || System.nanoTime() > deadline) return
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                index >= 0 -> {
                    val data = codec.getOutputBuffer(index)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (data != null && info.size > 0 && muxerStarted && !isConfig) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        muxer.writeSampleData(track, data, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private var rowBuf = ByteArray(0)

    /** Copies planar I420 into the encoder's Image, whatever plane layout it uses (I420, NV12, NV21…). */
    private fun copyI420(src: ByteBuffer, image: android.media.Image) {
        val planes = image.planes
        val dims = arrayOf(width to height, width / 2 to height / 2, width / 2 to height / 2)
        var offset = 0
        for (p in 0 until 3) {
            val (w, h) = dims[p]
            val plane = planes[p]
            val dst = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            src.clear()
            if (pixelStride == 1 && rowStride == w) {
                src.position(offset).limit(offset + w * h)
                dst.position(0)
                dst.put(src)
            } else {
                if (rowBuf.size < w) rowBuf = ByteArray(w)
                for (row in 0 until h) {
                    src.position(offset + row * w)
                    src.get(rowBuf, 0, w)
                    val rowStart = row * rowStride
                    if (pixelStride == 1) {
                        dst.position(rowStart)
                        dst.put(rowBuf, 0, w)
                    } else {
                        // Interleaved chroma: the last pixel of a plane may end before the buffer's limit.
                        for (col in 0 until w) dst.put(rowStart + col * pixelStride, rowBuf[col])
                    }
                }
            }
            offset += w * h
        }
        src.clear()
    }

    companion object {
        private const val TAG = "VideoRecorder"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val INPUT_TIMEOUT_US = 20_000L
        private const val EOS_TIMEOUT_US = 500_000L

        private fun bitrateFor(w: Int, h: Int, fps: Int): Int =
            (w.toLong() * h * fps / 8).coerceIn(1_000_000, 20_000_000).toInt()
    }
}
