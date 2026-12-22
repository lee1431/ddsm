package com.llsshh.ddsm

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.security.MessageDigest

/** One text-only delivery notification per date + master waybill on this device. */
internal object DeliverySms {
    const val PREFS = "delivery_sms"
    const val MESSAGE = "안녕하세요. 택배 배송기사입니다. 금일 물품 배송을 완료하였습니다. 감사합니다."
    private val lock = Any()

    private fun keyFor(date: String, waybill: String): String? {
        if (!date.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) ||
            !waybill.matches(Regex("[A-Za-z0-9-]{4,100}"))) return null
        val master = if (waybill.matches(Regex("\\d{16}"))) waybill.take(13) else waybill
        return MessageDigest.getInstance("SHA-256").digest("$date:$master".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun status(context: Context, date: String, waybill: String): String {
        val key = keyFor(date, waybill) ?: return "invalid"
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, "not_found") ?: "not_found"
    }

    fun send(context: Context, date: String, waybill: String, rawPhone: String): String = synchronized(lock) {
        val key = keyFor(date, waybill) ?: return@synchronized "invalid"
        // Match the web's single Korean mobile-number validation.
        val phone = rawPhone.trim()
        if (!phone.matches(Regex("(?:010|\\+82[ .-]?10)[ .-]?\\d{4}[ .-]?\\d{4}"))) return@synchronized "invalid"
        val digits = phone.replace(Regex("[ .-]"), "")
        val normalized = if (digits.startsWith("+82")) "0" + digits.substring(3) else digits
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS)
            != PackageManager.PERMISSION_GRANTED) return@synchronized "permission"
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(key)) return@synchronized if (prefs.getString(key, "") == "failed") "previous_failed" else "duplicate"
        val subscription = try { SubscriptionManager.getDefaultSmsSubscriptionId() } catch (_: Exception) { -1 }
        if (subscription < 0) return@synchronized "no_sim"
        @Suppress("DEPRECATION")
        val manager = try { SmsManager.getSmsManagerForSubscriptionId(subscription) } catch (_: Exception) { return@synchronized "no_sim" }
        val intent = Intent(context, DeliverySmsReceiver::class.java).apply {
            action = "com.llsshh.ddsm.DELIVERY_SMS_SENT"
            data = Uri.parse("ddsm-sms://sent/$key")
            putExtra("key", key)
        }
        val pending = PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Write before handing off to modem; never auto-retry uncertain or failed sends.
        if (!prefs.edit().putString(key, "submitted").commit()) return@synchronized "error"
        try {
            manager.sendTextMessage(normalized, null, MESSAGE, pending, null)
            "submitted"
        } catch (_: Exception) {
            prefs.edit().putString(key, "failed").apply()
            "error"
        }
    }
}

class DeliverySmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.llsshh.ddsm.DELIVERY_SMS_SENT") return
        val key = intent.getStringExtra("key") ?: return
        val success = resultCode == Activity.RESULT_OK
        context.getSharedPreferences(DeliverySms.PREFS, Context.MODE_PRIVATE)
            .edit().putString(key, if (success) "sent" else "failed").apply()
        Toast.makeText(context, if (success) "배송완료 문자 발송됨" else "문자 발송 실패 · 발송 내역을 확인하세요.", Toast.LENGTH_LONG).show()
    }
}
