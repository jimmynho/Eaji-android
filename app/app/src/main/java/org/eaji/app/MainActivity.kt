package org.eaji.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Settings
import android.view.WindowManager
import android.webkit.*
import androidx.appcompat.app.AlertDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import org.eaji.app.call.OngoingCallService
import org.eaji.app.call.RingingService
import org.eaji.app.push.Tokens

/**
 * Eaji natif : le site eaji.org dans une WebView (les mises à jour du site restent instantanées).
 * La page sait qu'elle est dans l'application grâce à window.EajiNative (voir NativeBridge).
 */
class MainActivity : AppCompatActivity() {
    companion object {
        const val HOME = "https://eaji.org/"
        var current: MainActivity? = null
        @Volatile var visible = false   // Eaji affiché à l'écran en ce moment
    }

    lateinit var web: WebView
    val bio by lazy { Bio(this) }
    val saver by lazy { Saver(this) }

    /** Prévient la page : window « nom » avec « detail » (JSON). */
    fun sendEvent(name: String, json: String) = runOnUiThread {
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('$name',{detail:$json}))", null)
    }

    // ===== Communication en cours : elle continue en arrière-plan (OngoingCallService) =====
    private var callName: String? = null
    fun callStarted(name: String) { callName = name; if (visible || OngoingCallService.running) OngoingCallService.start(this, name) }
    fun callFinished() { callName = null; OngoingCallService.stop(this); leaveLockedCallMode() }
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingPermission: PermissionRequest? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val cb = fileCallback; fileCallback = null
        cb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
    }
    private val askMedia = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val req = pendingPermission; pendingPermission = null
        if (req == null) return@registerForActivityResult
        val ok = req.resources.filter {
            (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && granted[Manifest.permission.CAMERA] != false) ||
            (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted[Manifest.permission.RECORD_AUDIO] != false)
        }
        if (ok.isEmpty()) req.deny() else req.grant(ok.toTypedArray())
    }
    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askCallSettingsOnce() }
    // Android 9 et moins : autorisation demandée la première fois qu'on enregistre une photo ou une vidéo dans le téléphone.
    private var storageAnswer: ((Boolean) -> Unit)? = null
    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> storageAnswer?.invoke(ok); storageAnswer = null }
    fun withStorage(then: (Boolean) -> Unit) = runOnUiThread {
        if (Build.VERSION.SDK_INT >= 29 || ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) then(true)
        else { storageAnswer?.invoke(false); storageAnswer = then; askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
    }
    private val askContacts = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) sendContacts() else deliverContacts(null)
    }

    // ===== Appel décroché téléphone verrouillé : Eaji s'affiche par-dessus l'écran de verrouillage =====
    @Volatile var lockedCall = false
    private val lockHandler = Handler(Looper.getMainLooper())

    @Suppress("DEPRECATION")
    fun enterLockedCallMode() {
        lockedCall = true
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Sécurité : au plus 3 heures, même si la page ne prévient pas de la fin de l'appel.
        lockHandler.removeCallbacksAndMessages(null)
        lockHandler.postDelayed({ leaveLockedCallMode() }, 3 * 60 * 60 * 1000L)
    }

    /** Fin de l'appel : Eaji redevient une application normale ; si le téléphone est verrouillé, il reste verrouillé. */
    @Suppress("DEPRECATION")
    fun leaveLockedCallMode() {
        if (!lockedCall) return
        lockedCall = false
        lockHandler.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(false); setTurnScreenOn(false) }
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) moveTaskToBack(true)
    }

    /** « Répondre » touché sur l'écran d'appel ou la notification. */
    private fun handleAnswer(i: Intent?) {
        if (i?.getBooleanExtra("answerCall", false) != true) return
        RingingService.stop(this)
        enterLockedCallMode()
    }

    // ===== Réglages nécessaires aux appels (demandés une fois chacun, avec explication, au retour dans Eaji) =====
    // 1. « Afficher par-dessus les autres applications » : l'écran d'appel s'ouvre tout seul, verrouillé ou non.
    // 2. Android 14+ : « Notifications en plein écran ».
    private var callDialogOpen = false
    private fun askCallSettingsOnce() {
        if (callDialogOpen || isFinishing) return
        val prefs = getSharedPreferences("eaji", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this) && !prefs.getBoolean("overlay_asked_v2", false)) {
            prefs.edit().putBoolean("overlay_asked_v2", true).apply()
            callDialogOpen = true
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.overlay_titre))
                .setMessage(getString(R.string.overlay_texte))
                .setPositiveButton(getString(R.string.autoriser)) { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                    catch (e: Exception) { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (e2: Exception) { } }
                }
                .setNegativeButton(getString(R.string.plus_tard), null)
                .setOnDismissListener { callDialogOpen = false }
                .show()
            return
        }
        askFullScreenOnce()
    }

    // Android 14+ : l'écran d'appel plein écran demande une autorisation (une seule fois, avec explication)
    private fun askFullScreenOnce() {
        if (Build.VERSION.SDK_INT < 34) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.canUseFullScreenIntent()) return
        val prefs = getSharedPreferences("eaji", MODE_PRIVATE)
        if (prefs.getBoolean("fsi_asked_v2", false)) return
        prefs.edit().putBoolean("fsi_asked_v2", true).apply()
        callDialogOpen = true
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.fsi_titre))
            .setMessage(getString(R.string.fsi_texte))
            .setPositiveButton(getString(R.string.autoriser)) { _, _ ->
                try { startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))) }
                catch (e: Exception) { try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (e2: Exception) { } }
            }
            .setNegativeButton(getString(R.string.plus_tard), null)
            .setOnDismissListener { callDialogOpen = false }
            .show()
    }

    // ===== Carnet de contacts : retrouver ses amis sur Eaji =====
    fun requestContacts() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) { sendContacts(); return }
        // Explication AVANT la demande d'Android (règle de Google Play sur les données personnelles).
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.contacts_titre))
            .setMessage(getString(R.string.contacts_texte))
            .setPositiveButton(getString(R.string.continuer)) { _, _ -> askContacts.launch(Manifest.permission.READ_CONTACTS) }
            .setNegativeButton(getString(R.string.annuler)) { _, _ -> deliverContacts(null) }
            .setOnCancelListener { deliverContacts(null) }
            .show()
    }

    private fun sendContacts() {
        Thread {
            val list = org.json.JSONArray()
            try {
                contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null, null, null)?.use { c ->
                    while (c.moveToNext() && list.length() < 3000) {
                        val t = c.getString(1) ?: continue
                        list.put(org.json.JSONObject().put("n", c.getString(0) ?: "").put("t", t))
                    }
                }
            } catch (e: Exception) { /* carnet illisible : liste vide */ }
            deliverContacts(list)
        }.start()
    }

    /** Transmet le carnet à la page (null = refusé). Les numéros ne sont pas gardés par le serveur. */
    private fun deliverContacts(list: org.json.JSONArray?) {
        val detail = if (list == null) "{\"refused\":true}" else "{\"contacts\":$list}"
        runOnUiThread { web.evaluateJavascript("window.dispatchEvent(new CustomEvent('eaji-contacts',{detail:$detail}))", null) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        current = this
        web = WebView(this)
        setContentView(web)
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false      // sonnerie et live sans toucher l'écran
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = "$userAgentString EajiAndroid/${BuildConfigCompat.versionName(this@MainActivity)}"
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(NativeBridge(this), "EajiNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val host = r.url.host
                if (host == "eaji.org" || host == "www.eaji.org") return false
                // SMS, téléphone, email : ouverts dans l'application du téléphone (avant : page d'erreur). « intent: » jamais.
                if (r.url.scheme == "intent" || r.url.scheme == "javascript" || r.url.scheme == "file" || r.url.scheme == "content") return true
                if (host == null && r.url.scheme !in setOf("sms", "smsto", "tel", "mailto", "whatsapp", "tg", "geo", "market")) return false
                // Paiements, WhatsApp, liens externes : ouverts dans l'application adaptée
                return try { startActivity(Intent(Intent.ACTION_VIEW, r.url)); true } catch (e: Exception) { false }
            }
            override fun onPageFinished(v: WebView, url: String) { Tokens.pushToPage(this@MainActivity) }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = Shared.response(applicationContext, r.url)
        }
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest): WebResourceResponse? = Shared.response(applicationContext, r.url)
        })
        // Lien direct vers un fichier : enregistré dans le téléphone.
        web.setDownloadListener { url, _, disposition, mime, _ -> saver.save(url, URLUtil.guessFileName(url, disposition, mime)) }
        saver.start()
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                if (request.origin.host != "eaji.org") { request.deny(); return }
                val need = mutableListOf<String>()
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources) need += Manifest.permission.CAMERA
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources) need += Manifest.permission.RECORD_AUDIO
                if (need.all { ContextCompat.checkSelfPermission(this@MainActivity, it) == PackageManager.PERMISSION_GRANTED }) {
                    runOnUiThread { request.grant(request.resources) }
                } else { pendingPermission = request; askMedia.launch(need.toTypedArray()) }
            }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null); fileCallback = cb
                return try { pickFiles.launch(p.createIntent().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == FileChooserParams.MODE_OPEN_MULTIPLE)); true }
                catch (e: Exception) { fileCallback = null; false }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // Retour sur le premier écran : Eaji passe en arrière-plan (avant, il se fermait : l'appel se coupait et tout se rechargeait).
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else moveTaskToBack(true) }
        })
        if (Build.VERSION.SDK_INT >= 33) askNotif.launch(Manifest.permission.POST_NOTIFICATIONS) else askCallSettingsOnce()
        handleAnswer(intent)
        // « Partager » → Eaji (pas une deuxième fois quand Eaji est rouvert depuis les applications récentes).
        val fresh = savedInstanceState == null && ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        web.loadUrl(if (fresh && Shared.take(this, intent)) "$HOME?shared=1" else urlFor(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAnswer(intent)
        if (Shared.take(this, intent)) {
            web.evaluateJavascript("(typeof openNativeShare === 'function') ? (openNativeShare(), 1) : 0") { r -> if (r != "1") web.loadUrl("$HOME?shared=1") }
            return
        }
        val go = intent.getStringExtra("go")
        if (go != null) web.evaluateJavascript("window.openNotification && openNotification(${org.json.JSONObject.quote(go)})", null)
        else if (intent.data != null) web.loadUrl(urlFor(intent))
    }

    /** Lien eaji.org, notification touchée (?go=…) ou ouverture normale. */
    private fun urlFor(i: Intent?): String {
        i?.getStringExtra("go")?.let { return HOME + "?go=" + Uri.encode(it) }
        val d = i?.data
        if (d != null && (d.host == "eaji.org" || d.host == "www.eaji.org")) return d.toString()
        return HOME
    }

    override fun onResume() {
        super.onResume(); visible = true
        callName?.let { if (!OngoingCallService.running) OngoingCallService.start(this, it) }
        // Retour des réglages : on propose le réglage suivant (une seule fois chacun).
        if (!lockedCall) web.postDelayed({ askCallSettingsOnce() }, 800)
    }
    override fun onPause() { visible = false; super.onPause() }

    /** Notification reçue pendant qu'Eaji est ouvert : transmise à la page (événement « eaji-push »). */
    fun forwardPush(d: Map<String, String>) = sendEvent("eaji-push", org.json.JSONObject(d as Map<*, *>).toString())

    override fun onDestroy() { saver.stop(); OngoingCallService.stop(this); lockHandler.removeCallbacksAndMessages(null); if (current === this) current = null; visible = false; super.onDestroy() }
}

object BuildConfigCompat {
    fun versionName(a: android.content.Context): String =
        try { a.packageManager.getPackageInfo(a.packageName, 0).versionName ?: "2" } catch (e: Exception) { "2" }
}
