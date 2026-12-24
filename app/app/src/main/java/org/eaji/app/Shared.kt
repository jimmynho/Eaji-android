package org.eaji.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebResourceResponse
import androidx.core.content.IntentCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream

/**
 * « Partager » → Eaji depuis la Galerie, TikTok, WhatsApp… : la photo, la vidéo, le son, le PDF, le texte ou le lien arrive dans
 * « Publier ». La page lit le fichier à l'adresse interne /_partage/0 : il ne quitte pas le téléphone avant d'être publié.
 */
object Shared {
    private class Item(val uri: Uri, val name: String, val type: String, val size: Long)
    @Volatile private var items: List<Item> = emptyList()
    @Volatile private var text: String = ""

    /** Garde ce qui vient d'être partagé vers Eaji. Renvoie false si l'ouverture n'est pas un partage. */
    fun take(c: Context, i: Intent?): Boolean {
        if (i == null) return false
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> return false
        }
        // Seulement un contenu confié par une autre application ; jamais une adresse de fichier (elle pourrait viser les fichiers d'Eaji).
        items = uris.filter { it.scheme == "content" && it.authority?.startsWith(c.packageName) != true }.take(10).map { describe(c, it, i.type) }
        text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT)).distinct().joinToString(" ").trim().take(2000)
        return items.isNotEmpty() || text.isNotEmpty()
    }

    private fun describe(c: Context, uri: Uri, fallback: String?): Item {
        var name = ""; var size = 0L
        try {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q ->
                if (q.moveToFirst()) { name = q.getString(0) ?: ""; size = if (q.isNull(1)) 0L else q.getLong(1) }
            }
        } catch (e: Exception) { /* nom inconnu */ }
        val type = try { c.contentResolver.getType(uri) } catch (e: Exception) { null }
        return Item(uri, name.ifBlank { "fichier" }, type ?: fallback?.takeIf { !it.contains('*') } ?: "application/octet-stream", size)
    }

    /** Ce que la page reçoit : noms et types des fichiers, texte ou lien. « null » s'il n'y a rien. */
    fun json(): String {
        if (items.isEmpty() && text.isEmpty()) return "null"
        val files = JSONArray(); items.forEach { files.put(JSONObject().put("name", it.name).put("type", it.type).put("size", it.size)) }
        return JSONObject().put("files", files).put("text", text).toString()
    }
    fun clear() { items = emptyList(); text = "" }

    /** Réponse à https://eaji.org/_partage/<numéro> : le contenu du fichier partagé (null pour toutes les autres adresses). */
    fun response(c: Context, url: Uri): WebResourceResponse? {
        if ((url.host != "eaji.org" && url.host != "www.eaji.org") || url.path?.startsWith("/_partage/") != true) return null
        val item = items.getOrNull(url.lastPathSegment?.toIntOrNull() ?: -1)
        val stream = try { item?.let { c.contentResolver.openInputStream(it.uri) } } catch (e: Exception) { null }
        if (item == null || stream == null) return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))
        return WebResourceResponse(item.type, null, 200, "OK", mapOf("Cache-Control" to "no-store"), stream)
    }
}
