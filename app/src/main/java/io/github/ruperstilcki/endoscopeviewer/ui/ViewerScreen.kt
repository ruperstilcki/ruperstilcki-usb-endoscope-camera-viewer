package io.github.ruperstilcki.endoscopeviewer.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ruperstilcki.endoscopeviewer.camera.MediaStoreSaver
import io.github.ruperstilcki.endoscopeviewer.camera.StreamMode
import kotlinx.coroutines.delay

private val Scrim = Color(0x99000000)
private val RecordRed = Color(0xFFE53935)
private val Accent = Color(0xFFFFD54F)
private val ControlColumnWidth = 112.dp
private val ZoomPresets = listOf(1f, 2f, 4f)

@Composable
fun ViewerScreen(vm: ViewerViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val snackbar = remember { SnackbarHostState() }
    var showAbout by remember { mutableStateOf(false) }
    var flashKey by remember { mutableIntStateOf(0) }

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

    val onShutter = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        if (state.captureMode == CaptureMode.Photo) flashKey++
        withStorage(vm::shutter)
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
                zoom = state.zoom,
                zoomX = state.zoomX,
                zoomY = state.zoomY,
                onZoomChange = { z, x, y -> vm.setZoom(z, x, y) },
                onSurfaceAvailable = vm::onSurfaceAvailable,
                onSurfaceDestroyed = vm::onSurfaceDestroyed,
            )
        }
        ShutterFlash(flashKey)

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
            val streaming = state.phase == Phase.Streaming
            // In landscape the capture controls own the right edge; keep everything else clear of it.
            val endInset = if (landscape && streaming) ControlColumnWidth else 0.dp

            TopBar(
                state = state,
                onSelectMode = vm::selectMode,
                onRotate = vm::rotate,
                onMirrorH = vm::toggleMirrorH,
                onMirrorV = vm::toggleMirrorV,
                onAbout = { showAbout = true },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(end = endInset),
            )

            if (streaming) {
                val recording = state.recordingSince != null
                val photoButton = @Composable {
                    GalleryButton(
                        media = state.lastPhoto,
                        isVideo = false,
                        onClick = { state.lastPhoto?.let { openMedia(context, it.uri, video = false) } },
                        onLongClick = { state.lastPhoto?.let { openMedia(context, it.uri, video = false, choose = true) } },
                    )
                }
                val videoButton = @Composable {
                    GalleryButton(
                        media = state.lastVideo,
                        isVideo = true,
                        onClick = { state.lastVideo?.let { openMedia(context, it.uri, video = true) } },
                        onLongClick = { state.lastVideo?.let { openMedia(context, it.uri, video = true, choose = true) } },
                    )
                }
                val shutter = @Composable {
                    ShutterButton(mode = state.captureMode, recording = recording, onClick = onShutter)
                }

                if (landscape) {
                    Column(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .width(ControlColumnWidth)
                            .fillMaxHeight()
                            .background(Scrim)
                            .padding(vertical = 16.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Symmetric column: photo thumb, PHOTO, shutter, VIDEO, video thumb — so the
                        // shutter sits exactly in the middle. Labels keep their space while recording
                        // so the shutter never moves under the finger.
                        photoButton()
                        ModeLabel(CaptureMode.Photo, state.captureMode, hidden = recording, onSelect = vm::setCaptureMode)
                        shutter()
                        ModeLabel(CaptureMode.Video, state.captureMode, hidden = recording, onSelect = vm::setCaptureMode)
                        videoButton()
                    }
                    ZoomControl(
                        zoom = state.zoom,
                        onZoom = { vm.setZoom(it) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(end = endInset, bottom = 16.dp),
                    )
                } else {
                    Column(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ZoomControl(state.zoom, { vm.setZoom(it) }, Modifier.padding(bottom = 12.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Scrim)
                                .padding(top = 10.dp, bottom = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(
                                Modifier.height(32.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CaptureMode.entries.forEach {
                                    ModeLabel(it, state.captureMode, hidden = recording, onSelect = vm::setCaptureMode)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                photoButton()
                                shutter()
                                videoButton()
                            }
                        }
                    }
                }

                state.recordingSince?.let { since ->
                    RecordingTimer(
                        since,
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 72.dp, end = endInset),
                    )
                }
                if (state.stalled) {
                    Text(
                        "No frames from the camera. Try a lower resolution or another OTG adapter.",
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(end = endInset)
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
                    .align(Alignment.BottomCenter)
                    .padding(end = endInset, bottom = if (landscape) 72.dp else 220.dp),
            )
        }
    }

    if (showAbout) AboutDialog(onDismiss = { showAbout = false })
}

/**
 * Opens a saved photo/video in the user's viewer. The exact MIME type (not image/\*) is used so
 * Android can remember an "Always" choice. [choose] forces the app picker for this one time.
 */
private fun openMedia(context: Context, uri: Uri, video: Boolean, choose: Boolean = false) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, if (video) "video/mp4" else "image/jpeg")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(if (choose) Intent.createChooser(intent, "Open with") else intent)
    } catch (_: ActivityNotFoundException) {
    }
}

@Composable
private fun TopBar(
    state: UiState,
    onSelectMode: (StreamMode) -> Unit,
    onRotate: () -> Unit,
    onMirrorH: () -> Unit,
    onMirrorV: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDefaults by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    var viewMenu by remember { mutableStateOf(false) }
    val active = state.phase == Phase.Streaming || state.phase == Phase.Paused
    Row(
        modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) {
            // Takes all the room left of the buttons; the chip itself only wraps its text.
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Surface(
                    onClick = { modeMenu = true },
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
                            maxLines = 1,
                        )
                    }
                }
                DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                    state.modes.forEach { m ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    m.label,
                                    color = if (m == state.mode) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                )
                            },
                            onClick = {
                                modeMenu = false
                                if (m != state.mode) onSelectMode(m)
                            },
                        )
                    }
                }
            }
        }
        if (!active) Spacer(Modifier.weight(1f))
        if (active) {
            Spacer(Modifier.width(8.dp))
            Box {
                RoundIconButton(Icons.Filled.Tune, "View options") { viewMenu = true }
                DropdownMenu(expanded = viewMenu, onDismissRequest = { viewMenu = false }) {
                    val t = state.transform
                    // Items keep the menu open so they can be tapped repeatedly.
                    DropdownMenuItem(
                        text = { Text("Rotate 90°") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.RotateRight, null) },
                        trailingIcon = { Text("${t.rotation}°", color = Color.Gray) },
                        onClick = onRotate,
                    )
                    DropdownMenuItem(
                        text = { Text("Mirror horizontally") },
                        leadingIcon = { Icon(Icons.Filled.Flip, null) },
                        trailingIcon = { if (t.mirrorH) Icon(Icons.Filled.Check, null) },
                        onClick = onMirrorH,
                    )
                    DropdownMenuItem(
                        text = { Text("Mirror vertically") },
                        leadingIcon = { Icon(Icons.Filled.Flip, null, Modifier.rotate(90f)) },
                        trailingIcon = { if (t.mirrorV) Icon(Icons.Filled.Check, null) },
                        onClick = onMirrorV,
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Default viewer apps") },
                        leadingIcon = { Icon(Icons.Filled.Apps, null) },
                        onClick = {
                            viewMenu = false
                            showDefaults = true
                        },
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        RoundIconButton(Icons.AutoMirrored.Filled.HelpOutline, "About", onClick = onAbout)
    }
    if (showDefaults) {
        DefaultViewersDialog(state.lastPhoto?.uri, state.lastVideo?.uri, onDismiss = { showDefaults = false })
    }
}

/** The app Android opens [mimeType] with without asking, or null if the user is asked each time. */
private fun defaultViewer(context: Context, uri: Uri, mimeType: String): Pair<String, String>? {
    val pm = context.packageManager
    // Resolve exactly what tapping a thumbnail sends, so the answer matches what the user sees.
    val probe = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType)
    val info = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return null
    // With no default set, Android resolves to its own chooser ("android" / intent resolver).
    val pkg = info.packageName
    if (pkg == "android" || pkg.contains("intentresolver") || pkg.contains("resolver")) return null
    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    return pkg to label
}

/** Opens the system settings page of [pkg], where "Open by default" → "Clear defaults" lives. */
private fun openAppDetails(context: Context, pkg: String) {
    runCatching {
        context.startActivity(
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData("package:$pkg".toUri()),
        )
    }
}

/**
 * Apps can't clear another app's "Always" choice, so this shows which app is the default for
 * photos and videos and takes the user straight to that app's settings to clear it.
 */
@Composable
private fun DefaultViewersDialog(photoUri: Uri?, videoUri: Uri?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Re-read on every open/resume so the dialog reflects a default that was just cleared.
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val photo = remember(refresh, photoUri) {
        defaultViewer(context, photoUri ?: "content://media/external/images/media/1".toUri(), "image/jpeg")
    }
    val video = remember(refresh, videoUri) {
        defaultViewer(context, videoUri ?: "content://media/external/video/media/1".toUri(), "video/mp4")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Default viewer apps") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "When you pick \"Always\", Android remembers that app. Only Android can forget it: " +
                        "tap Change, then \"Open by default\" → \"Clear defaults\".",
                    fontSize = 14.sp,
                )
                DefaultViewerRow("Photos", photo, onChange = { photo?.let { openAppDetails(context, it.first) } })
                DefaultViewerRow("Videos", video, onChange = { video?.let { openAppDetails(context, it.first) } })
                Text(
                    "Tip: long-press a gallery thumbnail to open it with another app just once.",
                    fontSize = 13.sp,
                    color = Color.Gray,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun DefaultViewerRow(title: String, app: Pair<String, String>?, onChange: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                app?.second ?: "Not set — you'll be asked each time",
                fontSize = 13.sp,
                color = Color.Gray,
            )
        }
        if (app != null) TextButton(onClick = onChange) { Text("Change") }
    }
}

@Composable
private fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .clip(CircleShape)
            .background(Scrim),
    ) {
        Icon(icon, contentDescription = description, tint = Color.White)
    }
}

@Composable
private fun ModeLabel(mode: CaptureMode, current: CaptureMode, hidden: Boolean, onSelect: (CaptureMode) -> Unit) {
    val selected = mode == current
    Text(
        if (mode == CaptureMode.Photo) "PHOTO" else "VIDEO",
        color = if (selected) Accent else Color.White.copy(alpha = 0.8f),
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        fontSize = 13.sp,
        letterSpacing = 1.sp,
        modifier = Modifier
            .alpha(if (hidden) 0f else 1f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !hidden) { onSelect(mode) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Camera-app style main button: white for photo, red dot for video, red square while recording. */
@Composable
private fun ShutterButton(mode: CaptureMode, recording: Boolean, onClick: () -> Unit) {
    val video = mode == CaptureMode.Video
    val innerSize by animateDpAsState(if (recording) 28.dp else if (video) 54.dp else 60.dp, label = "inner")
    val corner by animateDpAsState(if (recording) 6.dp else 30.dp, label = "corner")
    Box(
        Modifier
            .size(76.dp)
            .border(4.dp, Color.White, CircleShape)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(corner))
                .background(if (video) RecordRed else Color.White),
        )
    }
}

@Composable
private fun GalleryButton(media: SavedMedia?, isVideo: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .size(52.dp)
            .clip(shape)
            .border(2.dp, Color.White.copy(alpha = if (media != null) 0.9f else 0.3f), shape)
            .background(Color(0x33FFFFFF))
            .combinedClickable(enabled = media != null, onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        val thumb = media?.thumbnail
        if (thumb != null) {
            Image(
                thumb.asImageBitmap(),
                contentDescription = if (isVideo) "Open last video" else "Open last photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (isVideo) {
                Icon(
                    Icons.Filled.PlayArrow, null, tint = Color.White,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Scrim),
                )
            }
        } else {
            Icon(
                if (isVideo) Icons.Filled.VideoLibrary else Icons.Filled.Image,
                contentDescription = if (isVideo) "No videos yet" else "No photos yet",
                tint = Color.White.copy(alpha = if (media != null) 1f else 0.35f),
            )
        }
    }
}

/** Preset zoom chips like a phone camera; the active chip shows the exact current zoom. */
@Composable
private fun ZoomControl(zoom: Float, onZoom: (Float) -> Unit, modifier: Modifier = Modifier) {
    val active = ZoomPresets.last { zoom >= it - 0.05f }
    Row(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Scrim)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ZoomPresets.forEach { preset ->
            val selected = preset == active
            val label = if (selected && kotlin.math.abs(zoom - preset) > 0.05f) {
                "%.1f×".format(zoom)
            } else {
                "${preset.toInt()}×"
            }
            Box(
                Modifier
                    .size(if (selected) 44.dp else 36.dp)
                    .clip(CircleShape)
                    .background(if (selected) Color(0x55FFFFFF) else Color.Transparent)
                    .clickable { onZoom(preset) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (selected) Accent else Color.White,
                    fontSize = if (selected) 13.sp else 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

/** Brief dark flash over the preview when a photo is taken. */
@Composable
private fun ShutterFlash(key: Int) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(key) {
        if (key > 0) {
            visible = true
            delay(90)
            visible = false
        }
    }
    val alpha by animateFloatAsState(if (visible) 0.7f else 0f, tween(if (visible) 40 else 200), label = "flash")
    if (alpha > 0f) Box(Modifier.fillMaxSize().alpha(alpha).background(Color.Black))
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
            .background(RecordRed)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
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
            // Scrollable so everything is reachable in landscape, where the dialog is short.
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Version $version")
                Text("Free and open source. No ads, no tracking, no internet access.")
                Text(
                    "Tips: pinch or tap 1× / 2× / 4× to zoom, drag to move around, double-tap a spot " +
                        "to zoom in on it. Rotate and mirror are in the options menu (top right). " +
                        "Photos go to Pictures/Endoscope, videos to Movies/Endoscope.",
                )
                Text(
                    "Long-press a gallery thumbnail to open it with a different app. To change the " +
                        "app that opens them by default, use \"Default viewer apps\" in the " +
                        "options menu.",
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
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, REPO_URL.toUri())) }
            }) { Text("Source code") }
        },
    )
}

const val REPO_URL = "https://github.com/ruperstilcki/ruperstilcki-usb-endoscope-camera-viewer"
