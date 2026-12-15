package com.sunnyhome.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hace sonar la alarma como un reloj despertador: sonido por el canal de ALARMA (en bucle y con volumen que sube),
 * vibración, pantalla completa sobre el bloqueo, y botones Detener / Posponer. Se apaga sola a los 5 minutos
 * (si la alarma permite posponer, se pospone).
 */
class AlarmService : Service() {
    companion object {
        const val ACT_STOP = "sh.alarm.stop"
        const val ACT_SNOOZE = "sh.alarm.snooze"
        const val CH = "alarma"
        const val NID = 4100
        @Volatile var ringing: AlarmItem? = null
    }

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wl: PowerManager.WakeLock? = null
    private val h = Handler(Looper.getMainLooper())
    private var t0 = 0L

    private val tick = object : Runnable {
        override fun run() {
            val a = ringing ?: return
            val el = (System.currentTimeMillis() - t0) / 1000f
            val v = minOf(1f, 0.4f + el / 50f * 0.6f)
            try { player?.setVolume(v, v) } catch (_: Exception) { }
            if (el > 300f) {
                if (a.snooze > 0) Alarms.snooze(this@AlarmService, a.id, a.snooze)
                stopAll(); return
            }
            h.postDelayed(this, 1000)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACT_STOP -> { stopAll(); return START_NOT_STICKY }
            ACT_SNOOZE -> {
                val cur = ringing
                if (cur != null && cur.snooze > 0) Alarms.snooze(this, cur.id, cur.snooze)
                stopAll(); return START_NOT_STICKY
            }
        }
        val id = i?.getStringExtra("id") ?: ""
        val a = Alarms.load(this).firstOrNull { it.id == id }
            ?: AlarmItem(id, SimpleDateFormat("HH:mm", Locale.US).format(Date()), "", emptyList(), true, 0, "clasico", true, 0L)
        beginRing(a)
        return START_NOT_STICKY
    }

    private fun beginRing(a: AlarmItem) {
        releaseAll()
        ringing = a
        t0 = System.currentTimeMillis()
        ensureChannel()
        val n = buildNotif(a)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NID, n)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sunnyhome:alarm").apply { acquire(6 * 60 * 1000L) }
        startSound(a)
        if (a.vib) startVibration()
        // con la pantalla encendida, además de la notificación intentamos abrir la pantalla de alarma directamente
        try {
            startActivity(Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        } catch (_: Exception) { }
        h.removeCallbacks(tick)
        h.postDelayed(tick, 1000)
    }

    private fun startSound(a: AlarmItem) {
        try {
            val type = when (a.sound) {
                "melodia" -> RingtoneManager.TYPE_RINGTONE
                "suave" -> RingtoneManager.TYPE_NOTIFICATION
                else -> RingtoneManager.TYPE_ALARM
            }
            val uri = RingtoneManager.getDefaultUri(type)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            mp.setDataSource(this, uri)
            mp.isLooping = true
            mp.setVolume(0.4f, 0.4f)
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            Log.e("SunnyHome", "No se pudo reproducir el sonido de la alarma", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibration() {
        try {
            val v: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vibrator = v
            v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 250, 700, 800), 0))
        } catch (_: Exception) { }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CH, "Alarmas", NotificationManager.IMPORTANCE_HIGH)
        ch.setSound(null, null)
        ch.enableVibration(false)
        ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        nm.createNotificationChannel(ch)
    }

    private fun buildNotif(a: AlarmItem): Notification {
        val hm = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val full = PendingIntent.getActivity(
            this, 11,
            Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            flags
        )
        val stop = PendingIntent.getService(this, 12, Intent(this, AlarmService::class.java).setAction(ACT_STOP), flags)
        val b = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("⏰ " + (if (a.label.isBlank()) "Despertador" else a.label))
            .setContentText("$hm · toca para abrir")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true).setAutoCancel(false)
            .setContentIntent(full).setFullScreenIntent(full, true)
            .addAction(0, "Detener", stop)
        if (a.snooze > 0) {
            val snz = PendingIntent.getService(this, 13, Intent(this, AlarmService::class.java).setAction(ACT_SNOOZE), flags)
            b.addAction(0, "Posponer " + a.snooze + " min", snz)
        }
        return b.build()
    }

    private fun releaseAll() {
        h.removeCallbacks(tick)
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        try { vibrator?.cancel() } catch (_: Exception) { }
        vibrator = null
        try { if (wl?.isHeld == true) wl?.release() } catch (_: Exception) { }
        wl = null
    }

    private fun stopAll() {
        releaseAll()
        ringing = null
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        releaseAll()
        ringing = null
        super.onDestroy()
    }
}
