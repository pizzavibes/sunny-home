package com.sunnyhome.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.webkit.*
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.firebase.messaging.FirebaseMessaging

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingWebPerm: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCb: GeolocationPermissions.Callback? = null
    private val remote = BuildConfig.WEB_URL.trim()
    private val remoteHost: String? get() = if (remote.isBlank()) null else Uri.parse(remote).host

    companion object {
        const val HOST = "appassets.androidplatform.net"
        const val LOCAL = "https://$HOST/assets/index.html"
        @Volatile var visible = false

        // Reemplaza Notification / showNotification de la web por notificaciones nativas de Android
        const val JS = """(function(){if(window.__shn)return;window.__shn=1;var B=window.AndroidBridge;if(!B)return;
function N(t,o){o=o||{};B.notify(String(t||''),String(o.body||''),String(o.tag||''));this.close=function(){};this.onclick=null}
N.permission='granted';
N.requestPermission=function(cb){try{B.requestNotif()}catch(e){}if(cb)cb('granted');return Promise.resolve('granted')};
window.Notification=N;
try{ServiceWorkerRegistration.prototype.showNotification=function(t,o){o=o||{};B.notify(String(t||''),String(o.body||''),String(o.tag||''));return Promise.resolve()}}catch(e){}
})();"""
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private val fileLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val res = if (r.resultCode == RESULT_OK)
                WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data) else null
            fileCb?.onReceiveValue(res); fileCb = null
        }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            pendingWebPerm?.let { req ->
                val ok = mutableListOf<String>()
                for (r in req.resources) {
                    if (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE && granted(Manifest.permission.CAMERA)) ok += r
                    if (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE && granted(Manifest.permission.RECORD_AUDIO)) ok += r
                }
                if (ok.isEmpty()) req.deny() else req.grant(ok.toTypedArray())
                pendingWebPerm = null
            }
            pendingGeoCb?.let { cb ->
                cb.invoke(pendingGeoOrigin,
                    granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION), false)
                pendingGeoCb = null
            }
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    inner class Bridge {
        @JavascriptInterface fun requestNotif() { runOnUiThread { askNotif() } }

        @JavascriptInterface fun notify(title: String, body: String, tag: String) {
            val sp = Sh.sp(this@MainActivity)
            // Los recordatorios los dispara Android (alarma); con push activo, mensajes/notas/fotos/respuestas/llamadas los manda el servidor
            if (tag == "qrem" || tag == "trem") return
            val pushCovered = tag.startsWith("chat-") || tag.startsWith("note-") || tag.startsWith("call-") || tag == "photo" || tag == "qa"
            if (pushCovered && sp.getBoolean("push_on", false)) return
            Notifier.show(
                this@MainActivity, title, body,
                if (tag.isNotEmpty()) tag.hashCode() else System.currentTimeMillis().toInt(),
                open = if (tag.startsWith("chat")) "chat" else ""
            )
        }

        @JavascriptInterface fun getFcmToken(): String = Sh.sp(this@MainActivity).getString("fcm", "") ?: ""
        @JavascriptInterface fun pushReady(on: Boolean) { Sh.sp(this@MainActivity).edit().putBoolean("push_on", on).apply() }
        @JavascriptInterface fun setReminder(k: String, on: Boolean, hhmm: String) { Reminders.set(this@MainActivity, k, on, hhmm) }
        @JavascriptInterface fun setReminderText(k: String, title: String, body: String) {
            Sh.sp(this@MainActivity).edit().putString("rem_title_$k", title).putString("rem_body_$k", body).apply()
        }
        @JavascriptInterface fun skipToday(k: String, day: String) {
            Sh.sp(this@MainActivity).edit().putString("rem_skip_$k", day).apply()
        }
    }

    private fun askNotif() {
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS))
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openExternal(u: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { Toast.makeText(this, "No hay app para abrir esto", Toast.LENGTH_SHORT).show() }
    }

    /** Dirección inicial: si abriste la app desde una notificación, la web sabe a qué pantalla ir. */
    private fun startUrl(i: Intent?): String {
        val base = if (remote.isBlank()) LOCAL else remote
        return when (val open = i?.getStringExtra("open") ?: "") {
            "chat" -> "$base?open=chat"
            "call" -> "$base?call=${Uri.encode(i?.getStringExtra("call_id") ?: "")}&ts=${i?.getLongExtra("ts", 0L) ?: 0L}"
            "q", "t" -> "$base?open=$open"
            else -> base
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Notifier.channels(this)
        askNotif()
        // Token de Firebase para recibir push (si falta google-services.json, simplemente no se activa)
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { t ->
                Sh.sp(this).edit().putString("fcm", t).apply()
            }
        } catch (_: Exception) { }

        val loader = WebViewAssetLoader.Builder()
            .setDomain(HOST)
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this)
        setContentView(web)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setGeolocationEnabled(true)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, JS, setOf("https://$HOST") + (remoteHost?.let { setOf("https://$it") } ?: emptySet()))
        }

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) =
                loader.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == HOST || r.url.host == remoteHost) return false
                openExternal(r.url); return true
            }
            // Sin internet (o web caída): abre la copia que va dentro del APK
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame && remote.isNotBlank() && r.url.toString().startsWith(remote)) v.loadUrl(LOCAL)
            }
            override fun onPageStarted(v: WebView, url: String?, f: android.graphics.Bitmap?) {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                    v.evaluateJavascript(JS, null)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
                if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) { cb.invoke(origin, true, false); return }
                pendingGeoOrigin = origin; pendingGeoCb = cb
                permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }
            override fun onPermissionRequest(req: PermissionRequest) {
                runOnUiThread {
                    val need = mutableListOf<String>()
                    for (r in req.resources) {
                        if (r == PermissionRequest.RESOURCE_VIDEO_CAPTURE && !granted(Manifest.permission.CAMERA)) need += Manifest.permission.CAMERA
                        if (r == PermissionRequest.RESOURCE_AUDIO_CAPTURE && !granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
                    }
                    if (need.isEmpty()) req.grant(req.resources)
                    else { pendingWebPerm = req; permLauncher.launch(need.toTypedArray()) }
                }
            }
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try { fileLauncher.launch(p.createIntent()); true }
                catch (_: Exception) { fileCb = null; false }
            }
            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, msg: Message): Boolean {
                val tmp = WebView(this@MainActivity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(x: WebView, r: WebResourceRequest): Boolean {
                        openExternal(r.url); x.post { x.destroy() }; return true
                    }
                }
                (msg.obj as WebView.WebViewTransport).webView = tmp
                msg.sendToTarget(); return true
            }
        }

        web.setDownloadListener { url, ua, cd, mime, _ ->
            if (url.startsWith("http")) {
                val rq = DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mime).addRequestHeader("User-Agent", ua)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, URLUtil.guessFileName(url, cd, mime))
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(rq)
                Toast.makeText(this, "Descargando…", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "Este tipo de descarga no es compatible", Toast.LENGTH_SHORT).show()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else moveTaskToBack(true) }
        })

        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(startUrl(intent))
    }

    // La app ya estaba abierta y tocaste una notificación: ir a la pantalla correcta
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val open = intent.getStringExtra("open") ?: return
        if (open.isEmpty()) return
        val id = (intent.getStringExtra("call_id") ?: "").replace("'", "")
        web.evaluateJavascript("window.fcmOpen&&fcmOpen('$open','$id',${intent.getLongExtra("ts", 0L)})", null)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        NotificationManagerCompat.from(this).cancel(Notifier.CALL_ID)
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); web.saveState(out) }
}
