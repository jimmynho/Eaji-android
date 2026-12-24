package org.eaji.app.call

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import org.eaji.app.R
import org.eaji.app.push.EajiMessagingService

/**
 * Appel entrant comme WhatsApp : notification « appel » avec écran plein écran (même verrouillé),
 * sonnerie et vibration continues jusqu'à Répondre / Refuser / raccrochage de l'appelant / 45 s.
 */
class RingingService : Service() {
    companion object {
        const val CH_CALL = "eaji_appels_v1"
        const val RING_FOR_MS = 45_000L
        private const val NOTIF_ID = 4242
        var currentCall: Map<String, String>? = null

        fun start(c: Context, d: Map<String, String>) {
            val i = Intent(c, RingingService::class.java).putExtra("data", HashMap(d))
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        fun stop(c: Context) { c.stopService(Intent(c, RingingService::class.java)); IncomingCallActivity.closeIfOpen() }
        fun stopIfSameCall(c: Context, tag: String?) {
            val cur = currentCall ?: return
            if (tag == null || cur["tag"] == tag) stop(c)
        }
        fun stopAsMissed(c: Context, d: Map<String, String>) {
            val cur = currentCall
            if (cur != null && cur["tag"] != null && cur["tag"] != d["tag"]) return // fin d'un autre appel
            stop(c)
            EajiMessagingService.showNotification(c, d + mapOf("title" to (d["title"] ?: c.getString(R.string.appel_manque))))
        }
    }

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(i: Intent?): IBinder? = null

    @Suppress("UNCHECKED_CAST", "DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val d = (intent?.getSerializableExtra("data") as? HashMap<String, String>) ?: run { stopSelf(); return START_NOT_STICKY }
        currentCall = d
        ensureChannel()
        val n = buildNotification(d)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
        else startForeground(NOTIF_ID, n)
        startRinging()
        openCallScreen()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ stopAsMissed(this, d + mapOf("kind" to "appel_fin", "title" to getString(R.string.appel_manque),
            "body" to "${d["callerName"] ?: "Quelqu'un"} a essayé de t'appeler.")) }, RING_FOR_MS)
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val ch = NotificationChannel(CH_CALL, getString(R.string.canal_appels), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)            // la sonnerie est jouée par le service (en boucle)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(d: Map<String, String>): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val full = PendingIntent.getActivity(this, 1, Intent(this, IncomingCallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION), flags)
        val answer = PendingIntent.getActivity(this, 2, CallActionReceiver.answerIntent(this, d["callId"]), flags)
        val decline = PendingIntent.getBroadcast(this, 3, Intent(this, CallActionReceiver::class.java).setAction(CallActionReceiver.DECLINE), flags)
        val caller = Person.Builder().setName(d["callerName"] ?: d["title"] ?: "Eaji").setImportant(true).build()
        return NotificationCompat.Builder(this, CH_CALL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(d["title"] ?: "📞 Appel entrant")
            .setContentText(d["body"] ?: "")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setGroup("eaji_appel") // jamais rangée avec les autres notifications : Répondre / Refuser restent visibles
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer))
            .build()
    }

    /**
     * Ouvre l'écran d'appel tout de suite, téléphone verrouillé OU déverrouillé.
     * Android ne le permet qu'aux applications autorisées à « s'afficher par-dessus les autres » ;
     * sinon, c'est la notification plein écran (verrouillé) ou le bandeau (déverrouillé) qui prend le relais.
     */
    private fun openCallScreen() {
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) return
        try {
            startActivity(Intent(this, IncomingCallActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION))
        } catch (e: Exception) { /* refusé par le téléphone : la notification d'appel reste */ }
    }

    @Suppress("DEPRECATION")
    private fun startRinging() {
        stopRinging()
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
        vibrator = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
                   else getSystemService(VIBRATOR_SERVICE) as Vibrator
        val pattern = longArrayOf(0, 800, 400, 800, 1200)
        if (Build.VERSION.SDK_INT >= 26) vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0)) else vibrator?.vibrate(pattern, 0)
    }
    private fun stopRinging() { ringtone?.stop(); ringtone = null; vibrator?.cancel() }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        currentCall = null
        NotificationManagerCompat.from(this).cancel(NOTIF_ID)
        super.onDestroy()
    }
}
