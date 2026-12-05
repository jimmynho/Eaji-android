package org.eaji.app

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import androidx.core.app.NotificationManagerCompat
import org.eaji.app.push.Tokens

/** Ce que la page eaji.org peut demander à l'application (window.EajiNative). Rien de secret ici. */
class NativeBridge(private val a: MainActivity) {
    @JavascriptInterface fun isNative(): Boolean = true
    @JavascriptInterface fun platform(): String = "android"
    @JavascriptInterface fun version(): String = BuildConfigCompat.versionName(a)
    /** Jeton Firebase de ce téléphone : la page l'envoie au serveur (/api/push/fcm-register) une fois connecté. */
    @JavascriptInterface fun fcmToken(): String = Tokens.get(a) ?: ""
    /** Les notifications d'Eaji sont-elles autorisées dans les réglages du téléphone ? */
    @JavascriptInterface fun notificationsEnabled(): Boolean = NotificationManagerCompat.from(a).areNotificationsEnabled()
    /** Appel terminé : Eaji ne reste pas affiché par-dessus l'écran verrouillé. */
    @JavascriptInterface fun callEnded() { a.runOnUiThread { a.leaveLockedCallMode() } }
    /** L'appel est-il affiché par-dessus l'écran verrouillé en ce moment ? */
    @JavascriptInterface fun isLockedCall(): Boolean = a.lockedCall
    /** « Trouver mes contacts » : lit le carnet (après explication + autorisation), résultat → événement « eaji-contacts ». */
    @JavascriptInterface fun readContacts() { a.runOnUiThread { a.requestContacts() } }
    /** Ouvre Réglages → Applications → Eaji → Notifications (bouton « Activer » de la page). */
    @JavascriptInterface fun openNotificationSettings() {
        a.runOnUiThread {
            val i = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName)
                    else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + a.packageName))
            try { a.startActivity(i) } catch (e: Exception) { }
        }
    }
}
