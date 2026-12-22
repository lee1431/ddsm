package com.llsshh.ddsm

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Telephony
import android.util.Base64
import androidx.core.content.FileProvider
import java.io.File

/** Opens only the user's SMS/MMS application. Never sends a message itself. */
internal object DeliveryMessageComposer {
    private const val MAX_PHOTO_BYTES = 300 * 1024
    private const val MAX_PHOTO_BASE64 = ((MAX_PHOTO_BYTES + 2) / 3) * 4
    private const val MAX_BODY = 4000
    private const val PHOTO_LIFETIME_MS = 24L * 60 * 60 * 1000

    fun open(context: Context, phone: String, body: String, photoBase64: String): String {
        if (!phone.matches(Regex("010\\d{8}")) || body.isBlank() || body.length > MAX_BODY)
            return "invalid"

        val smsPackage = try { Telephony.Sms.getDefaultSmsPackage(context) } catch (_: Exception) { null }
        if (photoBase64.isEmpty()) {
            val textIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).apply {
                if (smsPackage != null) setPackage(smsPackage)
                putExtra("sms_body", body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return try {
                context.startActivity(textIntent)
                "opened_text"
            } catch (_: Exception) {
                "no_app"
            }
        }

        // Do not expose the delivery image to arbitrary apps via a general chooser.
        if (smsPackage.isNullOrBlank()) return "no_app"
        if (photoBase64.length > MAX_PHOTO_BASE64) return "invalid_photo"
        val bytes = try { Base64.decode(photoBase64, Base64.NO_WRAP) }
            catch (_: IllegalArgumentException) { return "invalid_photo" }
        if (bytes.size !in 4..MAX_PHOTO_BYTES ||
            bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
            bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte())
            return "invalid_photo"
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        catch (_: Exception) { return "invalid_photo" }
        if (bounds.outMimeType != "image/jpeg" || bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1920)
            return "invalid_photo"

        var createdFile: File? = null
        return try {
            val folder = File(context.cacheDir, "ddsm_mms")
            if (!folder.exists() && !folder.mkdirs()) return "error"
            folder.listFiles()?.filter { it.isFile && it.name.startsWith("delivery_") &&
                System.currentTimeMillis() - it.lastModified() > PHOTO_LIFETIME_MS }?.forEach { it.delete() }
            val file = File.createTempFile("delivery_", ".jpg", folder)
            createdFile = file
            file.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            // ACTION_SEND with an image MIME type gives SMS clients the strongest
            // attachment handoff. Recipient/body extras are client-dependent;
            // the driver must verify them and tap Send in the messaging app.
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                setPackage(smsPackage)
                putExtra("address", phone)
                putExtra(Intent.EXTRA_PHONE_NUMBER, phone)
                putExtra("sms_body", body)
                putExtra(Intent.EXTRA_TEXT, body)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("배송 사진", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "opened_photo"
        } catch (_: Exception) {
            createdFile?.delete()
            "error"
        }
    }
}
