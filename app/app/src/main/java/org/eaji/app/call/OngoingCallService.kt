package org.eaji.app.call

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.eaji.app.MainActivity
import org.eaji.app.R

/**
 * Pendant une communication : la notification « En communication » garde le micro et la connexion ouverts quand Eaji passe en
 * arrière-plan (autre application, écran éteint). Sans elle, Android coupait le micro puis arrêtait la page au bout de quelques
 * secondes : l'appel se coupait. Elle permet aussi de raccrocher et de revenir à l'appel.
 */
class OngoingCallService : Service() {
    companion object {
        private const val CHANNEL = "eaji_appel_en_cours"
        private const val NOTIF_ID = 4243
        private const val MAX_MS = 6 * 60 * 60 * 1000L
        @Volatile var running = false; private set

        /** À appeler quand Eaji est affiché : c'est la condition d'Android pour garder le micro ensuite. */
        fun start(c: Context, name: String): Boolean = try {
            c.startService(Intent(c, OngoingCallService::class.java).putExtra("name", name)); true
        } catch (e: Exception) { false }
        fun stop(c: Context) { c.stopService(Intent(c, OngoingCallService::class.java)) }
    }

    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var since = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (since == 0L) since = System.currentTimeMillis()
        try {
            val n = notification(i?.getStringExtra("name") ?: "Eaji")
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTIF_ID, n)
        } catch (e: Exception) { stopSelf(); return START_NOT_STICKY } // micro refusé : l'appel continue tant qu'Eaji est affiché
        running = true
        keepAwake()
        return START_NOT_STICKY
    }

    private fun notification(name: String): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, getString(R.string.canal_en_cours), NotificationManager.IMPORTANCE_DEFAULT)
            ch.setSound(null, null); ch.enableVibration(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 11, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val hang = PendingIntent.getBroadcast(this, 12, Intent(this, CallActionReceiver::class.java).setAction(CallActionReceiver.HANGUP), flags)
        val person = Person.Builder().setName(name).setImportant(true).build()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(name)
            .setContentText(getString(R.string.en_communication))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true).setSilent(true).setGroup("eaji_appel")
            .setWhen(since).setShowWhen(true).setUsesChronometer(true)
            .setContentIntent(open)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person, hang))
            .build()
    }

    /** Écran éteint : le processeur et le Wi-Fi ne s'endorment pas pendant l'appel. */
    @Suppress("DEPRECATION")
    private fun keepAwake() {
        try {
            if (wake == null) wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eaji:appel").apply { setReferenceCounted(false) }
            wake?.acquire(MAX_MS)
            if (wifi == null) wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "eaji:appel").apply { setReferenceCounted(false) }
            wifi?.acquire()
        } catch (e: Exception) { /* l'appel continue */ }
    }

    /** Eaji retiré des applications récentes : l'appel est fini. */
    override fun onTaskRemoved(rootIntent: Intent?) { stopSelf(); super.onTaskRemoved(rootIntent) }

    override fun onDestroy() {
        running = false
        try { if (wake?.isHeld == true) wake?.release(); if (wifi?.isHeld == true) wifi?.release() } catch (e: Exception) { }
        super.onDestroy()
    }
}
