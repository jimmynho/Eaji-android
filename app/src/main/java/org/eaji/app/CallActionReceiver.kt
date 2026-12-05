package org.eaji.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** « Refuser » (notification ou écran d'appel) : prévient le serveur sans ouvrir Eaji, grâce au ticket de l'appel. */
class CallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_DECLINE = "org.eaji.app.DECLINE"

        fun decline(ctx: Context, callId: String, done: (() -> Unit)? = null) {
            val c = CallRingService.current
            CallRingService.stop(ctx, callId, missed = false)
            if (c == null || c.id != callId || c.ticket.isEmpty()) { done?.invoke(); return }
            thread(name = "eaji-decline") {
                try {
                    val conn = URL("${c.api.trimEnd('/')}/api/calls/${c.id}/reject-native").openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    val body = "{\"ticket\":\"" + c.ticket.replace("\"", "") + "\"}"
                    conn.outputStream.use { it.write(body.toByteArray()) }
                    conn.responseCode
                    conn.disconnect()
                } catch (_: Exception) { /* pas de réseau : l'appel deviendra « manqué » côté serveur */ }
                done?.invoke()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DECLINE) return
        val id = intent.getStringExtra(MainActivity.EXTRA_CALL_ID) ?: return
        val pending = goAsync()
        decline(context.applicationContext, id) { pending.finish() }
    }
}
