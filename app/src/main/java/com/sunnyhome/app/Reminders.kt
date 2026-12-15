package com.sunnyhome.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Recordatorios diarios nativos (pregunta del día "q" y tareas "t"): suenan aunque la app esté cerrada. */
object Reminders {
    private fun pi(ctx: Context, k: String) = PendingIntent.getBroadcast(
        ctx, if (k == "q") 7001 else 7002,
        Intent(ctx, ReminderReceiver::class.java).putExtra("k", k),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun set(ctx: Context, k: String, on: Boolean, t: String) {
        val sp = Sh.sp(ctx)
        if (sp.getBoolean("rem_on_$k", false) == on && sp.getString("rem_t_$k", "") == t && sp.getBoolean("rem_sch_$k", false) == on) return
        sp.edit().putBoolean("rem_on_$k", on).putString("rem_t_$k", t).apply()
        schedule(ctx, k)
    }

    fun schedule(ctx: Context, k: String) {
        val sp = Sh.sp(ctx)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi(ctx, k))
        val on = sp.getBoolean("rem_on_$k", false)
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(sp.getString("rem_t_$k", "") ?: "")
        if (!on || m == null) { sp.edit().putBoolean("rem_sch_$k", false).apply(); return }
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt())
            set(Calendar.MINUTE, m.groupValues[2].toInt())
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_YEAR, 1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi(ctx, k))
        sp.edit().putBoolean("rem_sch_$k", true).apply()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val k = i.getStringExtra("k") ?: return
        val sp = Sh.sp(ctx)
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (sp.getBoolean("rem_on_$k", false) && sp.getString("rem_skip_$k", "") != today) {
            val dt = if (k == "q") "🍳 Pregunta del día" else "📋 Tus pendientes de hoy"
            val db = if (k == "q") "¿Ya respondiste? 💞" else "Revisa tus tareas y rutinas"
            Notifier.show(
                ctx, sp.getString("rem_title_$k", dt) ?: dt, sp.getString("rem_body_$k", db) ?: db,
                if (k == "q") 5001 else 5002, open = k
            )
        }
        Reminders.schedule(ctx, k)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Reminders.schedule(ctx, "q"); Reminders.schedule(ctx, "t")
        Alarms.rescheduleAll(ctx)   // alarmas despertador nativas
    }
}
