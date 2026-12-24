package org.eaji.app.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.eaji.app.MainActivity
import org.eaji.app.push.EajiMessagingService
import java.net.HttpURLConnection
import java.net.URL

/** Boutons Répondre / Refuser (notification ou écran d'appel) et Raccrocher (notification « En communication »). */
class CallActionReceiver : BroadcastReceiver() {
    companion object {
        const val ANSWER = "org.eaji.app.ANSWER"; const val DECLINE = "org.eaji.app.DECLINE"; const val HANGUP = "org.eaji.app.HANGUP"

        /** Ouvre Eaji en mode « appel décroché » : par-dessus l'écran verrouillé, la page décroche toute seule. */
        fun answerIntent(c: Context, callId: String?): Intent = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("go", "answer:" + (callId ?: ""))
            .putExtra("answerCall", true)

        fun answer(c: Context) {
            val d = RingingService.currentCall
            RingingService.stop(c)
            c.startActivity(answerIntent(c, d?.get("callId")))
        }

        fun decline(c: Context) {
            val d = RingingService.currentCall
            RingingService.stop(c)
            refuse(d?.get("callId"), d?.get("ticket"), d?.get("api"))
        }

        private fun refuse(callId: String?, ticket: String?, server: String?) {
            val api = server ?: "https://api.eaji.org"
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
        when (i.action) {
            ANSWER -> answer(c)
            // Deuxième appel refusé pendant une communication : l'appel en cours continue.
            DECLINE -> if (i.hasExtra("callId")) {
                i.getStringExtra("tag")?.let { EajiMessagingService.dismiss(c, it) }
                refuse(i.getStringExtra("callId"), i.getStringExtra("ticket"), i.getStringExtra("api"))
            } else decline(c)
            // « Raccrocher » sur la notification : la page termine l'appel (et prévient l'autre personne).
            HANGUP -> { val page = MainActivity.current; if (page != null) page.sendEvent("eaji-call-action", "\"raccrocher\"") else OngoingCallService.stop(c) }
        }
    }
}
