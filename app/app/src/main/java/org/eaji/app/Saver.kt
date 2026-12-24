package org.eaji.app

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Enregistrer dans le téléphone. Avant, « Télécharger » ne laissait rien : une page affichée dans une application ne peut pas
 * enregistrer un fichier toute seule. Les vidéos et les photos vont dans la Galerie (album « Eaji »), la musique dans « Musique »,
 * les autres fichiers dans « Téléchargements ». La page est prévenue à la fin (événement « eaji-saved »).
 */
class Saver(private val a: MainActivity) {
    private enum class Place(val dir: String, val where: String) {
        VIDEO(Environment.DIRECTORY_MOVIES, "galerie"), IMAGE(Environment.DIRECTORY_PICTURES, "galerie"),
        AUDIO(Environment.DIRECTORY_MUSIC, "musique"), OTHER(Environment.DIRECTORY_DOWNLOADS, "telechargements")
    }
    private val waiting = ConcurrentHashMap<Long, Place>()
    private val parts = ConcurrentHashMap<String, File>()

    private val finished = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
            val place = waiting.remove(id) ?: return
            var ok = false
            try {
                manager().query(DownloadManager.Query().setFilterById(id))?.use { q ->
                    if (q.moveToFirst()) ok = q.getInt(q.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
                }
            } catch (e: Exception) { ok = false }
            tell(ok, place)
        }
    }

    fun start() = ContextCompat.registerReceiver(a, finished, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED)
    fun stop() { try { a.unregisterReceiver(finished) } catch (e: Exception) { /* pas démarré */ } }

    private fun manager() = a.getSystemService(DownloadManager::class.java)
    private fun tell(ok: Boolean, place: Place) = a.sendEvent("eaji-saved", JSONObject().put("ok", ok).put("where", place.where).toString())

    /** Fichier sur Internet : le téléphone le télécharge lui-même (notification, reprise si le réseau est coupé). */
    fun save(url: String, name: String): Boolean {
        val u = Uri.parse(url)
        if (u.scheme != "https" || u.host.isNullOrBlank()) return false
        val file = cleanName(name); val mime = mimeOf(file); val place = placeOf(mime)
        a.withStorage { allowed ->
            // Certains téléphones refusent le dossier de la Galerie : le fichier va alors dans « Téléchargements ».
            if (!allowed || !(enqueue(u, file, mime, place) || (place != Place.OTHER && enqueue(u, file, mime, Place.OTHER)))) tell(false, place)
        }
        return true
    }

    private fun enqueue(u: Uri, file: String, mime: String, place: Place): Boolean = try {
        val r = DownloadManager.Request(u).setTitle(file).setDescription("Eaji").setMimeType(mime)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(place.dir, "Eaji/$file")
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT < 29) r.allowScanningByMediaScanner() // visible tout de suite dans la Galerie
        waiting[manager().enqueue(r)] = place
        true
    } catch (e: Exception) { false }

    /** Fichier fabriqué par la page (montage, code QR…) : reçu par morceaux, puis rangé. */
    fun chunk(id: String, name: String, mime: String, data: String, last: Boolean): Boolean {
        val key = id.filter { it.isLetterOrDigit() }.take(40).ifEmpty { return false }
        val part = parts.getOrPut(key) { File(a.cacheDir, "enregistrer-$key").apply { delete() } }
        return try {
            FileOutputStream(part, true).use { it.write(Base64.decode(data, Base64.DEFAULT)) }
            if (last) {
                parts.remove(key)
                val type = mime.substringBefore(';').ifBlank { mimeOf(name) }
                val file = cleanName(name).let { n -> if (n.contains('.')) n else MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { "$n.$it" } ?: n }
                val place = placeOf(type)
                a.withStorage { allowed -> Thread { val ok = allowed && store(part, file, type, place); part.delete(); tell(ok, place) }.start() }
            }
            true
        } catch (e: Exception) { parts.remove(key); part.delete(); false }
    }

    private fun store(part: File, file: String, mime: String, place: Place): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) {
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val into = when (place) {
                Place.VIDEO -> MediaStore.Video.Media.getContentUri(volume)
                Place.IMAGE -> MediaStore.Images.Media.getContentUri(volume)
                Place.AUDIO -> MediaStore.Audio.Media.getContentUri(volume)
                Place.OTHER -> MediaStore.Downloads.getContentUri(volume)
            }
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${place.dir}/Eaji"); put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = a.contentResolver.insert(into, v)!!
            a.contentResolver.openOutputStream(uri)!!.use { out -> part.inputStream().use { it.copyTo(out) } }
            a.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(place.dir), "Eaji").apply { mkdirs() }
            val target = File(dir, file)
            part.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(a, arrayOf(target.absolutePath), arrayOf(mime), null)
        }
        true
    } catch (e: Exception) { false }

    private fun cleanName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), "_").trim().trimStart('.').ifBlank { "eaji" }.let { n ->
            if (n.length <= 100) n else n.take(90) + n.substringAfterLast('.', "").let { if (it.length in 1..5) ".$it" else "" }
        }
    private fun mimeOf(file: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
    private fun placeOf(mime: String): Place = when {
        mime.startsWith("video/") -> Place.VIDEO
        mime.startsWith("image/") -> Place.IMAGE
        mime.startsWith("audio/") -> Place.AUDIO
        else -> Place.OTHER
    }
}
