package id.jammasjid.digital

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity() {
    private var server: LocalServer? = null
    private var serverPort: Int = 8081
    lateinit var webView: WebView
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null

    companion object {
        private const val TAG = "JamMasjidDigital"
        private const val REQ_PICK_IMAGE = 1001
        private const val REQ_LOCATION = 1002
        const val PREFS_NAME = "smart_masjid_prefs"
        const val KEY_AUTO_START_ASKED = "auto_start_asked"
        const val KEY_AUTO_START_ENABLED = "auto_start_enabled"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = 5894 or 1024 or 512
        } catch (e: Exception) {
            Log.w(TAG, "Gagal mengatur flag fullscreen: ${e.message}")
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        ),
                        REQ_LOCATION
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gagal meminta izin lokasi: ${e.message}")
            }
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_AUTO_START_ENABLED)) {
            prefs.edit()
                .putBoolean(KEY_AUTO_START_ASKED, true)
                .putBoolean(KEY_AUTO_START_ENABLED, true)
                .apply()
        }

        val serverStarted = startLocalServerSafely()

        try {
            webView = WebView(this)
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                setGeolocationEnabled(true)
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
            }

            webView.webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        view?.loadUrl("file:///android_asset/index.html")
                    }
                }

                @Suppress("DEPRECATION")
                override fun onReceivedError(
                    view: WebView?,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String?
                ) {
                    super.onReceivedError(view, errorCode, description, failingUrl)
                    if (failingUrl != null && failingUrl.startsWith("http://127.0.0.1")) {
                        view?.loadUrl("file:///android_asset/index.html")
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    Log.e(TAG, "WebView render process gone, memuat ulang...")
                    recreate()
                    return true
                }
            }

            webView.webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    fileUploadCallback?.onReceiveValue(null)
                    fileUploadCallback = filePathCallback

                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }

                    return try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(
                            Intent.createChooser(intent, "Pilih Foto Latar"),
                            REQ_PICK_IMAGE
                        )
                        true
                    } catch (e: Exception) {
                        fileUploadCallback = null
                        false
                    }
                }

                override fun onGeolocationPermissionsShowPrompt(
                    origin: String?,
                    callback: GeolocationPermissions.Callback?
                ) {
                    callback?.invoke(origin, true, false)
                }
            }

            setContentView(webView)
            if (serverStarted) {
                webView.loadUrl("http://127.0.0.1:$serverPort/")
            } else {
                webView.loadUrl("file:///android_asset/index.html")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal inisialisasi WebView: ${e.message}", e)
            finish()
        }
    }

    private fun startLocalServerSafely(): Boolean {
        val candidatePorts = listOf(8081, 8082, 8083, 8090)
        for (port in candidatePorts) {
            try {
                val candidate = LocalServer(this, port)
                candidate.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                server = candidate
                serverPort = port
                Log.i(TAG, "LocalServer berjalan pada port $port")
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Port $port tidak tersedia (${e.message}), mencoba port berikutnya...")
            }
        }
        return false
    }

    fun getActivePort(): Int = serverPort

    fun syncWebViewNow() {
        runOnUiThread {
            try {
                if (!isFinishing && !isDestroyed && ::webView.isInitialized) {
                    webView.clearCache(false)
                    if (server != null) {
                        webView.loadUrl("http://127.0.0.1:$serverPort/?t=${System.currentTimeMillis()}")
                    } else {
                        webView.loadUrl("file:///android_asset/index.html?t=${System.currentTimeMillis()}")
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun getDeviceIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: ""
                        if (!ip.startsWith("127.")) return ip
                    }
                }
            }
        } catch (_: Exception) {
        }
        return try {
            @Suppress("DEPRECATION")
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                String.format(
                    "%d.%d.%d.%d",
                    ipInt and 0xff,
                    ipInt shr 8 and 0xff,
                    ipInt shr 16 and 0xff,
                    ipInt shr 24 and 0xff
                )
            } else {
                "127.0.0.1"
            }
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IMAGE) {
            val results = mutableListOf<Uri>()
            if (resultCode == RESULT_OK && data != null) {
                val clipData = data.clipData
                if (clipData != null) {
                    for (i in 0 until clipData.itemCount) {
                        clipData.getItemAt(i).uri?.let { results.add(it) }
                    }
                } else {
                    data.data?.let { results.add(it) }
                }
            }
            fileUploadCallback?.onReceiveValue(results.toTypedArray())
            fileUploadCallback = null
        }
    }

    override fun onDestroy() {
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        if (::webView.isInitialized) {
            try {
                webView.destroy()
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }
}

class LocalServer(private val activity: MainActivity, port: Int = 8081) : NanoHTTPD("0.0.0.0", port) {
    private val configFile = File(activity.filesDir, "settings.json")
    private val configVersion = AtomicLong(1L)
    private val defaults = JSONObject(
        """{"mosque":"Masjid Baitul Ghofar","location":"Surabaya","timezone":"Asia/Jakarta","text":"Selamat datang di masjid kami. Mohon luruskan dan rapatkan shaf.","times":{"Subuh":"04:20","Syuruq":"05:40","Dzuhur":"11:40","Ashar":"15:00","Maghrib":"17:35","Isya":"18:45"},"iqamah":{"Subuh":10,"Dzuhur":10,"Ashar":10,"Maghrib":5,"Isya":10},"offset":{"Subuh":0,"Dzuhur":0,"Ashar":0,"Maghrib":0,"Isya":0}}"""
    )

    private fun readConfig(): JSONObject = try {
        if (configFile.exists()) JSONObject(configFile.readText()) else defaults
    } catch (_: Exception) {
        defaults
    }

    private fun jsonResponse(status: Response.IStatus, content: String): Response {
        return newFixedLengthResponse(status, "application/json; charset=utf-8", content).apply {
            addHeader("Access-Control-Allow-Origin", "*")
            addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
            addHeader("Access-Control-Allow-Headers", "Content-Type")
            addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
        }
    }

    private fun parseJsonBody(session: IHTTPSession): JSONObject {
        return try {
            val body = HashMap<String, String>()
            session.parseBody(body)
            val rawBody = body["postData"]
                ?: session.inputStream?.bufferedReader()?.use { it.readText() }
                ?: "{}"
            JSONObject(rawBody)
        } catch (_: Exception) {
            JSONObject()
        }
    }

    override fun serve(session: IHTTPSession): Response {
        return try {
            if (session.method == Method.OPTIONS) {
                return jsonResponse(Response.Status.OK, "{}")
            }

            if (session.uri == "/api/ip") {
                val ip = activity.getDeviceIpAddress()
                val port = activity.getActivePort()
                return jsonResponse(Response.Status.OK, """{"ip":"$ip","port":$port,"remoteUrl":"http://$ip:$port/remote"}""")
            }

            if (session.uri == "/api/version") {
                return jsonResponse(Response.Status.OK, """{"version":${configVersion.get()}}""")
            }

            val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            if (session.method == Method.GET && session.uri == "/api/autostart") {
                val enabled = prefs.getBoolean(MainActivity.KEY_AUTO_START_ENABLED, true)
                return jsonResponse(Response.Status.OK, """{"enabled":$enabled}""")
            }

            if (session.method == Method.POST && session.uri == "/api/autostart") {
                val data = parseJsonBody(session)
                val enabled = data.optBoolean("enabled", true)
                prefs.edit()
                    .putBoolean(MainActivity.KEY_AUTO_START_ASKED, true)
                    .putBoolean(MainActivity.KEY_AUTO_START_ENABLED, enabled)
                    .apply()
                return jsonResponse(Response.Status.OK, """{"ok":true,"enabled":$enabled}""")
            }

            if (session.method == Method.POST && (session.uri == "/api/settings" || session.uri == "/api/config")) {
                val data = parseJsonBody(session)
                configFile.writeText(data.toString(2))
                val nextVer = configVersion.incrementAndGet()
                activity.syncWebViewNow()
                return jsonResponse(Response.Status.OK, """{"ok":true,"version":$nextVer}""")
            }

            if (session.uri == "/api/settings" || session.uri == "/api/config") {
                return jsonResponse(Response.Status.OK, readConfig().toString())
            }

            if (session.method == Method.POST && session.uri == "/api/action") {
                val data = parseJsonBody(session)
                if (data.optString("action") == "reload") {
                    activity.syncWebViewNow()
                }
                return jsonResponse(Response.Status.OK, """{"ok":true}""")
            }

            if (session.uri == "/remote") {
                return try {
                    val stream = activity.assets.open("remote.html")
                    newChunkedResponse(Response.Status.OK, "text/html; charset=utf-8", stream).apply {
                        addHeader("Access-Control-Allow-Origin", "*")
                    }
                } catch (_: Exception) {
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", builtInRemoteHtml).apply {
                        addHeader("Access-Control-Allow-Origin", "*")
                    }
                }
            }

            val path = when (session.uri) {
                "/", "/admin", "/admin/" -> "index.html"
                else -> session.uri.trimStart('/')
            }

            try {
                val stream = activity.assets.open(path)
                newChunkedResponse(Response.Status.OK, mime(path), stream).apply {
                    addHeader("Access-Control-Allow-Origin", "*")
                }
            } catch (_: Exception) {
                newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "File tidak ditemukan")
            }
        } catch (e: Exception) {
            jsonResponse(Response.Status.INTERNAL_ERROR, """{"ok":false,"error":"${e.message ?: "Server error"}"}""")
        }
    }

    private fun mime(p: String) = when {
        p.endsWith(".html") -> "text/html; charset=utf-8"
        p.endsWith(".css") -> "text/css"
        p.endsWith(".js") -> "application/javascript"
        p.endsWith(".png") -> "image/png"
        p.endsWith(".jpg") || p.endsWith(".jpeg") -> "image/jpeg"
        p.endsWith(".webp") -> "image/webp"
        else -> "text/plain"
    }

    private val builtInRemoteHtml = """
<!DOCTYPE html>
<html lang="id">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>Remote Jam Masjid Digital</title>
  <style>
    * { box-sizing: border-box; font-family: system-ui, -apple-system, sans-serif; }
    body { margin: 0; background: #0f172a; color: #f8fafc; padding: 14px; }
    .wrap { max-width: 640px; margin: 0 auto; }
    h1 { font-size: 1.25rem; margin: 0 0 4px; }
    .sub { color: #94a3b8; font-size: 0.85rem; margin-bottom: 14px; }
    .card { background: #1e293b; border: 1px solid #334155; border-radius: 12px; padding: 14px; margin-bottom: 12px; }
    .card h2 { font-size: 0.98rem; margin: 0 0 8px; }
    label { display: block; font-size: 0.8rem; color: #cbd5e1; margin: 8px 0 3px; }
    input, textarea, select { width: 100%; padding: 9px 10px; border-radius: 8px; border: 1px solid #475569; background: #0f172a; color: #f8fafc; }
    textarea { min-height: 68px; resize: vertical; }
    .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
    .grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; }
    .row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
    button { border: none; border-radius: 8px; padding: 10px 14px; font-weight: 600; cursor: pointer; background: #10b981; color: #052e16; }
    button.sec { background: #334155; color: #f8fafc; }
    .status { margin-top: 10px; padding: 10px; border-radius: 8px; background: #090e1a; border: 1px solid #334155; font-size: 0.85rem; white-space: pre-line; }
  </style>
</head>
<body>
  <div class="wrap">
    <h1>Remote Pengaturan Jam Masjid</h1>
    <div class="sub">Terhubung ke server NanoHTTPD lewat Wi-Fi lokal</div>
    <div class="card">
      <h2>1. Alamat Perangkat & Auto-Start</h2>
      <label for="baseUrl">URL Server Android</label>
      <input id="baseUrl" type="text" />
      <label for="autoStartSelect">Auto-Start Saat TV Menyala</label>
      <select id="autoStartSelect" onchange="saveAutoStart()">
        <option value="true">Aktif</option>
        <option value="false">Nonaktif</option>
      </select>
      <div class="row"><button type="button" class="sec" onclick="loadSettings()">Ambil Data Saat Ini</button></div>
    </div>
    <div class="card">
      <h2>2. Profil & Running Text</h2>
      <label for="mosque">Nama Masjid</label><input id="mosque" type="text" />
      <div class="grid-2">
        <div><label for="location">Lokasi / Kota</label><input id="location" type="text" /></div>
        <div><label for="timezone">Zona Waktu</label><input id="timezone" type="text" /></div>
      </div>
      <label for="text">Teks Berjalan (Running Text)</label><textarea id="text"></textarea>
    </div>
    <div class="card">
      <h2>3. Jadwal Waktu (HH:MM)</h2>
      <div class="grid-2">
        <div><label for="t_Subuh">Subuh</label><input id="t_Subuh" type="time" /></div>
        <div><label for="t_Syuruq">Syuruq</label><input id="t_Syuruq" type="time" /></div>
        <div><label for="t_Dzuhur">Dzuhur</label><input id="t_Dzuhur" type="time" /></div>
        <div><label for="t_Ashar">Ashar</label><input id="t_Ashar" type="time" /></div>
        <div><label for="t_Maghrib">Maghrib</label><input id="t_Maghrib" type="time" /></div>
        <div><label for="t_Isya">Isya</label><input id="t_Isya" type="time" /></div>
      </div>
    </div>
    <div class="card">
      <h2>4. Iqamah & Offset (Menit)</h2>
      <div class="grid-3">
        <div><label for="iq_Subuh">Iqamah Subuh</label><input id="iq_Subuh" type="number" /></div>
        <div><label for="iq_Dzuhur">Iqamah Dzuhur</label><input id="iq_Dzuhur" type="number" /></div>
        <div><label for="iq_Ashar">Iqamah Ashar</label><input id="iq_Ashar" type="number" /></div>
        <div><label for="iq_Maghrib">Iqamah Maghrib</label><input id="iq_Maghrib" type="number" /></div>
        <div><label for="iq_Isya">Iqamah Isya</label><input id="iq_Isya" type="number" /></div>
      </div>
      <div class="grid-3">
        <div><label for="off_Subuh">Offset Subuh</label><input id="off_Subuh" type="number" /></div>
        <div><label for="off_Dzuhur">Offset Dzuhur</label><input id="off_Dzuhur" type="number" /></div>
        <div><label for="off_Ashar">Offset Ashar</label><input id="off_Ashar" type="number" /></div>
        <div><label for="off_Maghrib">Offset Maghrib</label><input id="off_Maghrib" type="number" /></div>
        <div><label for="off_Isya">Offset Isya</label><input id="off_Isya" type="number" /></div>
      </div>
      <div class="row"><button type="button" onclick="saveSettings()">Simpan ke Perangkat</button></div>
      <div id="status" class="status">Siap digunakan.</div>
    </div>
  </div>
  <script>
    const PRAYERS = ['Subuh', 'Dzuhur', 'Ashar', 'Maghrib', 'Isya'];
    const ALL_TIMES = ['Subuh', 'Syuruq', 'Dzuhur', 'Ashar', 'Maghrib', 'Isya'];
    const urlInput = document.getElementById('baseUrl');
    const autoSelect = document.getElementById('autoStartSelect');
    const statusEl = document.getElementById('status');
    urlInput.value = (location.protocol.startsWith('http') && location.host) ? location.origin : 'http://192.168.1.10:8081';
    const baseUrl = () => urlInput.value.trim().replace(/\/+$/, '');
    const setStatus = msg => { statusEl.textContent = msg; };
    function fillForm(cfg) {
      document.getElementById('mosque').value = cfg.mosque || '';
      document.getElementById('location').value = cfg.location || '';
      document.getElementById('timezone').value = cfg.timezone || 'Asia/Jakarta';
      document.getElementById('text').value = cfg.text || '';
      const times = cfg.times || {};
      ALL_TIMES.forEach(k => { document.getElementById('t_' + k).value = times[k] || ''; });
      const iq = cfg.iqamah || {}, off = cfg.offset || {};
      PRAYERS.forEach(k => {
        document.getElementById('iq_' + k).value = iq[k] ?? 10;
        document.getElementById('off_' + k).value = off[k] ?? 0;
      });
    }
    function buildPayload() {
      const times = {}, iqamah = {}, offset = {};
      ALL_TIMES.forEach(k => { times[k] = document.getElementById('t_' + k).value || '00:00'; });
      PRAYERS.forEach(k => {
        iqamah[k] = Number(document.getElementById('iq_' + k).value || 0);
        offset[k] = Number(document.getElementById('off_' + k).value || 0);
      });
      return {
        mosque: document.getElementById('mosque').value.trim(),
        location: document.getElementById('location').value.trim(),
        timezone: document.getElementById('timezone').value.trim() || 'Asia/Jakarta',
        text: document.getElementById('text').value,
        times, iqamah, offset
      };
    }
    async function loadAutoStart() {
      try {
        const res = await fetch(baseUrl() + '/api/autostart', { cache: 'no-store' });
        if (res.ok) {
          const data = await res.json();
          autoSelect.value = String(Boolean(data.enabled));
        }
      } catch (_) {}
    }
    async function saveAutoStart() {
      setStatus('Menyimpan status Auto-Start...');
      try {
        const enabled = autoSelect.value === 'true';
        const res = await fetch(baseUrl() + '/api/autostart', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ enabled })
        });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        setStatus('Auto-Start diatur ke: ' + (enabled ? 'Aktif' : 'Nonaktif'));
      } catch (e) { setStatus('Gagal menyimpan Auto-Start: ' + e.message); }
    }
    async function loadSettings() {
      setStatus('Mengambil data...');
      try {
        await loadAutoStart();
        const res = await fetch(baseUrl() + '/api/settings', { cache: 'no-store' });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        fillForm(await res.json());
        setStatus('Data berhasil dimuat.');
      } catch (e) { setStatus('Gagal memuat: ' + e.message); }
    }
    async function saveSettings() {
      setStatus('Menyimpan...');
      try {
        const res = await fetch(baseUrl() + '/api/settings', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(buildPayload())
        });
        if (!res.ok) throw new Error('HTTP ' + res.status);
        setStatus('Pengaturan tersimpan ke settings.json dan disinkronkan ke TV!');
      } catch (e) { setStatus('Gagal menyimpan: ' + e.message); }
    }
    loadAutoStart();
  </script>
</body>
</html>
""".trimIndent()
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            try {
                val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                val autoStartEnabled = prefs.getBoolean(MainActivity.KEY_AUTO_START_ENABLED, true)
                if (!autoStartEnabled) return

                val launchIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
                context.startActivity(launchIntent)
            } catch (_: Exception) {
            }
        }
    }
}
