package com.sunnyhome.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pantalla de alarma a pantalla completa: se ve con el teléfono bloqueado y enciende la pantalla. */
class AlarmActivity : AppCompatActivity() {
    private val h = Handler(Looper.getMainLooper())
    private var clock: TextView? = null

    private val tick = object : Runnable {
        override fun run() {
            if (AlarmService.ringing == null) { finish(); return }
            clock?.text = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            h.postDelayed(this, 1000)
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val a = AlarmService.ringing
        if (a == null) { finish(); return }

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setPadding(px(24), px(24), px(24), px(24))
        root.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#E0845F"), Color.parseColor("#B8456A"))
        )

        fun text(s: String, size: Float, bold: Boolean): TextView {
            val t = TextView(this)
            t.text = s; t.textSize = size; t.setTextColor(Color.WHITE); t.gravity = Gravity.CENTER
            if (bold) t.setTypeface(null, Typeface.BOLD)
            return t
        }

        fun pill(label: String, bg: String, fg: String, onClick: () -> Unit): Button {
            val b = Button(this)
            b.text = label; b.textSize = 20f; b.isAllCaps = false
            b.setTextColor(Color.parseColor(fg))
            val d = GradientDrawable()
            d.setColor(Color.parseColor(bg)); d.cornerRadius = px(32).toFloat()
            b.background = d
            b.setOnClickListener { onClick() }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(68))
            lp.topMargin = px(14)
            b.layoutParams = lp
            return b
        }

        root.addView(text("⏰", 42f, false))
        val c = text(SimpleDateFormat("HH:mm", Locale.US).format(Date()), 84f, true)
        clock = c
        root.addView(c)
        root.addView(text(if (a.label.isBlank()) "¡Despierta!" else a.label, 22f, false))
        if (a.snooze > 0) root.addView(pill("😴 Posponer ${a.snooze} min", "#FFF8EC", "#4A2F27") { act(AlarmService.ACT_SNOOZE) })
        root.addView(pill("⏹ Detener", "#241A2B", "#FFFFFF") { act(AlarmService.ACT_STOP) })
        setContentView(root)
    }

    private fun act(action: String) {
        startService(Intent(this, AlarmService::class.java).setAction(action))
        finish()
    }

    override fun onResume() { super.onResume(); h.removeCallbacks(tick); h.post(tick) }
    override fun onPause() { h.removeCallbacks(tick); super.onPause() }
}
