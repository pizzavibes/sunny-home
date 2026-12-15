package com.sunnyhome.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewCompat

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
        const val CHANNEL = "sunnyhome"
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
            pendingGeoCb?.let {
                it.invoke(pendingGeoOrigin,
                    granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION), false)
                pendingGeoCb = null
            }
        }

    private val notifLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    inner class Bridge {
        @JavascriptInterface fun requestNotif() { runOnUiThread { askNotif() } }
        @JavascriptInterface fun notify(title: String, body: String, tag: String) {
            if (!NotificationManagerCompat.from(this@MainActivity).areNotificationsEnabled()) return
            val pi = PendingIntent.getActivity(
                this@MainActivity, 0,
                Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(this@MainActivity, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title.ifBlank { "SunnyHome" })
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(pi).setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH).build()
            try {
                NotificationManagerCompat.from(this@MainActivity)
                    .notify(if (tag.isNotEmpty()) tag.hashCode() else System.currentTimeMillis().toInt(), n)
            } catch (_: SecurityException) { }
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

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
                NotificationChannel(CHANNEL, "SunnyHome", NotificationManager.IMPORTANCE_HIGH))
        }
        askNotif()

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

        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(if (remote.isBlank()) LOCAL else remote)
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); web.saveState(out) }
}
