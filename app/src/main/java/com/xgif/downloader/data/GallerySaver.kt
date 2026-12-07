package com.xgif.downloader.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Saves a GIF so it shows up in the phone's gallery / photo picker and in other
 * apps' "recent images" — the whole point of the app, so it must never quietly
 * land in app-private storage.
 */
object GallerySaver {

    private const val ALBUM = "XGif"

    data class Saved(val uri: Uri, val displayPath: String)

    fun save(context: Context, gifFile: File, displayName: String): Saved {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return saveViaMediaStore(context, gifFile, displayName)
        }
        return saveLegacy(context, gifFile, displayName)
    }

    private fun saveViaMediaStore(context: Context, gifFile: File, displayName: String): Saved {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("无法在图库中创建文件")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                gifFile.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("无法写入图库")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return Saved(uri, "Pictures/$ALBUM/$displayName")
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, gifFile: File, displayName: String): Saved {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            ALBUM,
        )
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("无法创建相册目录")
        val dest = File(dir, displayName)
        gifFile.inputStream().use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        var scanned = false
        MediaScannerConnection.scanFile(
            context,
            arrayOf(dest.absolutePath),
            arrayOf("image/gif"),
        ) { _, _ -> scanned = true }
        return Saved(Uri.fromFile(dest), dest.absolutePath)
    }

    /** Copies the GIF into app-private storage so history entries stay openable. */
    fun copyToAppStorage(context: Context, gifFile: File, name: String): File {
        val dir = File(context.filesDir, "gifs").apply { mkdirs() }
        val dest = File(dir, name)
        if (dest.absolutePath != gifFile.absolutePath) {
            gifFile.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return dest
    }
}
