package io.github.ruperstilcki.endoscopeviewer.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ruperstilcki.endoscopeviewer.camera.MediaStoreSaver
import io.github.ruperstilcki.endoscopeviewer.camera.PixelFormat
import io.github.ruperstilcki.endoscopeviewer.camera.StreamMode
import io.github.ruperstilcki.endoscopeviewer.camera.UvcCamera
import io.github.ruperstilcki.endoscopeviewer.camera.VideoRecorder
import io.github.ruperstilcki.endoscopeviewer.data.ViewTransform
import io.github.ruperstilcki.endoscopeviewer.data.ViewerSettings
import io.github.ruperstilcki.endoscopeviewer.usb.UsbCameraManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Phase {
    NoDevice,
    NeedsCameraPermission,
    CameraPermissionDenied,
    AwaitingPermission,
    PermissionDenied,
    Connecting,
    Streaming,
    Paused,
    Error,
}

data class UiState(
    val phase: Phase = Phase.NoDevice,
    val deviceName: String? = null,
    val deviceId: String? = null,
    val message: String? = null,
    val modes: List<StreamMode> = emptyList(),
    val mode: StreamMode? = null,
    val transform: ViewTransform = ViewTransform(),
    val fps: Float = 0f,
    val stalled: Boolean = false,
    val recordingSince: Long? = null,
    val lastCapture: Uri? = null,
    val lastCaptureIsVideo: Boolean = false,
    val busy: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = UsbCameraManager(app)
    private val settings = ViewerSettings(app)

    /** All native camera calls run here, one at a time. */
    private val cam = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var device: UsbDevice? = null
    private var connection: UsbDeviceConnection? = null
    private var camera: UvcCamera? = null
    private var recorder: VideoRecorder? = null
    private var videoTarget: MediaStoreSaver.VideoTarget? = null
    private var surface: Surface? = null
    private var foreground = true
    private var fpsJob: Job? = null

    init {
        usb.onPermissionResult = { dev, granted ->
            if (dev.deviceName == device?.deviceName) {
                if (granted) openDevice(dev) else _state.update { it.copy(phase = Phase.PermissionDenied) }
            }
        }
        usb.onDetached = { dev ->
            if (dev.deviceName == device?.deviceName) {
                disconnect(Phase.NoDevice)
                _events.tryEmit("Camera disconnected")
            }
        }
        viewModelScope.launch {
            _state.update { it.copy(transform = settings.loadTransform()) }
            usb.devices.collect { list ->
                val current = device
                if (current != null && list.none { it.deviceName == current.deviceName }) {
                    disconnect(Phase.NoDevice)
                }
                if (device == null) list.firstOrNull()?.let(::connect)
            }
        }
    }

    /** Called when the app is launched by plugging in a camera. */
    fun onDeviceAttached(dev: UsbDevice?) {
        usb.refresh()
        if (dev != null && device == null && UsbCameraManager.isVideoDevice(dev)) connect(dev)
    }

    fun retry() {
        val dev = device ?: usb.devices.value.firstOrNull()
        device = null
        if (dev != null) connect(dev) else usb.refresh()
    }

    private fun connect(dev: UsbDevice) {
        device = dev
        _state.update {
            it.copy(
                deviceName = UsbCameraManager.displayName(dev),
                deviceId = UsbCameraManager.idString(dev),
                message = null,
            )
        }
        if (!hasCameraPermission()) {
            // Android refuses USB access to video-class devices unless the app holds CAMERA.
            _state.update { it.copy(phase = Phase.NeedsCameraPermission) }
        } else if (usb.hasPermission(dev)) {
            openDevice(dev)
        } else {
            _state.update { it.copy(phase = Phase.AwaitingPermission) }
            usb.requestPermission(dev)
        }
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun onCameraPermissionResult(granted: Boolean) {
        val dev = device ?: return
        if (granted) connect(dev) else _state.update { it.copy(phase = Phase.CameraPermissionDenied) }
    }

    private fun openDevice(dev: UsbDevice) {
        _state.update { it.copy(phase = Phase.Connecting) }
        viewModelScope.launch(cam) {
            closeCameraLocked()
            val conn = usb.open(dev)
            if (conn == null) {
                fail("Could not open the USB device. Unplug it and try again.")
                return@launch
            }
            val cam = try {
                UvcCamera.open(conn.fileDescriptor)
            } catch (e: Exception) {
                conn.close()
                fail(e.message ?: "Could not open camera")
                return@launch
            }
            connection = conn
            camera = cam
            cam.setSurface(surface)
            val modes = cam.modes.sortedWith(compareBy({ it.format.id }, { -it.width * it.height }, { -it.fps }))
            if (modes.isEmpty()) {
                fail("This camera doesn't offer any supported video format (MJPEG/YUYV).")
                return@launch
            }
            val deviceId = UsbCameraManager.idString(dev)
            val saved = settings.loadMode(deviceId)?.let(StreamMode::fromKey)?.takeIf { it in modes }
            val mode = saved ?: UvcCamera.defaultMode(modes)!!
            _state.update { it.copy(modes = modes) }
            if (foreground) startStreamLocked(mode, fallback = UvcCamera.defaultMode(modes))
            else _state.update { it.copy(phase = Phase.Paused, mode = mode) }
        }
    }

    /**
     * Starts [mode]; if the phone's USB stack refuses it (usually bandwidth/memory limits), tries
     * [fallback] and then a few lower-bandwidth modes before giving up.
     */
    private suspend fun startStreamLocked(mode: StreamMode, fallback: StreamMode?) {
        val cam = camera ?: return
        val area = { m: StreamMode -> m.width * m.height }
        val candidates = (listOf(mode) + listOfNotNull(fallback) +
            _state.value.modes
                .filter { area(it) < area(mode) || (area(it) == area(mode) && it.fps < mode.fps) }
                .sortedWith(compareByDescending<StreamMode> { it.format == PixelFormat.MJPEG }.thenByDescending(area))
                .distinctBy { it.width to it.height }
                .take(3)).distinct()
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                cam.start(candidate)
                _state.update { it.copy(phase = Phase.Streaming, mode = candidate, message = null, stalled = false) }
                if (candidate != mode) _events.tryEmit("Switched to ${candidate.width}×${candidate.height} — the camera couldn't start at the higher setting")
                startFpsMonitor()
                return
            } catch (e: Exception) {
                Log.w(TAG, "start $candidate failed", e)
                lastError = e
            }
        }
        fail(lastError?.message ?: "Could not start video stream")
    }

    fun selectMode(mode: StreamMode) {
        val id = _state.value.deviceId ?: return
        viewModelScope.launch(cam) {
            stopRecordingLocked()
            camera?.stop()
            settings.saveMode(id, mode.key)
            startStreamLocked(mode, fallback = _state.value.mode)
        }
    }

    fun onSurfaceAvailable(s: Surface) {
        surface = s
        camera?.setSurface(s)
    }

    /** Must return only after native code stopped drawing into the surface. */
    fun onSurfaceDestroyed() {
        surface = null
        camera?.setSurface(null)
    }

    fun onForeground(isForeground: Boolean) {
        foreground = isForeground
        // User may have granted Camera in system settings while we were in the background.
        if (isForeground && _state.value.phase == Phase.CameraPermissionDenied && hasCameraPermission()) {
            device?.let(::connect)
            return
        }
        viewModelScope.launch(cam) {
            val cam = camera ?: return@launch
            val s = _state.value
            if (!isForeground && s.phase == Phase.Streaming) {
                stopRecordingLocked()
                cam.stop()
                fpsJob?.cancel()
                _state.update { it.copy(phase = Phase.Paused) }
            } else if (isForeground && s.phase == Phase.Paused) {
                s.mode?.let { startStreamLocked(it, UvcCamera.defaultMode(s.modes)) }
            }
        }
    }

    // ---- View transform -------------------------------------------------------------------

    fun rotate() = updateTransform { it.copy(rotation = (it.rotation + 90) % 360) }
    fun toggleMirrorH() = updateTransform { it.copy(mirrorH = !it.mirrorH) }
    fun toggleMirrorV() = updateTransform { it.copy(mirrorV = !it.mirrorV) }

    private fun updateTransform(f: (ViewTransform) -> ViewTransform) {
        val t = f(_state.value.transform)
        _state.update { it.copy(transform = t) }
        viewModelScope.launch { settings.saveTransform(t) }
    }

    // ---- Capture --------------------------------------------------------------------------

    fun capturePhoto() {
        val mode = _state.value.mode ?: return
        val t = _state.value.transform
        viewModelScope.launch(cam) {
            val cam = camera ?: return@launch
            val raw = Bitmap.createBitmap(mode.width, mode.height, Bitmap.Config.ARGB_8888)
            if (!cam.copyFrame(raw)) {
                _events.tryEmit("No image yet")
                return@launch
            }
            val bitmap = applyTransform(raw, t)
            try {
                val uri = MediaStoreSaver.savePhoto(getApplication(), bitmap)
                _state.update { it.copy(lastCapture = uri, lastCaptureIsVideo = false) }
                _events.tryEmit("Photo saved to Pictures/Endoscope")
            } catch (e: Exception) {
                Log.e(TAG, "save photo", e)
                _events.tryEmit("Could not save photo")
            }
        }
    }

    fun toggleRecording() {
        viewModelScope.launch(cam) {
            if (recorder != null) {
                stopRecordingLocked()
            } else {
                startRecordingLocked()
            }
        }
    }

    private fun startRecordingLocked() {
        val cam = camera ?: return
        val s = _state.value
        val mode = s.mode ?: return
        if (s.phase != Phase.Streaming) return
        val target = try {
            MediaStoreSaver.createVideo(getApplication())
        } catch (e: Exception) {
            _events.tryEmit("Could not create video file")
            return
        }
        val rec = try {
            VideoRecorder(mode.width, mode.height, mode.fps, s.transform.rotation, target.fd.fileDescriptor)
        } catch (e: Exception) {
            target.abort(getApplication())
            _events.tryEmit(e.message ?: "Could not start recording")
            return
        }
        recorder = rec
        videoTarget = target
        cam.startRecording(rec, s.transform.mirrorH, s.transform.mirrorV)
        _state.update { it.copy(recordingSince = SystemClock.elapsedRealtime()) }
    }

    private fun stopRecordingLocked() {
        val rec = recorder ?: return
        val target = videoTarget
        camera?.stopRecording()
        recorder = null
        videoTarget = null
        val ok = rec.finish()
        _state.update { it.copy(recordingSince = null) }
        if (target != null) {
            if (ok) {
                target.finish(getApplication())
                _state.update { it.copy(lastCapture = target.uri, lastCaptureIsVideo = true) }
                _events.tryEmit("Video saved to Movies/Endoscope")
            } else {
                target.abort(getApplication())
                _events.tryEmit("Recording failed")
            }
        }
    }

    // ---- Internals ------------------------------------------------------------------------

    private fun startFpsMonitor() {
        fpsJob?.cancel()
        fpsJob = viewModelScope.launch {
            var last = withContext(cam) { camera?.frameCount ?: 0 }
            var lastTime = SystemClock.elapsedRealtime()
            var zeroSeconds = 0
            while (isActive) {
                delay(1000)
                val count = withContext(cam) { camera?.frameCount ?: 0 }
                val now = SystemClock.elapsedRealtime()
                val fps = (count - last) * 1000f / (now - lastTime).coerceAtLeast(1)
                zeroSeconds = if (count == last) zeroSeconds + 1 else 0
                last = count
                lastTime = now
                _state.update { it.copy(fps = fps, stalled = zeroSeconds >= 4) }
            }
        }
    }

    private fun fail(msg: String) {
        closeCameraLocked()
        _state.update { it.copy(phase = Phase.Error, message = msg) }
    }

    private fun disconnect(phase: Phase) {
        device = null
        fpsJob?.cancel()
        viewModelScope.launch(cam) {
            closeCameraLocked()
            _state.update { UiState(phase = phase, transform = it.transform, lastCapture = it.lastCapture, lastCaptureIsVideo = it.lastCaptureIsVideo) }
        }
    }

    private fun closeCameraLocked() {
        stopRecordingLocked()
        camera?.close()
        camera = null
        connection?.close()
        connection = null
    }

    override fun onCleared() {
        usb.release()
        fpsJob?.cancel()
        // viewModelScope is already cancelled; close synchronously.
        stopRecordingLocked()
        camera?.close()
        connection?.close()
    }

    companion object {
        private const val TAG = "ViewerViewModel"

        fun applyTransform(src: Bitmap, t: ViewTransform): Bitmap {
            if (t.rotation == 0 && !t.mirrorH && !t.mirrorV) return src
            val m = Matrix().apply {
                postScale(if (t.mirrorH) -1f else 1f, if (t.mirrorV) -1f else 1f)
                postRotate(t.rotation.toFloat())
            }
            return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        }
    }
}
