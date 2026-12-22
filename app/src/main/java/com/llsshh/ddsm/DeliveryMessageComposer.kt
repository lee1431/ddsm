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
    private const val MAX_RECEIPT_BYTES = 600 * 1024
    private const val MAX_BODY = 4000
    private const val PHOTO_LIFETIME_MS = 24L * 60 * 60 * 1000

    fun open(context: Context, phone: String, body: String, photoBase64: String, receiptBase64: String = ""): String {
        if (!phone.matches(Regex("(?:010\\d{8}|050\\d{8,9})")) || body.isBlank() || body.length > MAX_BODY)
            return "invalid"

        val smsPackage = try { Telephony.Sms.getDefaultSmsPackage(context) } catch (_: Exception) { null }
        if (photoBase64.isEmpty()) {
            if (receiptBase64.isNotEmpty()) return "invalid_photo"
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
        val delivery = decodeJpeg(photoBase64, MAX_PHOTO_BYTES) ?: return "invalid_photo"
        val receipt = if (receiptBase64.isEmpty()) null
            else decodeJpeg(receiptBase64, MAX_RECEIPT_BYTES) ?: return "invalid_receipt"

        val createdFiles = mutableListOf<File>()
        return try {
            val folder = File(context.cacheDir, "ddsm_mms")
            if (!folder.exists() && !folder.mkdirs()) return "error"
            folder.listFiles()?.filter { it.isFile && it.name.startsWith("delivery_") &&
                System.currentTimeMillis() - it.lastModified() > PHOTO_LIFETIME_MS }?.forEach { it.delete() }
            fun writeAttachment(prefix: String, bytes: ByteArray): Uri {
                val file = File.createTempFile(prefix, ".jpg", folder)
                createdFiles.add(file)
                file.writeBytes(bytes)
                return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
            val uris = arrayListOf(writeAttachment("delivery_photo_", delivery))
            if (receipt != null) uris.add(writeAttachment("delivery_receipt_", receipt))
            // Keep one-photo ACTION_SEND compatibility; two photos must travel
            // together via ACTION_SEND_MULTIPLE, with read grants for both URIs.
            val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                setPackage(smsPackage)
                putExtra("address", phone)
                putExtra(Intent.EXTRA_PHONE_NUMBER, phone)
                putExtra("sms_body", body)
                putExtra(Intent.EXTRA_TEXT, body)
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0])
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = ClipData.newRawUri("배송 사진", uris[0]).apply {
                    for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            if (uris.size == 1) "opened_photo" else "opened_photos"
        } catch (_: Exception) {
            createdFiles.forEach { it.delete() }
            "error"
        }
    }

    private fun decodeJpeg(encoded: String, limit: Int): ByteArray? {
        if (encoded.length > ((limit + 2) / 3) * 4) return null
        val bytes = try { Base64.decode(encoded, Base64.NO_WRAP) }
            catch (_: IllegalArgumentException) { return null }
        if (bytes.size !in 4..limit ||
            bytes[0] != 0xff.toByte() || bytes[1] != 0xd8.toByte() ||
            bytes[bytes.lastIndex - 1] != 0xff.toByte() || bytes.last() != 0xd9.toByte())
            return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        catch (_: Exception) { return null }
        if (bounds.outMimeType != "image/jpeg" || bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1920)
            return null
        return bytes
    }
}
