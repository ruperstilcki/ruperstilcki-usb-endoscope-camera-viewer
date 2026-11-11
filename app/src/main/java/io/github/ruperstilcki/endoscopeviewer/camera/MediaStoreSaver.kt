package io.github.ruperstilcki.endoscopeviewer.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saves photos and videos to the shared gallery under Pictures/Endoscope and Movies/Endoscope. */
object MediaStoreSaver {
    private const val ALBUM = "Endoscope"

    private fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /** True on Android 10+ where no storage permission is needed. */
    val needsLegacyPermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    @Throws(IOException::class)
    fun savePhoto(context: Context, bitmap: Bitmap): Uri {
        val name = "ENDO_${timestamp()}.jpg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("Could not create gallery entry")
            try {
                resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    ?: throw IOException("Could not open gallery entry")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw IOException("Could not save photo", e)
            }
        } else {
            val file = File(legacyDir(Environment.DIRECTORY_PICTURES), name)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
            return fileUri(context, file)
        }
    }

    /** A destination for a new MP4. Call [finish] after the muxer is stopped, or [abort] on failure. */
    class VideoTarget internal constructor(
        val fd: ParcelFileDescriptor,
        val uri: Uri,
        private val file: File?,
    ) {
        fun finish(context: Context) {
            fd.close()
            if (file != null) {
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            } else {
                val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                context.contentResolver.update(uri, values, null, null)
            }
        }

        fun abort(context: Context) {
            runCatching { fd.close() }
            if (file != null) file.delete() else context.contentResolver.delete(uri, null, null)
        }
    }

    @Throws(IOException::class)
    fun createVideo(context: Context): VideoTarget {
        val name = "ENDO_${timestamp()}.mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IOException("Could not create gallery entry")
            val fd = resolver.openFileDescriptor(uri, "rw") ?: run {
                resolver.delete(uri, null, null)
                throw IOException("Could not open gallery entry")
            }
            return VideoTarget(fd, uri, null)
        } else {
            val file = File(legacyDir(Environment.DIRECTORY_MOVIES), name)
            val fd = ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
            return VideoTarget(fd, fileUri(context, file), file)
        }
    }

    /**
     * Newest photo or video this app saved that still exists (deleted/trashed items are skipped),
     * so the gallery buttons never point at something the user removed.
     */
    fun latest(context: Context, video: Boolean): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (video) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val dir = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
            return runCatching {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("$dir/$ALBUM%"),
                    "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${MediaStore.MediaColumns._ID} DESC",
                )?.use { c ->
                    if (c.moveToFirst()) android.content.ContentUris.withAppendedId(collection, c.getLong(0)) else null
                }
            }.getOrNull()
        } else {
            val dir = runCatching {
                @Suppress("DEPRECATION")
                File(Environment.getExternalStoragePublicDirectory(if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES), ALBUM)
            }.getOrNull() ?: return null
            val ext = if (video) ".mp4" else ".jpg"
            val newest = dir.listFiles { f -> f.isFile && f.name.endsWith(ext) }?.maxByOrNull { it.lastModified() }
            return newest?.let { fileUri(context, it) }
        }
    }

    /** Small preview of a saved item, or null if it can't be read. */
    fun thumbnail(context: Context, uri: Uri, video: Boolean): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(uri, android.util.Size(192, 192), null)
        } else if (video) {
            val r = android.media.MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                r.getFrameAtTime(0)?.let { android.media.ThumbnailUtils.extractThumbnail(it, 192, 192) }
            } finally {
                r.release()
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 8 }
                android.graphics.BitmapFactory.decodeStream(input, null, opts)
            }
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun legacyDir(type: String): File =
        File(Environment.getExternalStoragePublicDirectory(type), ALBUM).apply {
            if (!exists() && !mkdirs()) throw IOException("Could not create $absolutePath")
        }

    private fun fileUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}
