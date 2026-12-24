package org.eaji.app.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.eaji.app.MainActivity
import org.eaji.app.R
import org.eaji.app.call.CallActionReceiver
import org.eaji.app.call.OngoingCallService
import org.eaji.app.call.RingingService

/**
 * Messages Firebase envoyés par le serveur EAjimmy (priorité haute, « data » uniquement) :
 *   kind=appel      → écran d'appel plein écran + sonnerie continue
 *   kind=appel_fin  → l'appelant a raccroché : la sonnerie s'arrête, « Appel manqué » (Rappeler, Message)
 *   kind=message    → conversation avec « Répondre » et « Marquer comme lu », directement dans la notification
 *   autre           → notification normale (cadeau, live…)
 */
class EajiMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Tokens.save(this, token)
        MainActivity.current?.let { Tokens.pushToPage(it) }
    }

    override fun onMessageReceived(m: RemoteMessage) {
        val d = m.data
        // Décroché ou refusé sur un autre appareil : on arrête de sonner, sans « appel manqué ».
        if (d["kind"] == "appel_stop") { RingingService.stopIfSameCall(this, d["tag"]); d["tag"]?.let { dismiss(this, it) }; return }
        val page = MainActivity.current
        // Déjà en communication : un deuxième appel ne coupe pas le premier et ne sonne pas par-dessus.
        // La page propose de l'ajouter à l'appel ; Eaji en arrière-plan, une notification le propose aussi.
        if (OngoingCallService.running && page != null && (d["kind"] == "appel" || d["kind"] == "appel_fin")) {
            page.forwardPush(d)
            if (d["kind"] == "appel_fin") { d["tag"]?.let { dismiss(this, it) }; showNotification(this, d) }
            else if (!MainActivity.visible) showSecondCall(this, d)
            return
        }
        // Eaji est ouvert à l'écran : la page prévient elle-même (sonnerie, cloche), comme sw.js pour le site.
        if (page != null && MainActivity.visible && d["tag"] != "test") { page.forwardPush(d); return }
        when (d["kind"]) {
            "appel" -> RingingService.start(this, d)
            "appel_fin" -> RingingService.stopAsMissed(this, d)
            else -> showNotification(this, d)
        }
    }

    companion object {
        const val CH_MSG = "eaji_notifs"
        private const val ID = 1

        fun ensureChannel(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            c.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CH_MSG, c.getString(R.string.canal_notifs), NotificationManager.IMPORTANCE_HIGH))
        }
        fun openIntent(c: Context, link: String?, req: Int): PendingIntent =
            PendingIntent.getActivity(c, req, Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("go", link ?: ""), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun post(c: Context, tag: String, n: Notification) {
            try { NotificationManagerCompat.from(c).notify(tag, ID, n) } catch (e: SecurityException) { /* notifications refusées */ }
        }
        fun dismiss(c: Context, tag: String) = NotificationManagerCompat.from(c).cancel(tag, ID)

        fun showNotification(c: Context, d: Map<String, String>) {
            ensureChannel(c)
            val tag = d["tag"] ?: d["kind"] ?: "eaji"
            val ticket = d["replyTicket"]
            if (d["kind"] == "message" && ticket != null) { showMessage(c, d, tag, ticket); return }
            val n = NotificationCompat.Builder(c, CH_MSG)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(d["title"] ?: "Eaji")
                .setContentText(d["body"] ?: "")
                .setStyle(NotificationCompat.BigTextStyle().bigText(d["body"] ?: ""))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openIntent(c, d["link"], tag.hashCode()))
            // Appel manqué : rappeler, ou répondre par un message, sans chercher la personne dans Eaji.
            val caller = d["link"]?.takeIf { it.startsWith("dm:") }?.removePrefix("dm:")
            if (d["kind"] == "appel_fin" && caller != null) {
                n.setCategory("missed_call").setGroup(tag)
                n.addAction(0, c.getString(R.string.rappeler), openIntent(c, "rappel:$caller", "rappel$tag".hashCode()))
                if (ticket != null) n.addAction(replyAction(c, d, tag, ticket, c.getString(R.string.message)))
            }
            post(c, tag, n.build())
        }

        // ===== Messages : conversation dans la notification =====
        private fun actionIntent(c: Context, action: String, src: Map<String, String?>, mutable: Boolean): PendingIntent {
            val i = Intent(c, ReplyReceiver::class.java).setAction(action)
            src.forEach { (k, v) -> if (v != null) i.putExtra(k, v) }
            val kind = if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else if (mutable) 0 else PendingIntent.FLAG_IMMUTABLE
            return PendingIntent.getBroadcast(c, (action + src["tag"]).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or kind)
        }
        private fun extras(d: Map<String, String?>, tag: String, ticket: String) =
            mapOf("ticket" to ticket, "tag" to tag, "api" to d["api"], "title" to d["title"], "link" to d["link"])

        private fun replyAction(c: Context, d: Map<String, String?>, tag: String, ticket: String, label: String): NotificationCompat.Action =
            NotificationCompat.Action.Builder(0, label, actionIntent(c, ReplyReceiver.REPLY, extras(d, tag, ticket), true))
                .addRemoteInput(RemoteInput.Builder(ReplyReceiver.KEY_TEXT).setLabel(c.getString(R.string.ecris_reponse)).build())
                .setAllowGeneratedReplies(true)
                .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                .setShowsUserInterface(false)
                .build()

        private fun shown(c: Context, tag: String): Notification? = try {
            c.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.tag == tag && it.id == ID }?.notification
        } catch (e: Exception) { null }

        /** La conversation déjà affichée (les messages précédents restent visibles), sinon une nouvelle. */
        private fun conversation(c: Context, tag: String): NotificationCompat.MessagingStyle =
            shown(c, tag)?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
                ?: NotificationCompat.MessagingStyle(Person.Builder().setName(c.getString(R.string.moi)).build())

        private fun messageBuilder(c: Context, d: Map<String, String?>, tag: String, ticket: String, style: NotificationCompat.MessagingStyle): NotificationCompat.Builder =
            NotificationCompat.Builder(c, CH_MSG)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setGroup(tag) // chaque conversation reste séparée : « Répondre » est visible sans ouvrir un paquet de notifications
                .setContentIntent(openIntent(c, d["link"], tag.hashCode()))
                .addAction(replyAction(c, d, tag, ticket, c.getString(R.string.repondre)))
                .addAction(NotificationCompat.Action.Builder(0, c.getString(R.string.marquer_lu), actionIntent(c, ReplyReceiver.READ, extras(d, tag, ticket), false))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build())

        private fun showMessage(c: Context, d: Map<String, String>, tag: String, ticket: String) {
            val style = conversation(c, tag)
            val from = Person.Builder().setName(d["title"] ?: "Eaji").setKey(d["link"]).setImportant(true).build()
            style.addMessage(d["body"] ?: "", d["at"]?.toLongOrNull() ?: System.currentTimeMillis(), from)
            post(c, tag, messageBuilder(c, d, tag, ticket, style).build())
        }

        private fun sourceOf(i: Intent): Map<String, String?> =
            listOf("ticket", "tag", "api", "title", "link").associateWith { i.getStringExtra(it) }

        /** Ma réponse apparaît dans la conversation (« Envoi… » puis « Envoyé »), sans refaire sonner le téléphone. */
        fun showMine(c: Context, tag: String, text: String?, state: String, i: Intent) {
            val d = sourceOf(i); val ticket = d["ticket"] ?: return
            if (text == null && shown(c, tag) == null) return // notification déjà retirée
            val style = conversation(c, tag)
            if (text != null) style.addMessage(text, System.currentTimeMillis(), null as Person?)
            post(c, tag, messageBuilder(c, d, tag, ticket, style).setSubText(state).setOnlyAlertOnce(true).setSilent(true).build())
        }

        /** Pas envoyé : le texte n'est pas perdu (« Réessayer »), ou Eaji doit être ouvert (code secret, compte bloqué, connexion expirée). */
        fun showFailed(c: Context, tag: String, text: String, why: String, i: Intent, retry: Boolean) {
            val d = sourceOf(i); val ticket = d["ticket"] ?: return
            val n = NotificationCompat.Builder(c, CH_MSG)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(why)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true).setGroup(tag)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openIntent(c, d["link"], tag.hashCode()))
            if (retry) n.addAction(0, c.getString(R.string.reessayer), actionIntent(c, ReplyReceiver.RETRY, extras(d, tag, ticket) + ("text" to text), false))
            post(c, tag, n.build())
        }

        // ===== Deuxième appel pendant une communication =====
        private fun showSecondCall(c: Context, d: Map<String, String>) {
            ensureChannel(c)
            val tag = d["tag"] ?: return
            val refuse = PendingIntent.getBroadcast(c, "refuser$tag".hashCode(), Intent(c, CallActionReceiver::class.java).setAction(CallActionReceiver.DECLINE)
                .putExtra("callId", d["callId"]).putExtra("ticket", d["ticket"]).putExtra("api", d["api"]).putExtra("tag", tag),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val open = openIntent(c, "answer:" + (d["callId"] ?: ""), "second$tag".hashCode())
            post(c, tag, NotificationCompat.Builder(c, CH_MSG)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(d["callerName"] ?: d["title"] ?: "Eaji")
                .setContentText(c.getString(R.string.appelle_aussi))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setAutoCancel(true).setTimeoutAfter(RingingService.RING_FOR_MS)
                .setContentIntent(open)
                .addAction(0, c.getString(R.string.repondre), open)
                .addAction(0, c.getString(R.string.refuser), refuse)
                .build())
        }
    }
}
