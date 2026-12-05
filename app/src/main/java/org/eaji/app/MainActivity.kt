package org.eaji.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/**
 * Eaji : le site eaji.org dans une WebView (toujours la dernière version du site),
 * avec en natif les notifications Firebase, les appels, la caméra/le micro, les liens eaji.org et le partage.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME = "https://eaji.org/"
        const val ACTION_ANSWER = "org.eaji.app.ANSWER"
        const val EXTRA_CALL_ID = "callId"
        private const val SHARE_URL = "https://eaji.org/__eaji_native_share__"
        private const val PREFS_ASKED_FSI = "asked_fullscreen"

        @Volatile var isVisible = false
            private set
        private var instance: WeakReference<MainActivity>? = null

        /** Nouveau jeton Firebase : la page le reçoit (événement « eaji-fcm-token ») et l'envoie au serveur. */
        fun onFcmToken(token: String) {
            val a = instance?.get() ?: return
            a.runOnUiThread { a.dispatch("eaji-fcm-token", JSONObject.quote(token)) }
        }

        /** Notification reçue pendant qu'Eaji est ouvert : transmise à la page (événement « eaji-push »). */
        fun forwardPush(d: Map<String, String>): Boolean {
            val a = instance?.get() ?: return false
            if (!a.pageReady) return false
            val json = JSONObject(d as Map<*, *>).toString()
            a.runOnUiThread { a.dispatch("eaji-push", json) }
            return true
        }

        fun isEajiHost(host: String?): Boolean {
            val h = (host ?: "").lowercase()
            return h == "eaji.org" || h.endsWith(".eaji.org")
        }
    }

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var offlineView: View? = null
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null

    @Volatile var pageReady = false
        private set
    private var startedAt = 0L

    // Fichier partagé vers Eaji (galerie…) en attente que la page soit prête.
    private var pendingShare: Intent? = null
    private var sharedUri: Uri? = null
    private var sharedMime = ""

    // ---- Choix de fichiers / caméra ----
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingChooser: WebChromeClient.FileChooserParams? = null
    private var photoFile: File? = null
    private var videoFile: File? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val cb = fileCallback; fileCallback = null
        var uris: Array<Uri>? = null
        if (res.resultCode == Activity.RESULT_OK) {
            val list = mutableListOf<Uri>()
            res.data?.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let(list::add) }
            if (list.isEmpty()) res.data?.data?.let(list::add)
            if (list.isEmpty()) {
                listOfNotNull(photoFile, videoFile).firstOrNull { it.exists() && it.length() > 0 }?.let {
                    list.add(FileProvider.getUriForFile(this, "$packageName.files", it))
                }
            }
            if (list.isNotEmpty()) uris = list.toTypedArray()
        }
        cb?.onReceiveValue(uris)
    }

    private val askCameraForChooser = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingChooser?.let { launchChooser(it, granted) }
        pendingChooser = null
    }

    private var pendingWebPermission: PermissionRequest? = null
    private val askMedia = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        pendingWebPermission?.let { grantWeb(it) }
        pendingWebPermission = null
    }

    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { fetchFcmToken(); askFullScreenCalls() }
        refreshPagePush()
    }

    // ------------------------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        startedAt = SystemClock.elapsedRealtime()
        // L'écran d'ouverture reste jusqu'à ce que la page soit prête (5 secondes au plus).
        splash.setKeepOnScreenCondition { !pageReady && SystemClock.elapsedRealtime() - startedAt < 5000 }
        instance = WeakReference(this)

        root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setBackgroundColor(Color.parseColor("#EEF6FF"))
        setContentView(root)
        // Android 15/16 : l'application occupe tout l'écran ; on laisse la place à l'heure, à la barre du bas et au clavier.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            if (fullView == null) v.setPadding(b.left, b.top, b.right, b.bottom) else v.setPadding(0, 0, 0, 0)
            WindowInsetsCompat.CONSUMED
        }
        setupWebView()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullView != null -> fullCallback?.onCustomViewHidden()
                    web.canGoBack() -> web.goBack()
                    else -> moveTaskToBack(true) // Eaji reste prêt en arrière-plan
                }
            }
        })

        val restored = savedInstanceState != null && web.restoreState(savedInstanceState) != null
        if (!handleIntent(intent, firstLoad = !restored) && !restored) web.loadUrl(HOME)

        fetchFcmToken()
        askNotifications(fromUser = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent, firstLoad = false)
    }

    override fun onResume() { super.onResume(); isVisible = true; CookieManager.getInstance().flush() }
    override fun onPause() { isVisible = false; CookieManager.getInstance().flush(); super.onPause() }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    // ---- Ce qui a ouvert Eaji : icône, lien eaji.org, notification, « Répondre », partage ----
    /** Renvoie true si une page a été chargée. */
    private fun handleIntent(i: Intent?, firstLoad: Boolean): Boolean {
        if (i == null) return false
        when (i.action) {
            ACTION_ANSWER -> {
                val id = i.getStringExtra(EXTRA_CALL_ID).orEmpty()
                CallRingService.stop(this, id, missed = false)
                openLink("answer:$id", firstLoad)
                return firstLoad
            }
            Intent.ACTION_SEND -> {
                pendingShare = i
                if (firstLoad) { web.loadUrl(HOME); return true }
                if (pageReady) injectShare()
                return false
            }
            Intent.ACTION_VIEW -> {
                val u = i.data ?: return false
                if (u.scheme != "https" || !isEajiHost(u.host)) return false
                val go = u.getQueryParameter("go")
                if (go != null && !firstLoad && pageReady) { openLink(go, false); return false }
                web.loadUrl(u.toString())
                return true
            }
        }
        return false
    }

    /** Ouvre un écran d'Eaji (« dm:… », « live:… », « answer:… ») comme le fait une notification du site. */
    private fun openLink(link: String, firstLoad: Boolean) {
        if (!firstLoad && pageReady) {
            web.evaluateJavascript("typeof openNotification==='function'&&openNotification(${JSONObject.quote(link)})", null)
        } else {
            web.loadUrl(HOME + "?go=" + Uri.encode(link))
        }
    }

    private fun dispatch(event: String, detailJs: String) {
        if (!pageReady) return
        web.evaluateJavascript("window.dispatchEvent(new CustomEvent('$event',{detail:$detailJs}))", null)
    }

    // ---- WebView ----
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        web.setBackgroundColor(Color.parseColor("#EEF6FF"))
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false // sonnerie d'appel, vidéos et lives qui démarrent seuls
            allowFileAccess = false
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString EajiAndroid/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.addJavascriptInterface(EajiBridge(this), "EajiNative")

        // Liens « blob: » avec « download » (vidéos enregistrées par la page) → Téléchargements/Eaji.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, DOWNLOAD_HOOK_JS, setOf("https://eaji.org", "https://www.eaji.org"))
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (!req.isForMainFrame) return false
                return routeOutside(req.url)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                pageReady = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (!isEajiHost(Uri.parse(url ?: "").host)) return
                pageReady = true
                hideOffline()
                if (pendingShare != null) injectShare()
            }

            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (req.isForMainFrame) showOffline()
            }

            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? = sharedResponse(req)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
                override fun shouldInterceptRequest(req: WebResourceRequest): WebResourceResponse? = sharedResponse(req)
            })
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                val accept = p.acceptTypes.joinToString(",").lowercase()
                val media = accept.isBlank() || "image" in accept || "video" in accept || "*" in accept
                if (media && !has(Manifest.permission.CAMERA)) { pendingChooser = p; askCameraForChooser.launch(Manifest.permission.CAMERA) }
                else launchChooser(p, media && has(Manifest.permission.CAMERA))
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (!isEajiHost(request.origin.host)) { request.deny(); return@runOnUiThread }
                    val missing = neededPermissions(request).filter { !has(it) }
                    if (missing.isEmpty()) grantWeb(request)
                    else { pendingWebPermission?.deny(); pendingWebPermission = request; askMedia.launch(missing.toTypedArray()) }
                }
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                // window.open(…) / target="_blank" : on récupère l'adresse et on l'ouvre dans un onglet (paiement, conditions…).
                val tmp = WebView(this@MainActivity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        openOutside(r.url); v.destroy(); return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullView?.let { root.removeView(it) }
                fullView = view; fullCallback = callback
                root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                root.setPadding(0, 0, 0, 0)
                WindowCompat.getInsetsController(window, root).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }

            override fun onHideCustomView() {
                fullView?.let { root.removeView(it) }
                fullView = null; fullCallback = null
                WindowCompat.getInsetsController(window, root).show(WindowInsetsCompat.Type.systemBars())
                ViewCompat.requestApplyInsets(root)
            }
        }

        web.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:")) return@setDownloadListener // géré par DOWNLOAD_HOOK_JS
            try {
                val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val req = DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mimeType)
                    .setTitle(name)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Eaji/$name")
                CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                Toast.makeText(this, "⬇️ $name", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) { openOutside(Uri.parse(url)) }
        }
    }

    /** true = la page ne s'ouvre pas dans Eaji (autre site, téléphone, SMS, WhatsApp…). */
    private fun routeOutside(u: Uri): Boolean {
        val scheme = (u.scheme ?: "").lowercase()
        if ((scheme == "https" || scheme == "http") && isEajiHost(u.host)) return false
        openOutside(u)
        return true
    }

    private fun openOutside(u: Uri) {
        val scheme = (u.scheme ?: "").lowercase()
        try {
            when (scheme) {
                "http", "https" -> CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(CustomTabColorSchemeParams.Builder().setToolbarColor(Color.parseColor("#EEF6FF")).build())
                    .setShowTitle(true).build().launchUrl(this, u)
                "intent" -> {
                    val i = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
                    }
                    try { startActivity(i) } catch (e: ActivityNotFoundException) {
                        i.getStringExtra("browser_fallback_url")?.let { openOutside(Uri.parse(it)) }
                    }
                }
                "javascript", "file", "content", "data", "about" -> Unit
                else -> startActivity(Intent(Intent.ACTION_VIEW, u)) // tel:, sms:, mailto:, whatsapp:…
            }
        } catch (_: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
        }
    }

    // ---- Pas de connexion ----
    private fun showOffline() {
        if (offlineView != null) return
        val tv = TextView(this).apply {
            text = getString(R.string.offline) + "\n\n🔄 " + getString(R.string.retry)
            gravity = Gravity.CENTER; textSize = 18f; setTextColor(Color.parseColor("#1B1E29"))
            setBackgroundColor(Color.parseColor("#EEF6FF")); setPadding(48, 48, 48, 48)
            setOnClickListener { hideOffline(); web.reload() }
        }
        offlineView = tv
        root.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pageReady = true // l'écran d'ouverture s'efface pour montrer le message
    }

    private fun hideOffline() { offlineView?.let { root.removeView(it) }; offlineView = null }

    // ---- Caméra / micro pour la page (appels, lives, podcasts) ----
    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun neededPermissions(r: PermissionRequest): List<String> = r.resources.mapNotNull {
        when (it) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
            else -> null
        }
    }

    private fun grantWeb(r: PermissionRequest) {
        val ok = r.resources.filter {
            (it == PermissionRequest.RESOURCE_VIDEO_CAPTURE && has(Manifest.permission.CAMERA)) ||
                (it == PermissionRequest.RESOURCE_AUDIO_CAPTURE && has(Manifest.permission.RECORD_AUDIO))
        }
        if (ok.isEmpty()) r.deny() else r.grant(ok.toTypedArray())
    }

    // ---- Choisir une photo / vidéo / musique, ou la prendre avec la caméra ----
    private fun launchChooser(p: WebChromeClient.FileChooserParams, camera: Boolean) {
        val mimes = p.acceptTypes.flatMap { it.split(",") }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            .map { if (it.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.drop(1)) ?: "*/*" else it }
            .distinct()
        val content = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimes.size == 1) mimes[0] else "*/*"
            if (mimes.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, mimes.toTypedArray())
            if (p.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        photoFile = null; videoFile = null
        val cams = mutableListOf<Intent>()
        if (camera) {
            val any = mimes.isEmpty() || mimes.any { it == "*/*" }
            val dir = File(cacheDir, "capture").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            if (any || mimes.any { it.startsWith("image") }) {
                val f = File(dir, "photo-${System.currentTimeMillis()}.jpg"); photoFile = f
                cams += cameraIntent(MediaStore.ACTION_IMAGE_CAPTURE, f)
            }
            if (any || mimes.any { it.startsWith("video") }) {
                val f = File(dir, "video-${System.currentTimeMillis()}.mp4"); videoFile = f
                cams += cameraIntent(MediaStore.ACTION_VIDEO_CAPTURE, f)
            }
        }
        val launch = if (p.isCaptureEnabled && cams.size == 1) cams[0]
        else Intent.createChooser(content, getString(R.string.choose_file)).apply {
            if (cams.isNotEmpty()) putExtra(Intent.EXTRA_INITIAL_INTENTS, cams.toTypedArray())
        }
        try { pickFiles.launch(launch) } catch (e: Exception) { fileCallback?.onReceiveValue(null); fileCallback = null }
    }

    private fun cameraIntent(action: String, f: File): Intent {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        return Intent(action).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, uri)
            clipData = android.content.ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    // ---- Partage vers Eaji : même chemin que le « share_target » du site (cache « eaji-share », puis ?shared=1) ----
    private fun injectShare() {
        val i = pendingShare ?: return
        pendingShare = null
        val text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT)).joinToString(" ").take(2000)
        val uri: Uri? = streamOf(i)
        sharedUri = uri
        sharedMime = uri?.let { contentResolver.getType(it) } ?: i.type.orEmpty()
        val name = uri?.let { displayName(it) } ?: "fichier"
        val js = """
            (async () => {
              try {
                const c = await caches.open('eaji-share');
                for (const k of await c.keys()) await c.delete(k);
                if (${uri != null}) {
                  const r = await fetch('$SHARE_URL', { method: 'POST' });
                  if (r.ok) await c.put('./shared-file', new Response(await r.blob(), { headers: {
                    'Content-Type': ${JSONObject.quote(sharedMime.ifEmpty { "application/octet-stream" })},
                    'X-Name': encodeURIComponent(${JSONObject.quote(name)}) } }));
                }
                await c.put('./shared-text', new Response(${JSONObject.quote(text)}));
              } catch (e) {}
              location.href = '/index.html?shared=1';
            })();
        """.trimIndent()
        web.evaluateJavascript(js, null)
    }

    @Suppress("DEPRECATION")
    private fun streamOf(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun sharedResponse(req: WebResourceRequest): WebResourceResponse? {
        if (!req.url.toString().startsWith(SHARE_URL)) return null
        val u = sharedUri ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null)
        return try {
            WebResourceResponse(sharedMime.ifEmpty { "application/octet-stream" }, null, 200, "OK",
                mapOf("Cache-Control" to "no-store"), contentResolver.openInputStream(u))
        } catch (e: Exception) { WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null) }
    }

    private fun displayName(u: Uri): String? = try {
        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) { null }

    // ---- Notifications ----
    private fun fetchFcmToken() {
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                if (!t.isNullOrEmpty() && t != Prefs.fcmToken(this)) { Prefs.setFcmToken(this, t); onFcmToken(t) }
                else if (!t.isNullOrEmpty()) Prefs.setFcmToken(this, t)
            }
        } catch (_: Exception) { /* Firebase pas encore configuré */ }
    }

    /** La page a changé d'état de notification : on lui redonne le jeton (elle l'envoie au serveur si connectée). */
    private fun refreshPagePush() {
        val t = Prefs.fcmToken(this)
        if (t.isNotEmpty()) dispatch("eaji-fcm-token", JSONObject.quote(t))
    }

    /** Demande l'autorisation des notifications (Android 13+), sinon ouvre les réglages d'Eaji si l'utilisateur l'a demandé. */
    fun askNotifications(fromUser: Boolean) {
        if (Notifs.canPost(this)) { if (fromUser) askFullScreenCalls(force = true); return }
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS) &&
            (!fromUser || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) || !askedNotifOnce())) {
            markAskedNotif()
            askNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (fromUser) {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            try { startActivity(i) } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun askedNotifOnce() = getSharedPreferences("eaji", MODE_PRIVATE).getBoolean("asked_notif", false)
    private fun markAskedNotif() = getSharedPreferences("eaji", MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply()

    /** Android 14+ : autoriser l'écran d'appel en plein écran (demandé une fois, ou quand on touche « Activer »). */
    private fun askFullScreenCalls(force: Boolean = false) {
        if (Build.VERSION.SDK_INT < 34) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.canUseFullScreenIntent()) return
        val prefs = getSharedPreferences("eaji", MODE_PRIVATE)
        if (!force && prefs.getBoolean(PREFS_ASKED_FSI, false)) return
        prefs.edit().putBoolean(PREFS_ASKED_FSI, true).apply()
        AlertDialog.Builder(this)
            .setTitle("📞 Appels Eaji")
            .setMessage("Pour que les appels s'affichent en plein écran (même téléphone verrouillé), autorise Eaji à la page suivante.")
            .setPositiveButton("Autoriser") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
            }
            .setNegativeButton("Plus tard", null)
            .show()
    }
}

/** Remplace le clic sur un lien « blob: » à télécharger : le fichier est envoyé à l'application, par morceaux. */
private const val DOWNLOAD_HOOK_JS = """
(function () {
  if (window.__eajiNativeDl) return; window.__eajiNativeDl = 1;
  var orig = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    var h = this.href || '', N = window.EajiNative;
    if (this.hasAttribute('download') && h.indexOf('blob:') === 0 && N && N.saveStart) {
      var name = this.getAttribute('download') || 'Eaji';
      fetch(h).then(function (r) { return r.blob(); }).then(async function (b) {
        if (!N.saveStart(name, b.type || '')) throw 0;
        var step = 1536 * 1024;
        for (var i = 0; i < b.size; i += step) {
          var buf = new Uint8Array(await b.slice(i, i + step).arrayBuffer()), s = '';
          for (var j = 0; j < buf.length; j += 0x8000) s += String.fromCharCode.apply(null, buf.subarray(j, j + 0x8000));
          if (!N.saveChunk(btoa(s))) throw 0;
        }
        N.saveEnd();
      }).catch(function () {});
      return;
    }
    return orig.call(this);
  };
})();
"""
