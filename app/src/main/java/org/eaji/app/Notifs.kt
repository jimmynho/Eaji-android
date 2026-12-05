package org.eaji.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Canaux de notification et notifications « ordinaires » (messages, abonnés, lives…). */
object Notifs {
    const val CH_GENERAL = "eaji_general"
    const val CH_MESSAGES = "eaji_messages"
    const val CH_CALLS = "eaji_calls_v1"
    const val CH_MISSED = "eaji_missed"

    fun createChannels(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_GENERAL, ctx.getString(R.string.channel_general), NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_MESSAGES, ctx.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(true); vibrationPattern = longArrayOf(0, 200, 100, 200)
        })
        // Appels : la sonnerie est jouée par CallRingService (en boucle) ; le canal lui-même reste muet.
        nm.createNotificationChannel(NotificationChannel(CH_CALLS, ctx.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null); enableVibration(false)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_MISSED, ctx.getString(R.string.channel_missed), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        })
    }

    fun canPost(ctx: Context): Boolean = NotificationManagerCompat.from(ctx).areNotificationsEnabled()

    /** Ouvre Eaji sur le bon écran (même lien que les notifications du site : « dm:… », « live:… »…). */
    fun openIntent(ctx: Context, link: String, requestCode: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(MainActivity.HOME + if (link.isNotEmpty()) "?go=" + Uri.encode(link) else "")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun show(ctx: Context, data: Map<String, String>) {
        if (!canPost(ctx)) return
        val tag = data["tag"].orEmpty().ifEmpty { data["kind"].orEmpty().ifEmpty { "eaji" } }
        val link = data["link"].orEmpty()
        val channel = if (data["kind"] == "message") CH_MESSAGES else CH_GENERAL
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notif)
            .setColor(ContextCompat.getColor(ctx, R.color.eaji_blue))
            .setContentTitle(data["title"].orEmpty().ifEmpty { "Eaji" })
            .setContentText(data["body"].orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(data["body"].orEmpty()))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setWhen(data["at"]?.toLongOrNull() ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setContentIntent(openIntent(ctx, link, tag.hashCode()))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(tag, 1, n) } catch (_: SecurityException) {}
    }

    /** « Appel manqué » (l'appelant a raccroché, ou personne n'a répondu en 45 s). */
    fun missedCall(ctx: Context, callId: String, callerName: String, link: String) {
        if (!canPost(ctx)) return
        val who = callerName.ifEmpty { ctx.getString(R.string.someone) }
        val n = NotificationCompat.Builder(ctx, CH_MISSED)
            .setSmallIcon(R.drawable.ic_notif)
            .setColor(ContextCompat.getColor(ctx, R.color.eaji_red))
            .setContentTitle(ctx.getString(R.string.missed_title))
            .setContentText(ctx.getString(R.string.missed_body, who))
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setAutoCancel(true)
            .setContentIntent(openIntent(ctx, link, ("missed$callId").hashCode()))
            .build()
        try { NotificationManagerCompat.from(ctx).notify("call:$callId", 2, n) } catch (_: SecurityException) {}
    }
}
