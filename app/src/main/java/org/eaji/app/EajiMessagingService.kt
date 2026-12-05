package org.eaji.app

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Messages Firebase envoyés par le serveur Eaji (fcm-routes.js), même application fermée.
 * Données reçues : kind, title, body, link, tag, at (+ callId, callKind, callerName, ticket, api pour un appel).
 */
class EajiMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        Prefs.setFcmToken(this, token)
        MainActivity.onFcmToken(token) // la page eaji.org l'envoie au serveur si elle est ouverte
    }

    override fun onMessageReceived(msg: RemoteMessage) {
        val d = msg.data
        if (d.isEmpty()) return
        when (d["kind"]) {
            "appel" -> {
                // Eaji est à l'écran : la page sonne elle-même (comme sur le site).
                if (MainActivity.isVisible && MainActivity.forwardPush(d)) return
                CallRingService.ring(applicationContext, d)
            }
            // L'appelant a raccroché avant qu'on réponde.
            "appel_fin" -> {
                MainActivity.forwardPush(d)
                val ringing = CallRingService.current?.id == d["callId"]
                CallRingService.stop(applicationContext, d["callId"], missed = ringing)
                if (!ringing && !MainActivity.isVisible) {
                    Notifs.missedCall(applicationContext, d["callId"].orEmpty(), d["callerName"].orEmpty(), d["link"].orEmpty())
                }
            }
            // Décroché ou refusé sur un autre appareil : on arrête de sonner, sans « appel manqué ».
            "appel_stop" -> {
                MainActivity.forwardPush(d)
                CallRingService.stop(applicationContext, d["callId"], missed = false)
            }
            else -> {
                // Eaji est à l'écran : la page met à jour la cloche (pas de notification système),
                // sauf la notification de test, toujours affichée (comme sw.js).
                if (MainActivity.isVisible && d["tag"] != "test" && MainActivity.forwardPush(d)) return
                Notifs.show(applicationContext, d)
            }
        }
    }
}
