package org.eaji.app

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Appel entrant, comme WhatsApp : écran d'appel plein écran (même verrouillé), sonnerie et vibration
 * en continu, boutons Répondre / Refuser. S'arrête quand on répond, refuse, quand l'appelant raccroche
 * (« Appel manqué ») ou au bout de 45 secondes sans réponse.
 */
class CallRingService : Service() {

    data class Call(
        val id: String, val kind: String, val callerName: String,
        val link: String, val ticket: String, val api: String,
    ) {
        val isVideo get() = kind == "video"
    }

    companion object {
        private const val ACTION_RING = "org.eaji.app.RING"
        private const val ACTION_STOP = "org.eaji.app.STOP_RING"
        private const val NOTIF_ID = 4242
        private const val RING_FOR_MS = 45_000L

        @Volatile var current: Call? = null
            private set
        private var running: java.lang.ref.WeakReference<CallRingService>? = null

        /**
         * Android 17 limite le son des applications en arrière-plan : si la sonnerie n'a pas pu démarrer,
         * l'écran d'appel (visible, donc autorisé) la relance.
         */
        fun ensureRinging() {
            val s = running?.get() ?: return
            if (current != null && s.player == null) s.startRinging()
        }

        fun ring(ctx: Context, d: Map<String, String>) {
            val call = Call(
                id = d["callId"].orEmpty(), kind = d["callKind"].orEmpty().ifEmpty { "audio" },
                callerName = d["callerName"].orEmpty(), link = d["link"].orEmpty(),
                ticket = d["ticket"].orEmpty(), api = d["api"].orEmpty().ifEmpty { "https://api.eaji.org" },
            )
            if (call.id.isEmpty()) return
            current = call
            val i = Intent(ctx, CallRingService::class.java).setAction(ACTION_RING)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                // Android a refusé le service (rare) : on affiche au moins l'écran d'appel et la notification.
                NotificationManagerCompat.from(ctx).let { nm ->
                    try { nm.notify(NOTIF_ID, buildNotification(ctx, call)) } catch (_: SecurityException) {}
                }
            }
        }

        /** Arrête la sonnerie. [missed] = afficher « Appel manqué ». Ne fait rien si c'est un autre appel. */
        fun stop(ctx: Context, callId: String?, missed: Boolean) {
            val c = current ?: return
            if (callId != null && callId.isNotEmpty() && callId != c.id) return
            current = null
            NotificationManagerCompat.from(ctx).cancel(NOTIF_ID)
            if (missed) Notifs.missedCall(ctx, c.id, c.callerName, c.link)
            ctx.stopService(Intent(ctx, CallRingService::class.java))
            IncomingCallActivity.closeIfShowing(c.id)
        }

        fun answerActivityIntent(ctx: Context, c: Call): Intent =
            Intent(ctx, MainActivity::class.java).apply {
                action = MainActivity.ACTION_ANSWER
                putExtra(MainActivity.EXTRA_CALL_ID, c.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }

        fun answerIntent(ctx: Context, c: Call): PendingIntent {
            val i = answerActivityIntent(ctx, c)
            return PendingIntent.getActivity(ctx, ("ans" + c.id).hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun declineIntent(ctx: Context, c: Call): PendingIntent {
            val i = Intent(ctx, CallActionReceiver::class.java).apply {
                action = CallActionReceiver.ACTION_DECLINE
                putExtra(MainActivity.EXTRA_CALL_ID, c.id)
            }
            return PendingIntent.getBroadcast(ctx, ("dec" + c.id).hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun buildNotification(ctx: Context, c: Call): Notification {
            val full = Intent(ctx, IncomingCallActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_CALL_ID, c.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            }
            val fullPi = PendingIntent.getActivity(ctx, ("full" + c.id).hashCode(), full,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val caller = Person.Builder().setName(c.callerName.ifEmpty { ctx.getString(R.string.someone) }).setImportant(true).build()
            return NotificationCompat.Builder(ctx, Notifs.CH_CALLS)
                .setSmallIcon(R.drawable.ic_notif)
                .setColor(ContextCompat.getColor(ctx, R.color.eaji_green))
                .setContentTitle(caller.name)
                .setContentText(ctx.getString(if (c.isVideo) R.string.incoming_video else R.string.incoming_audio))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setFullScreenIntent(fullPi, true)
                .setContentIntent(fullPi)
                .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, declineIntent(ctx, c), answerIntent(ctx, c))
                    .setIsVideo(c.isVideo))
                .build()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val timeout = Runnable { stop(this, null, missed = true) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = current
        if (intent?.action != ACTION_RING || c == null) { stopSelf(); return START_NOT_STICKY }
        running = java.lang.ref.WeakReference(this)
        val n = buildNotification(this, c)
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, n,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0)
        } catch (e: Exception) {
            try { NotificationManagerCompat.from(this).notify(NOTIF_ID, n) } catch (_: SecurityException) {}
        }
        startRinging()
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, RING_FOR_MS)
        return START_NOT_STICKY
    }

    private fun startRinging() {
        stopRinging()
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        val mode = am.ringerMode
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            try {
                val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                player = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    setDataSource(this@CallRingService, uri)
                    isLooping = true
                    prepare()
                    start()
                }
            } catch (_: Exception) { player = null }
        }
        if (mode != AudioManager.RINGER_MODE_SILENT) {
            vibrator = findVibrator()
            try { vibrateLoop(longArrayOf(0, 800, 400, 800, 1200)) } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun findVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            (getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else getSystemService(VIBRATOR_SERVICE) as Vibrator

    @Suppress("DEPRECATION")
    private fun vibrateLoop(pattern: LongArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
        else vibrator?.vibrate(pattern, 0)
    }

    private fun stopRinging() {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        try { vibrator?.cancel() } catch (_: Exception) {}
        vibrator = null
    }

    override fun onDestroy() {
        if (running?.get() === this) running = null
        handler.removeCallbacks(timeout)
        stopRinging()
        super.onDestroy()
    }
}
