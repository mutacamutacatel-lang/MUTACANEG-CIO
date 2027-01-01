package com.mutacanegocio.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Handler
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.integration.android.IntentIntegrator
import org.json.JSONObject

/**
 * Casca nativa do MUTACANEGOCIO 1.7.14.
 * Carrega o index.html dos assets SEM o alterar e expoe a ponte
 * AndroidQR (SMS, SIM, assinatura, mesh, QR, ficheiros).
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var mesh: MeshManager
    private lateinit var bridge: Bridge
    private var paginaPronta = false
    @Volatile private var backDispatchPending = false
    private var jsonPendente: Pair<String, String>? = null
    private var escolherFicheiro: ValueCallback<Array<Uri>>? = null
    private var mutacaSimBridge: MutacaSimBridge? = null
    private var mutacaCallBridge: MutacaCallBridge? = null

    /** Executa JS na pagina, sempre na thread principal. */
    fun js(codigo: String) {
        runOnUiThread {
            try { if (::web.isInitialized) web.evaluateJavascript(codigo, null) } catch (e: Throwable) {}
        }
    }

    fun pedirPermissoes(permissoes: Array<String>, codigo: Int) {
        runOnUiThread {
            val emFalta = permissoes.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (emFalta.isNotEmpty()) {
                ActivityCompat.requestPermissions(this, emFalta.toTypedArray(), codigo)
            }
        }
    }

    /** Chamada normal da operadora; tenta terminar automaticamente após 2 segundos. */
    fun iniciarChamada(numero: String): String {
        val digits = numero.filter { it.isDigit() }
        if (digits.length !in 7..15) return "INVALID_NUMBER"
        val tel = when {
            numero.trim().startsWith("+") -> "+$digits"
            digits.length == 9 -> "+244$digits"
            digits.startsWith("244") -> "+$digits"
            else -> "+$digits"
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) {
            pedirPermissoes(arrayOf(Manifest.permission.READ_PHONE_STATE), COD_SIM)
            return "SIM_PERMISSION_REQUIRED"
        }
        val subscriptions = try {
            @Suppress("MissingPermission")
            getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList.orEmpty()
        } catch (_: Throwable) { emptyList() }
        if (subscriptions.isEmpty()) return "NO_SIM"

        val hasCoverage = try {
            subscriptions.any { info ->
                val tm = getSystemService(TelephonyManager::class.java)
                    ?.createForSubscriptionId(info.subscriptionId)
                tm != null &&
                    tm.simState == TelephonyManager.SIM_STATE_READY &&
                    tm.networkOperator.isNotBlank()
            }
        } catch (_: Throwable) { false }
        if (!hasCoverage) return "NO_COVERAGE"

        val telecom = getSystemService(TelecomManager::class.java)
        if (try { telecom?.isInCall == true } catch (_: Throwable) { false }) return "CALL_BUSY"
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED) {
            pedirPermissoes(arrayOf(Manifest.permission.CALL_PHONE), COD_CALL)
            return "PERMISSION_REQUIRED"
        }

        return try {
            startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(tel))))
            Handler(Looper.getMainLooper()).postDelayed({
                val terminou = try {
                    val gestor = getSystemService(TelecomManager::class.java)
                    if (gestor?.isInCall == true) gestor.endCall() else true
                } catch (_: Throwable) { false }
                js("try{window.__mcbCallAutoEndResult&&window.__mcbCallAutoEndResult(" +
                    terminou.toString() + ")}catch(e){}")
            }, 2000L)
            "STARTED"
        } catch (_: SecurityException) { "PERMISSION_REQUIRED" }
          catch (_: Throwable) { "CALL_FAILED" }
    }

    fun iniciarScan() {
        runOnUiThread {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
                pedirPermissoes(arrayOf(Manifest.permission.CAMERA), COD_CAMERA)
                return@runOnUiThread
            }
            try {
                IntentIntegrator(this)
                    .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    .setPrompt("Leia o código QR do produto")
                    .setBeepEnabled(false)
                    .initiateScan()
            } catch (e: Throwable) {}
        }
    }

    fun abrirImportador() {
        runOnUiThread {
            try {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain"))
                }
                @Suppress("DEPRECATION") startActivityForResult(i, COD_IMPORTAR)
            } catch (e: Throwable) {}
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this)
        web.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(web)

        mesh = MeshManager(applicationContext, { codigo -> js(codigo) }) {
            pedirPermissoes(permissoesMesh(), COD_MESH)
        }
        bridge = Bridge(this, { codigo -> js(codigo) }, mesh)

        val s: WebSettings = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = true
        s.allowContentAccess = true
        @Suppress("DEPRECATION") s.allowFileAccessFromFileURLs = true
        @Suppress("DEPRECATION") s.allowUniversalAccessFromFileURLs = true
        s.javaScriptCanOpenWindowsAutomatically = true
        s.setSupportMultipleWindows(false)
        s.mediaPlaybackRequiresUserGesture = false
        s.cacheMode = WebSettings.LOAD_DEFAULT
        s.setGeolocationEnabled(false) // MUTACABIZ nao recolhe nem solicita GPS
        s.loadsImagesAutomatically = true
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.textZoom = 100

        // A mesma ponte com todos os nomes que o index.html procura.
        web.addJavascriptInterface(bridge, "AndroidQR")
        mutacaSimBridge = MutacaSimBridge.register(this, web)
        mutacaCallBridge = MutacaCallBridge(this, web)
        web.addJavascriptInterface(mutacaCallBridge!!, "MutacaCall")
        web.addJavascriptInterface(mutacaCallBridge!!, "MutacaSMS")
        web.addJavascriptInterface(bridge, "MutacaNative")
        web.addJavascriptInterface(bridge, "Android")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean {
                val url = req?.url?.toString() ?: return false
                return abrirForaSePreciso(url)
            }

            @Deprecated("compatibilidade")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return abrirForaSePreciso(url ?: return false)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                paginaPronta = true
                entregarJsonPendente()
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                try { request?.grant(request.resources) } catch (e: Throwable) {}
            }

            override fun onShowFileChooser(
                view: WebView?, callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                escolherFicheiro?.onReceiveValue(null)
                escolherFicheiro = callback
                return try {
                    val i = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    }
                    @Suppress("DEPRECATION") startActivityForResult(i, COD_FICHEIRO)
                    true
                } catch (e: Throwable) {
                    escolherFicheiro = null; false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // A app e uma SPA: o historico principal e NAVSTACK no index.html.
                // Primeiro deixar o proprio sistema fechar modais/paginas; so depois
                // recorrer ao historico real do WebView.
                if (backDispatchPending) return
                backDispatchPending = true
                if (!paginaPronta) {
                    backDispatchPending = false
                    if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
                    return
                }
                web.evaluateJavascript(
                    "(function(){try{if(typeof window.deviceBack==='function'){var r=window.deviceBack();return r===false?'FALLBACK':'HANDLED';}return 'FALLBACK';}catch(e){return 'FALLBACK';}})()"
                ) { result ->
                    backDispatchPending = false
                    if (result == "\"FALLBACK\"" || result == "null") {
                        if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
                    }
                }
            }
        })

        tratarIntentJson(intent)
        if (savedInstanceState == null) {
            web.loadUrl("file:///android_asset/index.html")
        } else {
            web.restoreState(savedInstanceState)
        }
    }

    private fun abrirForaSePreciso(url: String): Boolean {
        val u = url.lowercase()
        val externo = u.startsWith("tel:") || u.startsWith("sms:") || u.startsWith("smsto:") ||
            u.startsWith("mailto:") || u.startsWith("geo:") || u.startsWith("whatsapp:") ||
            u.contains("google.com/maps") || u.contains("maps.app.goo.gl") ||
            u.contains("wa.me/") || u.contains("api.whatsapp.com")
        if (!externo) return false
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))); true
        } catch (e: Throwable) { true }
    }

    private fun permissoesMesh(): Array<String> {
        val lista = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            lista.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            lista.add(Manifest.permission.BLUETOOTH_CONNECT)
            lista.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= 33) lista.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        return lista.toTypedArray()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        tratarIntentJson(intent)
        entregarJsonPendente()
    }

    private fun tratarIntentJson(intent: Intent?) {
        if (intent == null) return
        try {
            val uri: Uri? = when (intent.action) {
                Intent.ACTION_VIEW -> intent.data
                Intent.ACTION_SEND -> {
                    if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                }
                else -> null
            }
            if (uri != null) {
                val texto = contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                if (!texto.isNullOrBlank()) {
                    jsonPendente = texto to (uri.lastPathSegment ?: "ficheiro.json")
                }
            } else if (intent.action == Intent.ACTION_SEND) {
                val texto = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!texto.isNullOrBlank() && texto.trimStart().startsWith("{")) {
                    jsonPendente = texto to "partilhado.json"
                }
            }
        } catch (e: Throwable) {}
    }

    private fun entregarJsonPendente() {
        val pendente = jsonPendente ?: return
        if (!paginaPronta) return
        jsonPendente = null
        js("try{window.onNativeJsonOpened&&window.onNativeJsonOpened(" +
            JSONObject.quote(pendente.first) + "," + JSONObject.quote(pendente.second) + ")}catch(e){}")
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        mutacaSimBridge?.onRequestPermissionsResult(requestCode, grantResults)
        mutacaCallBridge?.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val concedido = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
        if (requestCode == COD_CAMERA && concedido) iniciarScan()
        if (requestCode == COD_CALL) {
            js(if (concedido) "try{window.__mcbCallPermissionResult&&window.__mcbCallPermissionResult(true)}catch(e){}"
               else "try{window.__mcbCallPermissionResult&&window.__mcbCallPermissionResult(false)}catch(e){}")
        }
    }

    @Deprecated("compatibilidade com IntentIntegrator e file chooser")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val qr = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)
        if (qr != null) {
            val conteudo = qr.contents
            if (!conteudo.isNullOrEmpty()) {
                js("try{window.onNativeQrResult&&window.onNativeQrResult(" +
                    JSONObject.quote(conteudo) + ")}catch(e){}")
            }
            return
        }
        when (requestCode) {
            COD_FICHEIRO -> {
                val uris = if (resultCode == Activity.RESULT_OK && data?.data != null) {
                    arrayOf(data.data!!)
                } else null
                escolherFicheiro?.onReceiveValue(uris)
                escolherFicheiro = null
            }
            COD_IMPORTAR -> {
                if (resultCode == Activity.RESULT_OK && data?.data != null) {
                    try {
                        val texto = contentResolver.openInputStream(data.data!!)
                            ?.bufferedReader()?.readText()
                        if (!texto.isNullOrBlank()) {
                            jsonPendente = texto to (data.data!!.lastPathSegment ?: "backup.json")
                            entregarJsonPendente()
                        }
                    } catch (e: Throwable) {}
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        try { web.saveState(outState) } catch (e: Throwable) {}
    }

    override fun onPause() {
        super.onPause()
        try { web.onPause() } catch (e: Throwable) {}
    }

    override fun onResume() {
        super.onResume()
        try { web.onResume() } catch (e: Throwable) {}
        // Ao regressar das Definições, actualizar imediatamente o estado SIM.
        try { mutacaSimBridge?.onHostResume() } catch (e: Throwable) {}
    }

    companion object {
        const val COD_SMS = 102
        const val COD_SIM = 103
        const val COD_MESH = 104
        const val COD_CAMERA = 105
        const val COD_FICHEIRO = 106
        const val COD_IMPORTAR = 107
        const val COD_CALL = 109
    }
}
