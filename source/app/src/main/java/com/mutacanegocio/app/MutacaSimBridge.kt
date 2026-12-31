package com.mutacanegocio.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ponte SIM independente. A autorização é pedida uma vez ao abrir o formulário;
 * recusas podem ser repetidas e recusas permanentes encaminham para Definições.
 */
class MutacaSimBridge private constructor(
    private val activity: AppCompatActivity,
    private val webView: WebView
) {
    @Volatile private var pedidoIniciado = false
    private val prefs by lazy {
        activity.getSharedPreferences("mutaca_sim_permissions", Context.MODE_PRIVATE)
    }

    companion object {
        fun register(activity: AppCompatActivity, webView: WebView): MutacaSimBridge {
            val bridge = MutacaSimBridge(activity, webView)
            webView.addJavascriptInterface(bridge, "MutacaSIM")
            return bridge
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) arrayOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS
        ) else arrayOf(Manifest.permission.READ_PHONE_STATE)

    @JavascriptInterface
    fun hasSimPermission(): Boolean = requiredPermissions().all { granted(it) }

    @JavascriptInterface
    fun getSimPermissionStatus(): String {
        val missing = requiredPermissions().filterNot { granted(it) }
        if (missing.isEmpty()) return "GRANTED"
        val permanent = missing.any {
            prefs.getBoolean("asked_$it", false) &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
        }
        return if (permanent) "SETTINGS_REQUIRED" else "DENIED"
    }

    /** Chamado pelo botão de autorização; nunca fica bloqueado após uma recusa. */
    @JavascriptInterface
    fun requestSimPermission(): Boolean {
        if (hasSimPermission()) {
            notifyReady()
            return true
        }
        synchronized(this) {
            if (pedidoIniciado) return false
            val missing = requiredPermissions().filterNot { granted(it) }
            val permanent = missing.any {
                prefs.getBoolean("asked_$it", false) &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
            }
            if (permanent) {
                openSettings()
                return false
            }
            pedidoIniciado = true
            missing.forEach { prefs.edit().putBoolean("asked_$it", true).apply() }
            activity.runOnUiThread {
                try {
                    ActivityCompat.requestPermissions(
                        activity, missing.toTypedArray(), MainActivity.COD_SIM
                    )
                } catch (_: Throwable) {
                    pedidoIniciado = false
                    notifyReady()
                }
            }
        }
        return false
    }

    @JavascriptInterface
    fun openSimPermissionSettings() {
        openSettings()
    }

    private fun openSettings() {
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + activity.packageName)
                ))
            } catch (_: Throwable) {}
        }
    }

    @JavascriptInterface
    fun getSimNumbers(): String {
        if (!hasSimPermission()) return ""
        return readNumbers().joinToString(",")
    }

    @JavascriptInterface
    fun getSimNumber(): String = getSimNumbers().substringBefore(",")

    @JavascriptInterface
    fun getSimPhoneNumber(): String = getSimNumber()

    @JavascriptInterface
    fun getLine1Number(): String = getSimNumber()

    @JavascriptInterface
    fun getSimCountryIso(): String = try {
        val tm = activity.getSystemService(TelephonyManager::class.java)
        (tm?.simCountryIso ?: tm?.networkCountryIso ?: "").uppercase()
    } catch (_: Throwable) { "" }

    @JavascriptInterface
    fun getNetworkOperator(): String = try {
        val tm = activity.getSystemService(TelephonyManager::class.java)
        tm?.networkOperatorName ?: tm?.simOperatorName ?: ""
    } catch (_: Throwable) { "" }

    @JavascriptInterface
    fun getSimDetails(): String {
        val arr = JSONArray()
        if (!hasSimPermission()) return arr.toString()
        try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            val list = sm?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
            list.forEach { info ->
                arr.put(JSONObject()
                    .put("slot", info.simSlotIndex + 1)
                    .put("number", readNumberFor(info))
                    .put("countryIso", info.countryIso ?: "")
                    .put("carrier", info.carrierName?.toString() ?: ""))
            }
        } catch (_: Throwable) {}
        return arr.toString()
    }

    private fun readNumbers(): List<String> {
        // Preservar a ordem física dos cartões: SIM 1 antes de SIM 2.
        val found = LinkedHashSet<String>()
        try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            val list = sm?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
            for (info in list) {
                val number = readNumberFor(info)
                if (number.isNotEmpty()) found.add(number)
            }
        } catch (_: Throwable) {}

        // Alguns fabricantes não expõem a lista de subscrições apesar da permissão.
        // Tentar também a linha predefinida como último recurso, sem duplicar.
        try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            @Suppress("MissingPermission")
            normalize(tm?.line1Number).takeIf { it.isNotEmpty() }?.let { found.add(it) }
        } catch (_: Throwable) {}
        return found.toList()
    }

    private fun readNumberFor(info: SubscriptionInfo): String {
        val subId = info.subscriptionId
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val sm = activity.getSystemService(SubscriptionManager::class.java)
                @Suppress("NewApi", "MissingPermission")
                normalize(sm?.getPhoneNumber(subId)).takeIf { it.isNotEmpty() }?.let { return it }
            } catch (_: Throwable) {}
        } else {
            try {
                @Suppress("DEPRECATION", "MissingPermission")
                normalize(info.number).takeIf { it.isNotEmpty() }?.let { return it }
            } catch (_: Throwable) {}
        }
        try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            @Suppress("MissingPermission")
            normalize(tm?.createForSubscriptionId(subId)?.line1Number)
                .takeIf { it.isNotEmpty() }?.let { return it }
        } catch (_: Throwable) {}
        return ""
    }

    private fun normalize(raw: String?): String {
        var value = raw?.trim().orEmpty()
        if (value.isEmpty()) return ""
        value = value.replace(Regex("[\\s().-]"), "")
        if (value.startsWith("00")) value = "+" + value.drop(2)
        val digits = value.filter { it.isDigit() }
        if (digits.length !in 7..15) return ""
        return (if (value.startsWith("+")) "+" else "") + digits
    }

    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != MainActivity.COD_SIM) return
        pedidoIniciado = false
        notifyReady()
    }

    fun onHostResume() {
        // Reavaliar o estado mesmo depois de o utilizador negar ou alterar
        // permissões nas Definições; o formulário actualiza o painel sem reiniciar.
        notifyReady()
    }

    private fun notifyReady() {
        activity.runOnUiThread {
            try {
                webView.evaluateJavascript(
                    "try{if(typeof window.__mcbSimPronto==='function')window.__mcbSimPronto()}catch(e){}",
                    null
                )
            } catch (_: Throwable) {}
        }
    }
}
