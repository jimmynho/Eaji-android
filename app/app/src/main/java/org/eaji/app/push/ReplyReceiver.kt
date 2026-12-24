package org.eaji.app.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.RemoteInput
import org.eaji.app.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * « Répondre » et « Marquer comme lu » directement sur la notification, sans ouvrir Eaji.
 * Le serveur a mis dans la notification un « ticket » : il ne permet que de répondre à CETTE personne, depuis CE téléphone.
 */
class ReplyReceiver : BroadcastReceiver() {
    companion object {
        const val REPLY = "org.eaji.app.REPLY"; const val READ = "org.eaji.app.READ"; const val RETRY = "org.eaji.app.RETRY"
        const val KEY_TEXT = "reponse"

        /** Envoie au serveur. Renvoie le code de réponse (0 : pas de réseau). */
        private fun post(api: String, path: String, body: JSONObject): Int = try {
            val con = URL("$api/api/native/$path").openConnection() as HttpURLConnection
            con.requestMethod = "POST"; con.doOutput = true; con.connectTimeout = 10000; con.readTimeout = 10000
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            con.responseCode.also { con.disconnect() }
        } catch (e: Exception) { 0 }

        /** Le ticket n'est envoyé qu'au serveur d'Eaji. */
        private fun safeApi(api: String?): String {
            val u = Uri.parse(api ?: ""); val h = u.host ?: ""
            return if (u.scheme == "https" && (h == "eaji.org" || h.endsWith(".eaji.org"))) "https://$h" else "https://api.eaji.org"
        }
    }

    override fun onReceive(c: Context, i: Intent) {
        val ticket = i.getStringExtra("ticket") ?: return
        val tag = i.getStringExtra("tag") ?: return
        val api = safeApi(i.getStringExtra("api"))
        val text = if (i.action == RETRY) i.getStringExtra("text")
                   else RemoteInput.getResultsFromIntent(i)?.getCharSequence(KEY_TEXT)?.toString()
        if (i.action == READ) EajiMessagingService.dismiss(c, tag)
        else if (text.isNullOrBlank()) return
        else EajiMessagingService.showMine(c, tag, text.trim(), c.getString(R.string.envoi), i)

        val pending = goAsync()
        Thread {
            try {
                if (i.action == READ) { post(api, "read", JSONObject().put("ticket", ticket)); return@Thread }
                val body = JSONObject().put("ticket", ticket).put("text", text!!.trim())
                var code = post(api, "reply", body)
                if (code == 0) { Thread.sleep(3000); code = post(api, "reply", body) } // réseau faible : deuxième essai
                when (code) {
                    in 200..299 -> EajiMessagingService.showMine(c, tag, null, c.getString(R.string.envoye), i)
                    0, in 500..599 -> EajiMessagingService.showFailed(c, tag, text.trim(), c.getString(R.string.pas_envoye), i, true)
                    else -> EajiMessagingService.showFailed(c, tag, text.trim(), c.getString(R.string.ouvre_pour_repondre), i, false)
                }
            } finally { pending.finish() }
        }.start()
    }
}
