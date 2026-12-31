package com.mutacanegocio.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ponte SIM isolada. Não substitui nem altera AndroidQR/Bridge.
 * O Android/operador pode não expor MSISDN; nesse caso devolve "".
 */
class MutacaSimBridge private constructor(
    private val activity: AppCompatActivity,
    private val webView: WebView
) {
    @Volatile private var pedidoIniciado = false
    @Volatile private var pedidoConcluido = false

    companion object {
        fun register(activity: AppCompatActivity, webView: WebView): MutacaSimBridge {
            val bridge = MutacaSimBridge(activity, webView)
            webView.addJavascriptInterface(bridge, "MutacaSIM")
            return bridge
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    @JavascriptInterface
    fun hasSimPermission(): Boolean =
        granted(Manifest.permission.READ_PHONE_STATE) &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                granted(Manifest.permission.READ_PHONE_NUMBERS))

    @JavascriptInterface
    fun requestSimPermission(): Boolean {
        if (hasSimPermission()) return true
        synchronized(this) {
            if (pedidoIniciado || pedidoConcluido) return false
            pedidoIniciado = true
            activity.runOnUiThread {
                try {
                    androidx.core.app.ActivityCompat.requestPermissions(
                        activity,
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            arrayOf(
                                Manifest.permission.READ_PHONE_NUMBERS,
                                Manifest.permission.READ_PHONE_STATE
                            )
                        } else {
                            arrayOf(Manifest.permission.READ_PHONE_STATE)
                        },
                        MainActivity.COD_SIM
                    )
                } catch (_: Throwable) {
                    pedidoConcluido = true
                    notifyReady()
                }
            }
        }
        return false
    }

    @JavascriptInterface
    fun getSimNumbers(): String {
        if (!hasSimPermission()) {
            requestSimPermission()
            return ""
        }
        return readNumbers().joinToString(",")
    }

    @JavascriptInterface
    fun getSimNumber(): String = getSimNumbers().substringBefore(",")

    @JavascriptInterface
    fun getSimPhoneNumber(): String = getSimNumber()

    @JavascriptInterface
    fun getLine1Number(): String = getSimNumber()

    @JavascriptInterface
    fun getSimCountryIso(): String {
        return try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            (tm?.simCountryIso ?: tm?.networkCountryIso ?: "").uppercase()
        } catch (_: Throwable) { "" }
    }

    @JavascriptInterface
    fun getNetworkOperator(): String {
        return try {
            val tm = activity.getSystemService(TelephonyManager::class.java)
            tm?.networkOperatorName ?: tm?.simOperatorName ?: ""
        } catch (_: Throwable) { "" }
    }

    @JavascriptInterface
    fun getSimDetails(): String {
        val arr = JSONArray()
        try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            if (hasSimPermission()) {
                @Suppress("MissingPermission")
                val list = sm?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
                list.forEach { info ->
                    val number = readNumberFor(info)
                    arr.put(JSONObject()
                        .put("slot", info.simSlotIndex + 1)
                        .put("number", number)
                        .put("countryIso", info.countryIso ?: "")
                        .put("carrier", info.carrierName?.toString() ?: ""))
                }
            }
        } catch (_: Throwable) {}
        return arr.toString()
    }

    private fun readNumbers(): List<String> {
        val found = LinkedHashSet<String>()
        try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            val list = if (hasSimPermission()) {
                @Suppress("MissingPermission")
                sm?.activeSubscriptionInfoList.orEmpty().sortedBy { it.simSlotIndex }
            } else emptyList()
            list.forEach { info ->
                val n = readNumberFor(info)
                if (n.isNotEmpty()) found.add(n)
            }
        } catch (_: Throwable) {}

        // Último recurso exigido: linha padrão do TelephonyManager.
        if (found.isEmpty()) {
            try {
                val tm = activity.getSystemService(TelephonyManager::class.java)
                @Suppress("MissingPermission")
                normalize(tm?.line1Number).takeIf { it.isNotEmpty() }?.let { found.add(it) }
            } catch (_: Throwable) {}
        }
        return found.toList()
    }

    private fun readNumberFor(info: SubscriptionInfo): String {
        val subId = info.subscriptionId
        // Android 13+: SubscriptionManager.getPhoneNumber(subscriptionId).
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
        // Fallback por subscrição.
        try {
            val base = activity.getSystemService(TelephonyManager::class.java)
            @Suppress("MissingPermission")
            normalize(base?.createForSubscriptionId(subId)?.line1Number)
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
        pedidoConcluido = true
        pedidoIniciado = false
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
