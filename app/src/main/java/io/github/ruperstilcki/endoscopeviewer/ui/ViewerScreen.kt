package io.github.ruperstilcki.endoscopeviewer.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ruperstilcki.endoscopeviewer.camera.MediaStoreSaver
import kotlinx.coroutines.delay

private val Scrim = Color(0x99000000)
private val RecordRed = Color(0xFFE53935)

@Composable
fun ViewerScreen(vm: ViewerViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var showAbout by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.events.collect { snackbar.showSnackbar(it) }
    }

    // Keep the screen on while the camera is live.
    val view = LocalView.current
    val live = state.phase == Phase.Streaming
    LaunchedEffect(live) { view.keepScreenOn = live }

    // Required by Android before it will grant USB access to a video-class device.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.onCameraPermissionResult(ok)
    }
    LaunchedEffect(state.phase) {
        if (state.phase == Phase.NeedsCameraPermission) cameraPermission.launch(Manifest.permission.CAMERA)
    }
    val openAppSettings = {
        context.startActivity(
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData("package:${context.packageName}".toUri()),
        )
    }

    // Android 8/9 only: storage permission for saving to the gallery.
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pendingAction?.invoke()
        pendingAction = null
    }
    fun withStorage(action: () -> Unit) {
        if (!MediaStoreSaver.needsLegacyPermission ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingAction = action
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val mode = state.mode
        if (mode != null && (state.phase == Phase.Streaming || state.phase == Phase.Paused)) {
            CameraPreview(
                frameWidth = mode.width,
                frameHeight = mode.height,
                transform = state.transform,
                onSurfaceAvailable = vm::onSurfaceAvailable,
                onSurfaceDestroyed = vm::onSurfaceDestroyed,
            )
        }

        when (state.phase) {
            Phase.Streaming, Phase.Paused -> Unit
            else -> StatusPanel(
                state,
                onRetry = vm::retry,
                onRequestCamera = { cameraPermission.launch(Manifest.permission.CAMERA) },
                onOpenSettings = openAppSettings,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight

            // In landscape the control column owns the right edge, so About moves into it.
            val aboutInColumn = landscape && state.phase == Phase.Streaming
            TopBar(
                state = state,
                onSelectMode = vm::selectMode,
                onAbout = if (aboutInColumn) null else ({ showAbout = true }),
                modifier = Modifier.align(Alignment.TopCenter),
            )

            if (state.phase == Phase.Streaming) {
                val controls = @Composable {
                    if (aboutInColumn) {
                        ControlButton(Icons.AutoMirrored.Filled.HelpOutline, "About") { showAbout = true }
                    }
                    ControlButton(Icons.AutoMirrored.Filled.RotateRight, "Rotate", onClick = vm::rotate)
                    ControlButton(
                        Icons.Filled.Flip, "Mirror horizontally",
                        active = state.transform.mirrorH, onClick = vm::toggleMirrorH,
                    )
                    ControlButton(
                        Icons.Filled.Flip, "Mirror vertically",
                        active = state.transform.mirrorV, onClick = vm::toggleMirrorV,
                        iconModifier = Modifier.rotate(90f),
                    )
                    ShutterButton(onClick = { withStorage(vm::capturePhoto) })
                    RecordButton(
                        recording = state.recordingSince != null,
                        onClick = { withStorage(vm::toggleRecording) },
                    )
                    ControlButton(Icons.Filled.PhotoLibrary, "Open last capture", enabled = state.lastCapture != null) {
                        state.lastCapture?.let { uri ->
                            val intent = Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, if (state.lastCaptureIsVideo) "video/*" else "image/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            try {
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                            }
                        }
                    }
                }
                if (landscape) {
                    Column(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .fillMaxHeight()
                            .padding(8.dp)
                            .clip(RoundedCornerShape(32.dp))
                            .background(Scrim)
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) { controls() }
                } else {
                    Row(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(8.dp)
                            .clip(RoundedCornerShape(32.dp))
                            .background(Scrim)
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) { controls() }
                }

                state.recordingSince?.let { since ->
                    RecordingTimer(since, Modifier.align(Alignment.TopCenter).padding(top = 64.dp))
                }
                if (state.stalled) {
                    Text(
                        "No frames from the camera. Try a lower resolution or another OTG adapter.",
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(32.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Scrim)
                            .padding(16.dp),
                    )
                }
            }

            SnackbarHost(
                snackbar,
                Modifier
                    .align(if (landscape) Alignment.BottomStart else Alignment.BottomCenter)
                    .padding(bottom = if (landscape) 8.dp else 96.dp),
            )
        }
    }

    if (showAbout) AboutDialog(onDismiss = { showAbout = false })
}

@Composable
private fun TopBar(
    state: UiState,
    onSelectMode: (io.github.ruperstilcki.endoscopeviewer.camera.StreamMode) -> Unit,
    onAbout: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.phase == Phase.Streaming || state.phase == Phase.Paused) {
            Box {
                Surface(
                    onClick = { menuOpen = true },
                    shape = RoundedCornerShape(20.dp),
                    color = Scrim,
                    contentColor = Color.White,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Text(state.deviceName ?: "USB camera", fontSize = 13.sp, maxLines = 1)
                        val m = state.mode
                        Text(
                            if (m != null) "${m.width}×${m.height} · ${"%.0f".format(state.fps)} fps · ${m.format.label} ▾" else "",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                    }
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    state.modes.forEach { m ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    m.label,
                                    color = if (m == state.mode) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                )
                            },
                            onClick = {
                                menuOpen = false
                                if (m != state.mode) onSelectMode(m)
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if (onAbout != null) {
            IconButton(onClick = onAbout) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "About", tint = Color.White)
            }
        }
    }
}

@Composable
private fun StatusPanel(
    state: UiState,
    onRetry: () -> Unit,
    onRequestCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .padding(32.dp)
            .width(360.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (state.phase) {
            Phase.Connecting -> {
                CircularProgressIndicator(color = Color.White)
                Text("Connecting to ${state.deviceName ?: "camera"}…", color = Color.White)
            }
            Phase.AwaitingPermission -> {
                CircularProgressIndicator(color = Color.White)
                Text("Allow access to the camera in the dialog", color = Color.White, textAlign = TextAlign.Center)
            }
            Phase.NeedsCameraPermission, Phase.CameraPermissionDenied -> {
                Icon(Icons.Filled.Videocam, null, tint = Color.White, modifier = Modifier.size(56.dp))
                Text("Camera permission needed", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Android only lets apps open USB cameras if they have the Camera permission. " +
                        "The phone's own cameras are never used.",
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onRequestCamera) { Text("Allow") }
                if (state.phase == Phase.CameraPermissionDenied) {
                    TextButton(onClick = onOpenSettings) { Text("Open app settings") }
                }
            }
            Phase.PermissionDenied -> {
                Icon(Icons.Filled.Usb, null, tint = Color.White, modifier = Modifier.size(56.dp))
                Text("USB access was denied.", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Button(onClick = onRetry) { Text("Ask again") }
            }
            Phase.Error -> {
                Icon(Icons.Filled.Usb, null, tint = RecordRed, modifier = Modifier.size(56.dp))
                Text(
                    state.message ?: "Something went wrong",
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                state.deviceId?.let {
                    Text("Device $it", color = Color.Gray, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                Button(onClick = onRetry) { Text("Try again") }
            }
            else -> {
                Icon(Icons.Filled.Usb, null, tint = Color.White, modifier = Modifier.size(72.dp))
                Text("Connect your USB endoscope", color = Color.White, style = MaterialTheme.typography.titleLarge)
                Text(
                    "Plug the camera into the phone's USB-C port (use an OTG adapter if needed). " +
                        "If nothing happens, enable OTG in your phone's settings.",
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    description: String,
    active: Boolean = false,
    enabled: Boolean = true,
    iconModifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = description,
            tint = when {
                !enabled -> Color.White.copy(alpha = 0.3f)
                active -> MaterialTheme.colorScheme.primary
                else -> Color.White
            },
            modifier = iconModifier,
        )
    }
}

@Composable
private fun ShutterButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.White,
        modifier = Modifier
            .size(60.dp)
            .border(3.dp, Color.White.copy(alpha = 0.5f), CircleShape)
            .padding(5.dp),
    ) {}
}

@Composable
private fun RecordButton(recording: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (recording) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(RecordRed),
            )
        } else {
            Icon(Icons.Filled.Videocam, contentDescription = "Record video", tint = RecordRed)
        }
    }
}

@Composable
private fun RecordingTimer(since: Long, modifier: Modifier = Modifier) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(250)
        }
    }
    val s = ((now - since) / 1000).coerceAtLeast(0)
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Scrim)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(RecordRed))
        Spacer(Modifier.width(8.dp))
        Text("%02d:%02d".format(s / 60, s % 60), color = Color.White, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("USB Endoscope Camera Viewer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Version $version")
                Text("Free and open source. No ads, no tracking, no internet access.")
                Text(
                    "Tips: pinch to zoom, double-tap to reset. Photos go to Pictures/Endoscope, " +
                        "videos to Movies/Endoscope.",
                )
                Spacer(Modifier.height(4.dp))
                Text("Open-source components", style = MaterialTheme.typography.titleSmall)
                Text(
                    "libusb — LGPL-2.1\nlibuvc — BSD-3-Clause\nlibjpeg-turbo — IJG / BSD-3-Clause / zlib",
                    fontSize = 13.sp,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            TextButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, REPO_URL.toUri()))
                }
            }) { Text("Source code") }
        },
    )
}

const val REPO_URL = "https://github.com/ruperstilcki/ruperstilcki-usb-endoscope-camera-viewer"
