package io.github.ruperstilcki.endoscopeviewer.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import io.github.ruperstilcki.endoscopeviewer.data.ViewTransform

/**
 * Native code draws frames into a TextureView; rotation, mirroring, aspect-fit and pinch-zoom
 * are applied with the view's transform matrix, so they cost nothing per frame.
 */
@Composable
fun CameraPreview(
    frameWidth: Int,
    frameHeight: Int,
    transform: ViewTransform,
    onSurfaceAvailable: (Surface) -> Unit,
    onSurfaceDestroyed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, panChange, zoomChange, _ ->
                    zoom = (zoom * zoomChange).coerceIn(1f, 8f)
                    val maxX = size.width * (zoom - 1f) / 2f
                    val maxY = size.height * (zoom - 1f) / 2f
                    pan = Offset(
                        (pan.x + panChange.x).coerceIn(-maxX, maxX),
                        (pan.y + panChange.y).coerceIn(-maxY, maxY),
                    )
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (zoom > 1.01f) {
                        zoom = 1f
                        pan = Offset.Zero
                    } else {
                        zoom = 2.5f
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
                val apply = {
                    view.setTransform(
                        previewMatrix(
                            view.width.toFloat(), view.height.toFloat(),
                            frameWidth.toFloat(), frameHeight.toFloat(),
                            transform, zoom, pan,
                        ),
                    )
                }
                apply()
                // Re-apply when the view is (re)laid out, e.g. on screen rotation.
                (view.tag as? android.view.View.OnLayoutChangeListener)?.let(view::removeOnLayoutChangeListener)
                val listener = android.view.View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                    if (r - l != or - ol || b - t != ob - ot) apply()
                }
                view.tag = listener
                view.addOnLayoutChangeListener(listener)
            },
        )
    }
}

internal fun previewMatrix(
    viewW: Float,
    viewH: Float,
    frameW: Float,
    frameH: Float,
    t: ViewTransform,
    zoom: Float,
    pan: Offset,
): Matrix {
    val m = Matrix()
    if (viewW <= 0f || viewH <= 0f || frameW <= 0f || frameH <= 0f) return m
    // TextureView stretches the buffer to the view; undo that so content is frameW x frameH.
    m.setScale(frameW / viewW, frameH / viewH)
    m.postTranslate(-frameW / 2f, -frameH / 2f)
    m.postScale(if (t.mirrorH) -1f else 1f, if (t.mirrorV) -1f else 1f)
    m.postRotate(t.rotation.toFloat())
    val sideways = t.rotation % 180 != 0
    val rw = if (sideways) frameH else frameW
    val rh = if (sideways) frameW else frameH
    val fit = minOf(viewW / rw, viewH / rh) * zoom
    m.postScale(fit, fit)
    m.postTranslate(viewW / 2f + pan.x, viewH / 2f + pan.y)
    return m
}
