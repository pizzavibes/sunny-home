package com.sunnyhome.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Sh {
    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("sh", Context.MODE_PRIVATE)
}

object Notifier {
    const val CH_MSG = "sunnyhome"
    const val CH_CALL = "llamadas"
    const val CALL_ID = 4001

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_MSG, "Mensajes y avisos", NotificationManager.IMPORTANCE_HIGH))
        val call = NotificationChannel(CH_CALL, "Llamadas", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 300, 500, 300, 500)
        }
        nm.createNotificationChannel(call)
    }

    fun show(
        ctx: Context, title: String, body: String, id: Int,
        open: String = "", callId: String = "", ts: Long = 0L, call: Boolean = false
    ) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        channels(ctx)
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("open", open).putExtra("call_id", callId).putExtra("ts", ts)
        val pi = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(ctx, if (call) CH_CALL else CH_MSG)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title.ifBlank { "SunnyHome" })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi).setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (call) b.setCategory(NotificationCompat.CATEGORY_CALL).setTimeoutAfter(45000)
        val n = b.build()
        if (call) n.flags = n.flags or Notification.FLAG_INSISTENT
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) { }
    }
}
