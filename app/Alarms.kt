package com.sunnyhome.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.util.Calendar

/** Una alarma tal como la guarda la web (index.html). days: 0 = domingo … 6 = sábado; vacío = una sola vez (usa "at"). */
data class AlarmItem(
    val id: String, val t: String, val label: String, val days: List<Int>,
    val on: Boolean, val snooze: Int, val sound: String, val vib: Boolean, val at: Long
)

/**
 * Alarmas nativas: se programan con setAlarmClock (como el reloj del sistema), así que suenan aunque la app
 * esté cerrada, el teléfono bloqueado o en ahorro de batería (Doze), y no necesitan permiso de "alarmas exactas".
 */
object Alarms {
    private const val K_JSON = "al_json"
    private const val K_IDS = "al_ids"

    fun parse(json: String): List<AlarmItem> {
        val out = mutableListOf<AlarmItem>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val d = o.optJSONArray("d")
                val days = mutableListOf<Int>()
                if (d != null) for (j in 0 until d.length()) days.add(d.getInt(j))
                val t = o.optString("t", "07:00")
                if (!Regex("^\\d{1,2}:\\d{2}$").matches(t)) continue
                out.add(
                    AlarmItem(
                        o.getString("id"), t, o.optString("l", ""), days,
                        o.optInt("on", 0) == 1, o.optInt("sn", 0), o.optString("snd", "clasico"),
                        o.optInt("vib", 1) == 1, o.optLong("at", 0L)
                    )
                )
            }
        } catch (_: Exception) { }
        return out
    }

    fun load(ctx: Context): List<AlarmItem> = parse(Sh.sp(ctx).getString(K_JSON, "[]") ?: "[]")

    /** La web manda aquí la lista completa cada vez que cambia. */
    fun sync(ctx: Context, json: String) {
        val sp = Sh.sp(ctx)
        val list = parse(json)
        val ed = sp.edit()
        val oldIds: Set<String> = sp.getStringSet(K_IDS, emptySet()) ?: emptySet()
        for (id in oldIds) if (list.none { it.id == id }) { ed.remove("al_snz_$id"); ed.remove("al_sig_$id") }
        for (a in list) {
            val sig = a.t + "|" + a.days.sorted().joinToString(",")
            // se borra la posposición si cambiaron hora/días o si la persona apagó la alarma a mano
            val userOff = !a.on && (a.days.isNotEmpty() || a.at > 0L)
            if (sp.getString("al_sig_${a.id}", null) != sig || userOff) ed.remove("al_snz_${a.id}")
            ed.putString("al_sig_${a.id}", sig)
        }
        ed.putString(K_JSON, json).apply()
        rescheduleAll(ctx)
    }

    fun nextTrigger(a: AlarmItem, now: Long): Long {
        if (!a.on) return 0L
        if (a.days.isEmpty()) return if (a.at > now) a.at else 0L
        val parts = a.t.split(":").map { it.toInt() }
        for (k in 0..7) {
            val c = Calendar.getInstance()
            c.timeInMillis = now
            c.add(Calendar.DAY_OF_YEAR, k)
            c.set(Calendar.HOUR_OF_DAY, parts[0]); c.set(Calendar.MINUTE, parts[1])
            c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
            val dow = c.get(Calendar.DAY_OF_WEEK) - 1
            if (c.timeInMillis > now && a.days.contains(dow)) return c.timeInMillis
        }
        return 0L
    }

    private fun pi(ctx: Context, id: String, snooze: Boolean): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction("sh.alarm.fire")
            .putExtra("id", id).putExtra("snz", snooze)
        return PendingIntent.getBroadcast(
            ctx, (id + (if (snooze) "#s" else "")).hashCode(), i,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun arm(ctx: Context, am: AlarmManager, id: String, at: Long, snooze: Boolean) {
        val show = PendingIntent.getActivity(
            ctx, 7100, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi(ctx, id, snooze))
    }

    fun rescheduleAll(ctx: Context) {
        val sp = Sh.sp(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = System.currentTimeMillis()
        val prev: Set<String> = sp.getStringSet(K_IDS, emptySet()) ?: emptySet()
        for (id in prev) { am.cancel(pi(ctx, id, false)); am.cancel(pi(ctx, id, true)) }
        val ids = HashSet<String>()
        for (a in load(ctx)) {
            ids.add(a.id)
            val t = nextTrigger(a, now)
            if (t > 0L) arm(ctx, am, a.id, t, false)
            val s = sp.getLong("al_snz_${a.id}", 0L)
            if (s > now) arm(ctx, am, a.id, s, true)
            else if (s != 0L) sp.edit().remove("al_snz_${a.id}").apply()
        }
        sp.edit().putStringSet(K_IDS, ids).apply()
    }

    /** Se llama cuando suena una alarma: apaga las de una sola vez y programa la siguiente de las repetidas. */
    fun onFired(ctx: Context, id: String, wasSnooze: Boolean) {
        val sp = Sh.sp(ctx)
        if (wasSnooze) {
            sp.edit().remove("al_snz_$id").apply()
        } else {
            val a = load(ctx).firstOrNull { it.id == id }
            if (a != null && a.days.isEmpty()) {
                try {
                    val arr = JSONArray(sp.getString(K_JSON, "[]") ?: "[]")
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        if (o.optString("id") == id) { o.put("on", 0); o.put("at", 0) }
                    }
                    sp.edit().putString(K_JSON, arr.toString()).apply()
                } catch (_: Exception) { }
            }
        }
        rescheduleAll(ctx)
    }

    fun snooze(ctx: Context, id: String, minutes: Int) {
        Sh.sp(ctx).edit().putLong("al_snz_$id", System.currentTimeMillis() + minutes * 60000L).apply()
        rescheduleAll(ctx)
    }

    /** "ok" o el texto de lo que falta permitir en el teléfono. */
    fun status(ctx: Context): String {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled())
            return "Activa las notificaciones de SunnyHome para que la alarma se vea y suene."
        if (Build.VERSION.SDK_INT >= 34) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!nm.canUseFullScreenIntent())
                return "Permite las notificaciones a pantalla completa para que la alarma aparezca con el teléfono bloqueado."
        }
        return "ok"
    }

    fun openFix(ctx: Context) {
        val i = Intent()
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            i.action = Settings.ACTION_APP_NOTIFICATION_SETTINGS
            i.putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        } else if (Build.VERSION.SDK_INT >= 34) {
            i.action = Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT
            i.data = Uri.parse("package:" + ctx.packageName)
        } else return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(i) } catch (_: Exception) {
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) { }
        }
    }
}

/** Android lo llama a la hora de la alarma. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return
        val snz = i.getBooleanExtra("snz", false)
        val a = Alarms.load(ctx).firstOrNull { it.id == id }
        val valid = a != null && (snz || a.on)
        Alarms.onFired(ctx, id, snz)
        if (!valid) return
        ContextCompat.startForegroundService(ctx, Intent(ctx, AlarmService::class.java).putExtra("id", id))
    }
}
