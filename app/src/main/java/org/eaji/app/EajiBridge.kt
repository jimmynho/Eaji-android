package org.eaji.app

import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import java.io.File
import java.io.OutputStream

/**
 * window.EajiNative — ce que la page eaji.org peut demander à l'application.
 * Les 4 premières fonctions sont déjà utilisées par index.html (isNative, notificationsEnabled,
 * fcmToken, openNotificationSettings). Seules les pages eaji.org y ont accès (voir MainActivity).
 */
class EajiBridge(private val activity: MainActivity) {

    @JavascriptInterface fun isNative(): Boolean = true

    @JavascriptInterface fun appVersion(): String = BuildConfig.VERSION_NAME

    @JavascriptInterface fun notificationsEnabled(): Boolean = Notifs.canPost(activity)

    @JavascriptInterface fun fcmToken(): String = Prefs.fcmToken(activity)

    @JavascriptInterface fun openNotificationSettings() { activity.runOnUiThread { activity.askNotifications(fromUser = true) } }

    // ---- Enregistrer un fichier téléchargé par la page (liens « blob: » que la WebView ne sait pas télécharger) ----
    private var out: OutputStream? = null
    private var outName = ""

    @JavascriptInterface fun saveStart(name: String, mime: String): Boolean {
        saveAbort()
        outName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "Eaji" }
        return try {
            out = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, outName)
                    put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Eaji")
                }
                val uri = activity.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
                uri?.let { activity.contentResolver.openOutputStream(it) }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Eaji").apply { mkdirs() }
                File(dir, outName).outputStream()
            }
            out != null
        } catch (e: Exception) { out = null; false }
    }

    @JavascriptInterface fun saveChunk(base64: String): Boolean =
        try { out?.write(Base64.decode(base64, Base64.DEFAULT)); out != null } catch (e: Exception) { saveAbort(); false }

    @JavascriptInterface fun saveEnd(): Boolean {
        val ok = try { out?.close(); out != null } catch (e: Exception) { false }
        out = null
        return ok
    }

    private fun saveAbort() { try { out?.close() } catch (_: Exception) {}; out = null }
}
