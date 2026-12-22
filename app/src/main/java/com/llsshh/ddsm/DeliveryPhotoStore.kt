package com.llsshh.ddsm

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import androidx.core.content.ContextCompat
import java.io.File

/** Saves the completed JPEG to a gallery-visible DDSM album, not the WebView cache. */
internal object DeliveryPhotoStore {
    private const val MAX_BYTES = 600 * 1024

    fun save(context: Context, filename: String, encoded: String): String {
        if (!filename.matches(Regex("DDSM-[0-9]{4}-[0-9]{2}-[0-9]{2}-[A-Za-z0-9_-]{0,68}\\.jpg")))
            return "invalid"
        if (encoded.length > ((MAX_BYTES + 2) / 3) * 4) return "invalid"
        val bytes = try { Base64.decode(encoded, Base64.NO_WRAP) }
            catch (_: IllegalArgumentException) { return "invalid" }
        if (bytes.size !in 4..MAX_BYTES || bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
            bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte()) return "invalid"
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        catch (_: Exception) { return "invalid" }
        if (bounds.outMimeType != "image/jpeg" || bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1920)
            return "invalid"

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/DDSM")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return "error"
                try {
                    val output = resolver.openOutputStream(uri) ?: error("No output stream")
                    output.use { it.write(bytes) }
                    val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    if (resolver.update(uri, published, null, null) <= 0) error("Could not publish image")
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                    return "permission"
                @Suppress("DEPRECATION")
                val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "DDSM")
                if (!folder.isDirectory && !folder.mkdirs()) return "error"
                var file = File(folder, filename)
                var copy = 1
                while (file.exists()) { file = File(folder, filename.removeSuffix(".jpg") + "_${copy++}.jpg") }
                try { file.writeBytes(bytes) } catch (e: Exception) { file.delete(); throw e }
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
            }
            "saved"
        } catch (_: Exception) {
            "error"
        }
    }
}
