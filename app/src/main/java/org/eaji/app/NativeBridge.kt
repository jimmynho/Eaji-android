package org.eaji.app

import android.webkit.JavascriptInterface
import org.eaji.app.push.Tokens

/** Ce que la page eaji.org peut demander à l'application (window.EajiNative). Rien de secret ici. */
class NativeBridge(private val a: MainActivity) {
    @JavascriptInterface fun isNative(): Boolean = true
    @JavascriptInterface fun platform(): String = "android"
    @JavascriptInterface fun version(): String = BuildConfigCompat.versionName(a)
    /** Jeton Firebase de ce téléphone : la page l'envoie au serveur (/api/push/fcm-register) une fois connecté. */
    @JavascriptInterface fun fcmToken(): String = Tokens.get(a) ?: ""
}
