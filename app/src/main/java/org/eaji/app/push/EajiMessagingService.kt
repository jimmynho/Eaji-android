package org.eaji.app.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.eaji.app.MainActivity
import org.eaji.app.R
import org.eaji.app.call.RingingService

/**
 * Messages Firebase envoyés par le serveur EAjimmy (priorité haute, « data » uniquement) :
 *   kind=appel      → écran d'appel plein écran + sonnerie continue
 *   kind=appel_fin  → l'appelant a raccroché : la sonnerie s'arrête, « Appel manqué »
 *   autre           → notification normale (message, cadeau, live…)
 */
class EajiMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Tokens.save(this, token)
        MainActivity.current?.let { Tokens.pushToPage(it) }
    }

    override fun onMessageReceived(m: RemoteMessage) {
        val d = m.data
        // Décroché ou refusé sur un autre appareil : on arrête de sonner, sans « appel manqué ».
        if (d["kind"] == "appel_stop") { RingingService.stopIfSameCall(this, d["tag"]); return }
        // Eaji est ouvert à l'écran : la page prévient elle-même (sonnerie, cloche), comme sw.js pour le site.
        val page = MainActivity.current
        if (page != null && MainActivity.visible && d["tag"] != "test") { page.forwardPush(d); return }
        when (d["kind"]) {
            "appel" -> RingingService.start(this, d)
            "appel_fin" -> RingingService.stopAsMissed(this, d)
            else -> showNotification(this, d)
        }
    }

    companion object {
        const val CH_MSG = "eaji_notifs"
        fun ensureChannel(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CH_MSG, c.getString(R.string.canal_notifs), NotificationManager.IMPORTANCE_HIGH))
        }
        fun openIntent(c: Context, link: String?, req: Int): PendingIntent =
            PendingIntent.getActivity(c, req, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("go", link ?: ""), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        fun showNotification(c: Context, d: Map<String, String>) {
            ensureChannel(c)
            val tag = d["tag"] ?: d["kind"] ?: "eaji"
            val n = NotificationCompat.Builder(c, CH_MSG)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(d["title"] ?: "Eaji")
                .setContentText(d["body"] ?: "")
                .setStyle(NotificationCompat.BigTextStyle().bigText(d["body"] ?: ""))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openIntent(c, d["link"], tag.hashCode()))
                .build()
            try { NotificationManagerCompat.from(c).notify(tag, 1, n) } catch (e: SecurityException) { /* notifications refusées */ }
        }
    }
}
