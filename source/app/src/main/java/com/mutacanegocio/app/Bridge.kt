package com.mutacanegocio.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Ponte nativa exposta ao index.html como AndroidQR (e tambem
 * MutacaSIM / MutacaNative / Android, o mesmo objecto).
 * So expoe o necessario a MUTACA-BIZ: GPS do dispositivo, SMS de
 * confirmacao, numeros do SIM, assinatura da app e transporte mesh.
 * Nenhum dado fora da MUTACA-BIZ e lido nem enviado.
 */
class Bridge(
    private val activity: MainActivity,
    private val js: (String) -> Unit,
    private val mesh: MeshManager
) {
    @Volatile var ultimaLocalizacao: Location? = null
    @Volatile private var localizacaoPendente = false

    private fun temPermissao(p: String): Boolean =
        ContextCompat.checkSelfPermission(activity, p) == PackageManager.PERMISSION_GRANTED

    // ---------- identidade do dispositivo / da app ----------
    @JavascriptInterface fun getContractVersion(): String = "1.7.9"

    @JavascriptInterface fun getDeviceId(): String =
        Settings.Secure.getString(activity.contentResolver, Settings.Secure.ANDROID_ID) ?: ""

    @JavascriptInterface fun getBuildNumber(): String = Build.DISPLAY ?: ""

    /** SHA-256 do certificado de assinatura: so o APK original o tem. */
    @JavascriptInterface fun getAppSignature(): String {
        return try {
            val pm = activity.packageManager
            val bytes: ByteArray = if (Build.VERSION.SDK_INT >= 28) {
                val info = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo.apkContentsSigners[0].toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION") info.signatures[0].toByteArray()
            }
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) { "" }
    }

    // ---------- SIM / operadora ----------
    @JavascriptInterface fun getSimNumbers(): String {
        if (!temPermissao(Manifest.permission.READ_PHONE_NUMBERS) &&
            !temPermissao(Manifest.permission.READ_PHONE_STATE)) {
            activity.pedirPermissoes(
                arrayOf(Manifest.permission.READ_PHONE_NUMBERS, Manifest.permission.READ_PHONE_STATE),
                MainActivity.COD_SIM
            )
            return ""
        }
        val numeros = linkedSetOf<String>()
        try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            sm?.activeSubscriptionInfoList?.forEach { info ->
                val n = info.number?.trim().orEmpty()
                if (n.isNotEmpty()) numeros.add(n)
            }
        } catch (e: Throwable) {}
        try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            @Suppress("MissingPermission")
            val n = tm?.line1Number?.trim().orEmpty()
            if (n.isNotEmpty()) numeros.add(n)
        } catch (e: Throwable) {}
        return numeros.joinToString(";")
    }

    @JavascriptInterface fun getSimNumber(): String = getSimNumbers().substringBefore(";")

    @JavascriptInterface fun getSimCountryIso(): String {
        return try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            (tm?.simCountryIso ?: tm?.networkCountryIso ?: "").uppercase()
        } catch (e: Throwable) { "" }
    }

    @JavascriptInterface fun getNetworkOperator(): String {
        return try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            tm?.networkOperatorName ?: tm?.simOperatorName ?: ""
        } catch (e: Throwable) { "" }
    }

    // ---------- SMS de confirmacao (6 digitos) ----------
    @JavascriptInterface fun sendSms(numero: String, texto: String): Boolean {
        if (!temPermissao(Manifest.permission.SEND_SMS)) {
            activity.pedirPermissoes(arrayOf(Manifest.permission.SEND_SMS), MainActivity.COD_SMS)
            return false
        }
        return try {
            val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
                activity.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION") SmsManager.getDefault()
            }
            val partes = sms.divideMessage(texto)
            sms.sendMultipartTextMessage(numero, null, partes, null, null)
            true
        } catch (e: Throwable) { false }
    }
    @JavascriptInterface fun sendSMS(numero: String, texto: String): Boolean = sendSms(numero, texto)
    @JavascriptInterface fun enviarSms(numero: String, texto: String): Boolean = sendSms(numero, texto)

    // ---------- GPS real do dispositivo ----------
    private fun ehSimulada(loc: Location): Boolean =
        if (Build.VERSION.SDK_INT >= 31) loc.isMock
        else @Suppress("DEPRECATION") loc.isFromMockProvider

    private fun entregarLocalizacao(loc: Location?) {
        if (loc == null) {
            js("try{window.__mcbLocalizacaoNativa&&window.__mcbLocalizacaoNativa(null)}catch(e){}")
            return
        }
        ultimaLocalizacao = loc
        val o = JSONObject()
            .put("lat", loc.latitude).put("lng", loc.longitude)
            .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
            .put("ts", loc.time).put("mock", ehSimulada(loc))
            .put("provider", loc.provider ?: "")
        js("try{window.__mcbLocalizacaoNativa&&window.__mcbLocalizacaoNativa(" +
            JSONObject.quote(o.toString()) + ")}catch(e){}")
    }

    /**
     * Le a localizacao REAL do Android (FusedLocation) e devolve por
     * window.__mcbLocalizacaoNativa(json), incluindo mock=true quando
     * e GPS simulado. E isto que faz o mapa achar o dispositivo activo
     * mesmo quando o WebView nao entrega geolocation.
     */
    @JavascriptInterface fun requestLocation(): Boolean {
        if (!temPermissao(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !temPermissao(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            localizacaoPendente = true
            activity.pedirPermissoes(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                MainActivity.COD_GPS
            )
            return true
        }
        return try {
            val cliente = LocationServices.getFusedLocationProviderClient(activity)
            @Suppress("MissingPermission")
            cliente.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                .addOnSuccessListener { loc ->
                    if (loc != null) entregarLocalizacao(loc)
                    else {
                        @Suppress("MissingPermission")
                        cliente.lastLocation
                            .addOnSuccessListener { ultima -> entregarLocalizacao(ultima) }
                            .addOnFailureListener { entregarLocalizacao(null) }
                    }
                }
                .addOnFailureListener { entregarLocalizacao(null) }
            true
        } catch (e: Throwable) { entregarLocalizacao(null); true }
    }

    @JavascriptInterface fun getCurrentLocation(): Boolean = requestLocation()

    fun aoConcederLocalizacao() {
        if (localizacaoPendente) { localizacaoPendente = false; requestLocation() }
    }

    @JavascriptInterface fun getLastKnownLocation(): String {
        val loc = ultimaLocalizacao ?: return ""
        return JSONObject()
            .put("lat", loc.latitude).put("lng", loc.longitude)
            .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
            .put("ts", loc.time).put("mock", ehSimulada(loc))
            .put("provider", loc.provider ?: "").toString()
    }

    @JavascriptInterface fun isMockLocation(): Boolean =
        ultimaLocalizacao?.let { ehSimulada(it) } ?: false
    @JavascriptInterface fun isLocationMocked(): Boolean = isMockLocation()
    @JavascriptInterface fun isMock(): Boolean = isMockLocation()

    // ---------- mapa / links externos ----------
    @JavascriptInterface fun openMap(lat: Double, lng: Double, rotulo: String): Boolean {
        val q = Uri.encode("$lat,$lng($rotulo)")
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$q"))
            .setPackage("com.google.android.apps.maps")
        return try {
            activity.startActivity(geo); true
        } catch (e: Throwable) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lng")))
                true
            } catch (e2: Throwable) { false }
        }
    }

    @JavascriptInterface fun openExternal(url: String): Boolean {
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))); true
        } catch (e: Throwable) { false }
    }

    // ---------- QR ----------
    @JavascriptInterface fun scan() { activity.iniciarScan() }

    @JavascriptInterface fun generateQr(texto: String): String {
        return try {
            val matriz = QRCodeWriter().encode(texto, BarcodeFormat.QR_CODE, 512, 512)
            val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.RGB_565)
            for (x in 0 until 512) for (y in 0 until 512) {
                bmp.setPixel(x, y, if (matriz[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            }
            val saida = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, saida)
            "data:image/png;base64," + Base64.encodeToString(saida.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) { "" }
    }

    // ---------- ficheiros ----------
    private fun guardarMediaStore(pasta: String, nome: String, mime: String, bytes: ByteArray): Boolean {
        return try {
            val resolver = activity.contentResolver
            val coleccao = if (Build.VERSION.SDK_INT >= 29)
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Files.getContentUri("external")
            var uri: Uri? = null
            if (Build.VERSION.SDK_INT >= 29) {
                resolver.query(
                    coleccao, arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
                        MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    arrayOf(nome, pasta + "/"), null
                )?.use { c -> if (c.moveToFirst()) uri = Uri.withAppendedPath(coleccao, c.getLong(0).toString()) }
            }
            if (uri == null) {
                val valores = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, nome)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, pasta + "/")
                }
                uri = resolver.insert(coleccao, valores)
            }
            val destino = uri ?: return false
            resolver.openOutputStream(destino, "wt")?.use { it.write(bytes) } ?: return false
            true
        } catch (e: Throwable) { false }
    }

    @JavascriptInterface fun saveDownload(nome: String, mime: String, base64: String): Boolean {
        val bytes = try { Base64.decode(base64, Base64.DEFAULT) } catch (e: Throwable) { return false }
        if (guardarMediaStore(Environment.DIRECTORY_DOWNLOADS, nome, mime, bytes)) return true
        return try {
            val f = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), nome)
            f.writeBytes(bytes); true
        } catch (e: Throwable) { false }
    }

    @JavascriptInterface fun saveDocument(nome: String, mime: String, base64: String): Boolean {
        val bytes = try { Base64.decode(base64, Base64.DEFAULT) } catch (e: Throwable) { return false }
        return guardarMediaStore(Environment.DIRECTORY_DOCUMENTS, nome, mime, bytes)
    }

    @JavascriptInterface fun shareFile(nome: String, mime: String, base64: String, pacote: String): Boolean {
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val f = File(activity.cacheDir, nome)
            f.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", f)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (pacote.isNotBlank()) setPackage(pacote)
            }
            try {
                activity.startActivity(intent)
            } catch (e: Throwable) {
                intent.setPackage(null)
                activity.startActivity(Intent.createChooser(intent, nome))
            }
            true
        } catch (e: Throwable) { false }
    }

    @JavascriptInterface fun exportBackup(dados: String): Boolean =
        guardarMediaStore(Environment.DIRECTORY_DOWNLOADS, "BACKUP_MUTACANEGOCIO.json",
            "application/json", dados.toByteArray(Charsets.UTF_8))

    @JavascriptInterface fun importBackup() { activity.abrirImportador() }

    // ---------- marca de restricao (100% silenciosa) ----------
    @JavascriptInterface fun guardarMarcaSegura(json: String): Boolean {
        return try {
            guardarMediaStore(Environment.DIRECTORY_DOCUMENTS, "MUTACA_MARCA.txt",
                "text/plain", json.toByteArray(Charsets.UTF_8))
        } catch (e: Throwable) { false }
    }
    @JavascriptInterface fun guardarMarca(json: String): Boolean = guardarMarcaSegura(json)

    @JavascriptInterface fun lerMarcaSegura(): String {
        return try {
            val resolver = activity.contentResolver
            val coleccao = if (Build.VERSION.SDK_INT >= 29)
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Files.getContentUri("external")
            var melhor: JSONObject? = null
            resolver.query(
                coleccao,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                arrayOf("MUTACA_MARCA%"), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val uri = Uri.withAppendedPath(coleccao, c.getLong(0).toString())
                    val texto = try {
                        resolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                    } catch (e: Throwable) { "" }
                    val o = try { JSONObject(texto) } catch (e: Throwable) { null } ?: continue
                    melhor = fundirMarca(melhor, o)
                }
            }
            melhor?.toString() ?: ""
        } catch (e: Throwable) { "" }
    }
    @JavascriptInterface fun lerMarca(): String = lerMarcaSegura()

    private fun fundirMarca(a: JSONObject?, b: JSONObject): JSONObject {
        if (a == null) return b
        if (b.optLong("vg", 0) > a.optLong("vg", 0)) a.put("vg", b.optLong("vg", 0))
        val trialA = a.optJSONObject("trial"); val trialB = b.optJSONObject("trial")
        if (trialB != null && (trialA == null ||
                trialB.optLong("start", Long.MAX_VALUE) < trialA.optLong("start", Long.MAX_VALUE))) {
            a.put("trial", trialB)
        }
        if (!a.has("trialReq") && b.has("trialReq")) a.put("trialReq", b.opt("trialReq"))
        return a
    }

    // ---------- mesh (transporte) ----------
    @JavascriptInterface fun meshConfigure(companyId: String, meshKey: String, role: String) {
        mesh.configure(companyId, meshKey, role)
    }
    @JavascriptInterface fun meshSendSale(json: String) { mesh.send(json) }
    @JavascriptInterface fun meshAckSale(id: String) { mesh.ack(id) }
    @JavascriptInterface fun meshStop() { mesh.stop() }
    @JavascriptInterface fun startBackgroundService() { MeshService.arrancar(activity) }

    @JavascriptInterface fun exitApp() { activity.runOnUiThread { activity.finishAffinity() } }
}
