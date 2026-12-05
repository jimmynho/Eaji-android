package org.eaji.app

import android.content.Context

/** Petites informations gardées sur le téléphone (jamais de mot de passe). */
object Prefs {
    private const val FILE = "eaji"
    private const val FCM_TOKEN = "fcm_token"

    fun fcmToken(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(FCM_TOKEN, "") ?: ""

    fun setFcmToken(ctx: Context, token: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(FCM_TOKEN, token).apply()
    }
}
