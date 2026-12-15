package com.sunnyhome.app

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Recibe los push de Firebase (mensajes, notas, fotos, respuestas y llamadas) aunque la app esté cerrada. */
class PushService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        Sh.sp(this).edit().putString("fcm", token).apply()
    }

    override fun onMessageReceived(msg: RemoteMessage) {
        // Con la app abierta ya se avisa dentro de la propia app
        if (MainActivity.visible) return
        val d = msg.data
        if (d.isEmpty()) return
        val call = d["type"] == "call"
        Notifier.show(
            this, d["title"] ?: "SunnyHome", d["body"] ?: "",
            if (call) Notifier.CALL_ID else System.currentTimeMillis().toInt(),
            open = d["open"] ?: "", callId = d["call_id"] ?: "",
            ts = d["ts"]?.toLongOrNull() ?: 0L, call = call
        )
    }
}
