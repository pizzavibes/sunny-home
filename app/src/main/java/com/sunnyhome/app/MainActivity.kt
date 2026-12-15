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
import android.text.TextUtils
import android.util.Log
import android.view.ViewGroup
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
    private var fell = false   // ya se intentó la copia local del APK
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
            try { notifyImpl(title, body, tag) } catch (e: Exception) { Log.e("SunnyHome", "notify", e) }
        }

        private fun notifyImpl(title: String, body: String, tag: String) {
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
        @JavascriptInterface fun setReminder(k: String, on: Boolean, hhmm: String) {
            try { Reminders.set(this@MainActivity, k, on, hhmm) } catch (e: Exception) { Log.e("SunnyHome", "setReminder", e) }
        }
        @JavascriptInterface fun setReminderText(k: String, title: String, body: String) {
            Sh.sp(this@MainActivity).edit().putString("rem_title_$k", title).putString("rem_body_$k", body).apply()
        }
        // Alarmas nativas (la web manda aquí la lista completa cada vez que cambia)
        @JavascriptInterface fun setAlarms(json: String) {
            try { Alarms.sync(this@MainActivity, json) } catch (e: Exception) { Log.e("SunnyHome", "setAlarms", e) }
        }
        @JavascriptInterface fun alarmStatus(): String =
            try { Alarms.status(this@MainActivity) } catch (e: Exception) { "ok" }
        @JavascriptInterface fun alarmFix() { runOnUiThread { Alarms.openFix(this@MainActivity) } }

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

    /** Primero intenta la copia incluida en el APK; si ya se intentó (o no existe), muestra el error en pantalla. */
    private fun fallback(v: WebView, why: String) {
        Log.w("SunnyHome", "Falla al cargar $remote: $why")
        if (!fell && remote.isNotBlank()) { fell = true; v.loadUrl(LOCAL) } else showErr(v, why)
    }

    /** Nunca más pantalla blanca: si algo falla, se ve el motivo y un botón para reintentar. */
    private fun showErr(v: WebView, msg: String) {
        Log.e("SunnyHome", "Error de carga: $msg")
        val retry = if (remote.isBlank()) LOCAL else remote
        val html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>" +
            "<body style='font-family:sans-serif;background:#FFF4D6;color:#4a2f27;padding:28px;text-align:center'>" +
            "<h2>☀️ SunnyHome no pudo abrir</h2><p>${TextUtils.htmlEncode(msg)}</p>" +
            "<p><a href='$retry' style='font-size:20px'>🔄 Reintentar</a></p></body></html>"
        v.loadDataWithBaseURL("https://$HOST/error", html, "text/html", "UTF-8", null)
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

        WebView.setWebContentsDebuggingEnabled(true)   // chrome://inspect (puedes poner false cuando todo funcione)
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
                if (!r.isForMainFrame) return
                val u = r.url.toString()
                when {
                    remote.isNotBlank() && u.startsWith(remote) -> fallback(v, "${e.description} (${e.errorCode})")
                    u.startsWith(LOCAL) -> showErr(v, "No se encontró la copia incluida en la app (falta app/src/main/assets/index.html). ${e.description}")
                }
            }
            override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) {
                if (!r.isForMainFrame || e.statusCode < 400) return
                val u = r.url.toString()
                when {
                    remote.isNotBlank() && u.startsWith(remote) -> fallback(v, "El sitio respondió HTTP ${e.statusCode}")
                    u.startsWith(LOCAL) -> showErr(v, "La copia incluida respondió HTTP ${e.statusCode} (falta app/src/main/assets/index.html)")
                }
            }
            override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: android.net.http.SslError) {
                h.cancel(); showErr(v, "Error de certificado SSL. Revisa la fecha y la hora del teléfono.")
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                Log.e("SunnyHome", "Se cerró el proceso del WebView (crash=${d.didCrash()})")
                runOnUiThread {
                    (v.parent as? ViewGroup)?.removeView(v); v.destroy()
                    Toast.makeText(this@MainActivity, "El visor se reinició", Toast.LENGTH_SHORT).show()
                    recreate()
                }
                return true
            }
            override fun onPageStarted(v: WebView, url: String?, f: android.graphics.Bitmap?) {
                if (url != null && remote.isNotBlank() && url.startsWith(remote)) fell = false
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                    v.evaluateJavascript(JS, null)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR)
                    Log.e("SunnyHome", "JS: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return true
            }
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

        web.loadUrl(startUrl(intent))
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

}
