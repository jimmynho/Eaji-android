package org.eaji.app.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.eaji.app.MainActivity
import java.net.HttpURLConnection
import java.net.URL

/** Boutons Répondre / Refuser (notification ou écran d'appel). */
class CallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ANSWER = "org.eaji.app.ANSWER"; const val DECLINE = "org.eaji.app.DECLINE"

        fun answer(c: Context) {
            val d = RingingService.currentCall
            RingingService.stop(c)
            // Eaji s'ouvre sur la conversation : la page trouve l'appel (/api/calls/incoming) et décroche.
            c.startActivity(Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("go", "answer:" + (d?.get("callId") ?: "")))
        }

        fun decline(c: Context) {
            val d = RingingService.currentCall
            RingingService.stop(c)
            val callId = d?.get("callId"); val ticket = d?.get("ticket"); val api = d?.get("api") ?: "https://api.eaji.org"
            if (callId.isNullOrBlank() || ticket.isNullOrBlank()) return
            // Refus sans ouvrir Eaji : « ticket » à usage unique créé par le serveur pour CET appel (pas un mot de passe).
            Thread {
                try {
                    val con = URL("$api/api/calls/$callId/reject-native").openConnection() as HttpURLConnection
                    con.requestMethod = "POST"; con.doOutput = true; con.connectTimeout = 8000; con.readTimeout = 8000
                    con.setRequestProperty("Content-Type", "application/json")
                    con.outputStream.use { it.write(org.json.JSONObject().put("ticket", ticket).toString().toByteArray()) }
                    con.responseCode; con.disconnect()
                } catch (e: Exception) { /* réseau coupé : l'appel deviendra « manqué » côté serveur */ }
            }.start()
        }
    }

    override fun onReceive(c: Context, i: Intent) {
        when (i.action) { ANSWER -> answer(c); DECLINE -> decline(c) }
    }
}
