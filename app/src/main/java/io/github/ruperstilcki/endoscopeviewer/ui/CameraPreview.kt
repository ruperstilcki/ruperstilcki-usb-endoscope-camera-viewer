package io.github.ruperstilcki.endoscopeviewer.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import io.github.ruperstilcki.endoscopeviewer.data.ViewTransform

/**
 * Native code draws frames into a TextureView; rotation, mirroring, aspect-fit and zoom are
 * applied with the view's transform matrix, so they cost nothing per frame.
 *
 * Zoom is described by a factor and the point of the raw frame (0..1) shown at the screen centre,
 * so the same numbers can crop saved photos and recorded video.
 */
@Composable
fun CameraPreview(
    frameWidth: Int,
    frameHeight: Int,
    transform: ViewTransform,
    zoom: Float,
    zoomX: Float,
    zoomY: Float,
    onZoomChange: (zoom: Float, centerX: Float, centerY: Float) -> Unit,
    onSurfaceAvailable: (Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Gesture callbacks are created once; read the latest values through these.
    val geometry by rememberUpdatedState(Geometry(frameWidth, frameHeight, transform, zoom, zoomX, zoomY))
    val onZoom by rememberUpdatedState(onZoomChange)

    Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    val g = geometry
                    val vw = size.width.toFloat()
                    val vh = size.height.toFloat()
                    // Zoom around the fingers: the frame point under the centroid stays put.
                    val focus = g.viewToFrame(vw, vh, centroid)
                    val newZoom = (g.zoom * zoomChange).coerceIn(1f, ViewerViewModel.MAX_ZOOM)
                    val k = g.zoom / newZoom
                    var cx = focus.x + (g.zoomX - focus.x) * k
                    var cy = focus.y + (g.zoomY - focus.y) * k
                    // Drag: move the picture with the finger.
                    val moved = g.copy(zoom = newZoom, zoomX = cx, zoomY = cy)
                    val a = moved.viewToFrame(vw, vh, Offset.Zero)
                    val b = moved.viewToFrame(vw, vh, pan)
                    cx -= b.x - a.x
                    cy -= b.y - a.y
                    onZoom(newZoom, cx, cy)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { tap ->
                    val g = geometry
                    if (g.zoom > 1.01f) {
                        onZoom(1f, 0.5f, 0.5f)
                    } else {
                        // Zoom in on the spot that was tapped.
                        val p = g.viewToFrame(size.width.toFloat(), size.height.toFloat(), tap)
                        onZoom(2f, p.x, p.y)
                    }
                })
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var surface: Surface? = null

                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            surface = Surface(st).also(onSurfaceAvailable)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            onSurfaceDestroyed()
                            surface?.release()
                            surface = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            update = { view ->
                val g = geometry
                val apply = { view.setTransform(g.matrix(view.width.toFloat(), view.height.toFloat())) }
                apply()
                // Re-apply when the view is (re)laid out, e.g. on screen rotation.
                (view.tag as? View.OnLayoutChangeListener)?.let(view::removeOnLayoutChangeListener)
                val listener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                    if (r - l != or - ol || b - t != ob - ot) apply()
                }
                view.tag = listener
                view.addOnLayoutChangeListener(listener)
            },
        )
    }
}

internal data class Geometry(
    val frameW: Int,
    val frameH: Int,
    val t: ViewTransform,
    val zoom: Float,
    val zoomX: Float,
    val zoomY: Float,
) {
    /** TextureView transform for a view of size [viewW] x [viewH]. */
    fun matrix(viewW: Float, viewH: Float): Matrix {
        val m = Matrix()
        val fw = frameW.toFloat()
        val fh = frameH.toFloat()
        if (viewW <= 0f || viewH <= 0f || fw <= 0f || fh <= 0f) return m
        // TextureView stretches the buffer to the view; undo that so content is fw x fh pixels.
        m.setScale(fw / viewW, fh / viewH)
        // Put the zoom centre at the origin, then mirror/rotate/scale around it.
        m.postTranslate(-zoomX * fw, -zoomY * fh)
        m.postScale(if (t.mirrorH) -1f else 1f, if (t.mirrorV) -1f else 1f)
        m.postRotate(t.rotation.toFloat())
        val sideways = t.rotation % 180 != 0
        val rw = if (sideways) fh else fw
        val rh = if (sideways) fw else fh
        val fit = minOf(viewW / rw, viewH / rh) * zoom
        m.postScale(fit, fit)
        m.postTranslate(viewW / 2f, viewH / 2f)
        return m
    }

    /** Maps a point on screen to normalised (0..1) raw-frame coordinates. */
    fun viewToFrame(viewW: Float, viewH: Float, p: Offset): Offset {
        val inv = Matrix()
        if (!matrix(viewW, viewH).invert(inv)) return Offset(zoomX, zoomY)
        val pts = floatArrayOf(p.x, p.y)
        inv.mapPoints(pts)
        // Inverse lands in the view-sized texture space; dividing by the view size normalises it.
        return Offset(pts[0] / viewW, pts[1] / viewH)
    }
}
