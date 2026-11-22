package org.eaji.app.push

import android.content.Context
import com.google.firebase.messaging.FirebaseMessaging
import org.eaji.app.MainActivity
import org.json.JSONObject

/** Garde le jeton Firebase du téléphone et le transmet à la page (événement « eaji-fcm-token »). */
object Tokens {
    private const val PREFS = "eaji"; private const val KEY = "fcm_token"
    fun get(c: Context): String? = c.getSharedPreferences(PREFS, 0).getString(KEY, null)
    fun save(c: Context, t: String) { c.getSharedPreferences(PREFS, 0).edit().putString(KEY, t).apply() }

    fun pushToPage(a: MainActivity) {
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                save(a, t)
                a.runOnUiThread {
                    a.web.evaluateJavascript("window.dispatchEvent(new CustomEvent('eaji-fcm-token',{detail:${JSONObject.quote(t)}}))", null)
                }
            }
        } catch (e: Exception) { /* Firebase pas encore configuré (google-services.json absent) */ }
    }
}
