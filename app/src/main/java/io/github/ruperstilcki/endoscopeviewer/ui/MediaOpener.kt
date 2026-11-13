package io.github.ruperstilcki.endoscopeviewer.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import io.github.ruperstilcki.endoscopeviewer.data.ViewerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One app (activity) that can show a photo or video. */
data class ViewerApp(val component: ComponentName, val label: String, val detail: String?, val icon: ImageBitmap?)

/**
 * A pending "which app?" question. [uri] is null when the user is only choosing a default from
 * the settings dialog; [remember] is the initial state of the "Always use this app" box.
 */
data class PickRequest(val uri: Uri?, val video: Boolean, val remember: Boolean)

private fun mimeType(video: Boolean) = if (video) "video/mp4" else "image/jpeg"

private fun probeUri(video: Boolean) =
    (if (video) "content://media/external/video/media/1" else "content://media/external/images/media/1").toUri()

private fun viewIntent(uri: Uri, video: Boolean) = Intent(Intent.ACTION_VIEW)
    .setDataAndType(uri, mimeType(video))
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/**
 * Opens saved photos/videos in the user's viewer app.
 *
 * The app remembers the chosen viewer itself instead of relying on Android's "Always" button:
 * on some phones (seen on Xiaomi HyperOS) the system chooser hides an app it still counts, so
 * Android sees a "changed" app list on the next open and drops the saved choice every time.
 */
@Stable
class MediaOpener(
    private val context: Context,
    private val settings: ViewerSettings,
    private val scope: CoroutineScope,
) {
    private val pm: PackageManager = context.packageManager

    var photoViewer by mutableStateOf<ComponentName?>(null)
        private set
    var videoViewer by mutableStateOf<ComponentName?>(null)
        private set
    var request by mutableStateOf<PickRequest?>(null)
        private set

    suspend fun load() {
        photoViewer = settings.loadViewer(false)?.let(ComponentName::unflattenFromString)
        videoViewer = settings.loadViewer(true)?.let(ComponentName::unflattenFromString)
    }

    fun saved(video: Boolean): ComponentName? = if (video) videoViewer else photoViewer

    /** Tap on a thumbnail: chosen app → Android's own default → ask with our picker. */
    fun open(uri: Uri, video: Boolean) {
        val intent = viewIntent(uri, video)
        val saved = saved(video)
        if (saved != null && handlers(intent).any { it.activityInfo.componentName() == saved }) {
            if (launch(Intent(intent).setComponent(saved))) return
        }
        if (systemDefault(video, uri) != null && launch(intent)) return
        request = PickRequest(uri, video, remember = true)
    }

    /** Long-press on a thumbnail: pick an app for this one time (the box can still be ticked). */
    fun openWith(uri: Uri, video: Boolean) {
        request = PickRequest(uri, video, remember = false)
    }

    /** "Change" in the settings dialog. */
    fun chooseDefault(video: Boolean) {
        request = PickRequest(null, video, remember = true)
    }

    fun dismiss() {
        request = null
    }

    fun onPicked(app: ViewerApp, remember: Boolean) {
        val r = request ?: return
        request = null
        if (remember || r.uri == null) save(r.video, app.component)
        r.uri?.let { launch(viewIntent(it, r.video).setComponent(app.component)) }
    }

    fun reset(video: Boolean) = save(video, null)

    /** Apps that can open this kind of file, our own app excluded, sorted by name. */
    fun apps(video: Boolean, uri: Uri?): List<ViewerApp> {
        val infos = handlers(viewIntent(uri ?: probeUri(video), video))
        val perPackage = infos.groupingBy { it.activityInfo.packageName }.eachCount()
        val iconPx = (40 * context.resources.displayMetrics.density).toInt()
        return infos.map { ri ->
            val ai = ri.activityInfo
            val appLabel = appLabel(ai.packageName)
            val activityLabel = ri.loadLabel(pm).toString()
            ViewerApp(
                component = ai.componentName(),
                label = appLabel,
                // Some apps offer several entries (e.g. "Play" and "Share"); tell them apart.
                detail = activityLabel.takeIf { (perPackage[ai.packageName] ?: 0) > 1 && it != appLabel },
                icon = runCatching { ri.loadIcon(pm).toBitmap(iconPx, iconPx).asImageBitmap() }.getOrNull(),
            )
        }.sortedBy { it.label.lowercase() }
    }

    /** Name of the viewer chosen in this app, or null if none (or it was uninstalled). */
    fun savedLabel(video: Boolean): String? {
        val c = saved(video) ?: return null
        return runCatching { pm.getActivityInfo(c, 0) }.getOrNull()?.let { appLabel(it.packageName) }
    }

    /** The app Android opens this type with without asking, or null if it would ask. */
    fun systemDefault(video: Boolean, uri: Uri? = null): String? {
        val probe = Intent(Intent.ACTION_VIEW).setDataAndType(uri ?: probeUri(video), mimeType(video))
        val pkg = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            ?: return null
        // With no default set, Android resolves to its own chooser ("android" / intent resolver).
        if (pkg == "android" || pkg.contains("resolver")) return null
        return appLabel(pkg)
    }

    private fun save(video: Boolean, component: ComponentName?) {
        if (video) videoViewer = component else photoViewer = component
        scope.launch { settings.saveViewer(video, component?.flattenToString()) }
    }

    private fun handlers(intent: Intent): List<ResolveInfo> =
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }

    private fun appLabel(pkg: String): String =
        runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun launch(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private fun android.content.pm.ActivityInfo.componentName() = ComponentName(packageName, name)

@Composable
fun rememberMediaOpener(): MediaOpener {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val opener = remember { MediaOpener(context, ViewerSettings(context), scope) }
    LaunchedEffect(opener) { opener.load() }
    return opener
}

/** Our own "Open with" list, shown whenever [MediaOpener.request] is set. */
@Composable
fun ViewerPickerDialog(opener: MediaOpener) {
    val r = opener.request ?: return
    val apps = remember(r) { opener.apps(r.video, r.uri) }
    var always by remember(r) { mutableStateOf(r.remember) }
    val current = opener.saved(r.video)
    AlertDialog(
        onDismissRequest = opener::dismiss,
        title = {
            Text(
                when {
                    r.uri != null -> "Open with"
                    r.video -> "Default video viewer"
                    else -> "Default photo viewer"
                },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (r.uri != null && apps.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { always = !always },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = always, onCheckedChange = { always = it })
                        Text("Always use this app")
                    }
                }
                if (apps.isEmpty()) Text("No app on this phone can open this file.")
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    apps.forEach { app ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { opener.onPicked(app, always) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (app.icon != null) {
                                Image(app.icon, contentDescription = null, modifier = Modifier.size(40.dp))
                            } else {
                                Spacer(Modifier.size(40.dp))
                            }
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                app.detail?.let { Text(it, fontSize = 12.sp, color = Color.Gray) }
                            }
                            if (app.component == current) {
                                Icon(Icons.Filled.Check, contentDescription = "Current default")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = opener::dismiss) { Text("Cancel") } },
    )
}
