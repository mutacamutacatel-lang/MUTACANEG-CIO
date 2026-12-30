package com.mutacanegocio.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Transporte mesh APENAS: Nearby Connections P2P_CLUSTER.
 * Anuncia E procura ao mesmo tempo nos dois papeis (ADMIN/FUNC),
 * liga automaticamente so a dispositivos da mesma empresa+chave
 * (serviceId secreto) e entrega o JSON exactamente como veio a
 * window.mnMeshReceber. Toda a logica (fila, ACK, dedup, relay)
 * vive no JavaScript do index.html.
 */
class MeshManager(
    private val ctx: Context,
    private val js: (String) -> Unit,
    private val pedirPermissoes: () -> Unit
) {
    private val client: ConnectionsClient = Nearby.getConnectionsClient(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val prefs = ctx.getSharedPreferences("mutaca_mesh_fila", Context.MODE_PRIVATE)

    @Volatile private var configurado = false
    @Volatile private var aAnunciar = false
    @Volatile private var aProcurar = false
    private var companyId = ""
    private var meshKey = ""
    private var role = "ADMIN"
    private var serviceId = ""
    private var endpointName = ""
    private val pares = mutableSetOf<String>()
    private val descobertos = mutableMapOf<String, String>()
    private var receptorBt: BroadcastReceiver? = null

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun estado(texto: String) {
        js("try{window.mnMeshEstado&&window.mnMeshEstado(" + JSONObject.quote(texto) + ")}catch(e){}")
    }

    private fun estadoActual() {
        val n = synchronized(pares) { pares.size }
        if (n > 0) {
            estado("Ligado a $n dispositivo(s)")
            js("try{window.mnMeshLigado&&window.mnMeshLigado($n);window.mnDispositivoConectado&&window.mnDispositivoConectado(true)}catch(e){}")
        } else {
            val bt = BluetoothAdapter.getDefaultAdapter()
            if (bt != null && !bt.isEnabled) estado("Bluetooth desligado: ligue o Bluetooth")
            else estado("À procura de dispositivos da empresa")
            js("try{window.mnDispositivoConectado&&window.mnDispositivoConectado(false)}catch(e){}")
        }
    }

    private fun temPermissoes(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return listOf(
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        ).all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }

    @Synchronized
    fun configure(company: String, key: String, papel: String) {
        val mesmo = configurado && company == companyId && key == meshKey
        companyId = company; meshKey = key
        role = if (papel.uppercase().startsWith("FUNC")) "FUNC" else "ADMIN"
        serviceId = "com.mutacanegocio.mesh." + sha256(companyId + "|" + meshKey).take(32)
        val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        endpointName = role + "-" + sha256(androidId).take(8)
        configurado = true
        registarReceptorBt()
        MeshService.arrancar(ctx)
        if (mesmo && aAnunciar && aProcurar) { estadoActual(); return }
        if (!temPermissoes()) { estado("Sem permissão de Bluetooth"); pedirPermissoes(); return }
        arrancar()
        vigia()
    }

    private fun arrancar() {
        if (!configurado) return
        val bt = BluetoothAdapter.getDefaultAdapter()
        if (bt != null && !bt.isEnabled) { estado("Bluetooth desligado: ligue o Bluetooth"); return }
        if (!temPermissoes()) { estado("Sem permissão de Bluetooth"); return }
        val estrategia = Strategy.P2P_CLUSTER
        try {
            client.startAdvertising(
                endpointName, serviceId, cicloVida,
                AdvertisingOptions.Builder().setStrategy(estrategia).build()
            ).addOnSuccessListener { aAnunciar = true; estadoActual() }
                .addOnFailureListener { aAnunciar = false; reagendar() }
        } catch (e: Throwable) { aAnunciar = false }
        try {
            client.startDiscovery(
                serviceId, descoberta,
                DiscoveryOptions.Builder().setStrategy(estrategia).build()
            ).addOnSuccessListener { aProcurar = true; estadoActual() }
                .addOnFailureListener { aProcurar = false; reagendar() }
        } catch (e: Throwable) { aProcurar = false }
    }

    private fun reagendar() {
        handler.postDelayed({ if (configurado && (!aAnunciar || !aProcurar)) arrancar() }, 4000)
    }

    private fun vigia() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!configurado) return
                if (!aAnunciar || !aProcurar) arrancar()
                handler.postDelayed(this, 30000)
            }
        }, 30000)
    }

    private fun registarReceptorBt() {
        if (receptorBt != null) return
        receptorBt = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val estadoBt = i?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (estadoBt == BluetoothAdapter.STATE_ON && configurado) {
                    aAnunciar = false; aProcurar = false; arrancar()
                } else if (estadoBt == BluetoothAdapter.STATE_OFF) {
                    aAnunciar = false; aProcurar = false
                    synchronized(pares) { pares.clear() }
                    estado("Bluetooth desligado: ligue o Bluetooth")
                }
            }
        }
        try {
            ctx.registerReceiver(receptorBt, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        } catch (e: Throwable) {}
    }

    private val descoberta = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            synchronized(descobertos) { descobertos[endpointId] = info.endpointName }
            // So um dos lados pede, para nao colidirem: o nome menor.
            if (endpointName < info.endpointName) pedirLigacao(endpointId)
        }
        override fun onEndpointLost(endpointId: String) {
            synchronized(descobertos) { descobertos.remove(endpointId) }
        }
    }

    private fun pedirLigacao(endpointId: String) {
        try {
            client.requestConnection(endpointName, endpointId, cicloVida)
                .addOnFailureListener {
                    handler.postDelayed({
                        val ainda = synchronized(descobertos) { descobertos.containsKey(endpointId) }
                        val ligado = synchronized(pares) { pares.contains(endpointId) }
                        if (configurado && ainda && !ligado) pedirLigacao(endpointId)
                    }, 5000)
                }
        } catch (e: Throwable) {}
    }

    private val cicloVida = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            // So chega aqui quem descobriu o serviceId secreto da empresa.
            try { client.acceptConnection(endpointId, payloads) } catch (e: Throwable) {}
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                synchronized(pares) { pares.add(endpointId) }
                estadoActual()
                entregarFila(endpointId)
            } else {
                handler.postDelayed({
                    val ainda = synchronized(descobertos) { descobertos.containsKey(endpointId) }
                    if (configurado && ainda) pedirLigacao(endpointId)
                }, 6000)
            }
        }
        override fun onDisconnected(endpointId: String) {
            synchronized(pares) { pares.remove(endpointId) }
            estadoActual()
            if (configurado && (!aAnunciar || !aProcurar)) arrancar()
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            io.execute {
                try {
                    val texto: String = when (payload.type) {
                        Payload.Type.BYTES -> String(payload.asBytes() ?: ByteArray(0), Charsets.UTF_8)
                        Payload.Type.STREAM -> {
                            val entrada = payload.asStream()?.asInputStream()
                            entrada?.readBytes()?.toString(Charsets.UTF_8) ?: ""
                        }
                        else -> ""
                    }
                    if (texto.isEmpty()) return@execute
                    if (texto.startsWith(ACK_PREFIX)) {
                        val id = texto.removePrefix(ACK_PREFIX)
                        js("try{window.mnMeshAckRecebido&&window.mnMeshAckRecebido(" + JSONObject.quote(id) + ")}catch(e){}")
                    } else {
                        js("try{window.mnMeshReceber&&window.mnMeshReceber(" + JSONObject.quote(texto) + ")}catch(e){}")
                    }
                } catch (e: Throwable) {}
            }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    private fun enviarPara(endpointId: String, texto: String) {
        try {
            val bytes = texto.toByteArray(Charsets.UTF_8)
            val payload = if (bytes.size <= 24000) Payload.fromBytes(bytes)
                          else Payload.fromStream(ByteArrayInputStream(bytes))
            client.sendPayload(endpointId, payload)
        } catch (e: Throwable) {}
    }

    /** Canal generico da mesh: envia o JSON exactamente como veio. */
    fun send(json: String) {
        val destinos = synchronized(pares) { pares.toList() }
        if (destinos.isEmpty()) { guardarFila(json); return }
        destinos.forEach { enviarPara(it, json) }
    }

    fun ack(id: String) {
        val destinos = synchronized(pares) { pares.toList() }
        destinos.forEach { enviarPara(it, ACK_PREFIX + id) }
    }

    private fun guardarFila(json: String) {
        try {
            val arr = JSONArray(prefs.getString("fila", "[]"))
            for (i in 0 until arr.length()) if (arr.optString(i) == json) return
            arr.put(json)
            val inicio = maxOf(0, arr.length() - 200)
            val limpo = JSONArray()
            for (i in inicio until arr.length()) limpo.put(arr.optString(i))
            prefs.edit().putString("fila", limpo.toString()).apply()
        } catch (e: Throwable) {}
    }

    private fun entregarFila(endpointId: String) {
        try {
            val arr = JSONArray(prefs.getString("fila", "[]"))
            for (i in 0 until arr.length()) enviarPara(endpointId, arr.optString(i))
            prefs.edit().remove("fila").apply()
        } catch (e: Throwable) {}
    }

    @Synchronized
    fun stop() {
        configurado = false; aAnunciar = false; aProcurar = false
        try { client.stopAdvertising() } catch (e: Throwable) {}
        try { client.stopDiscovery() } catch (e: Throwable) {}
        try { client.stopAllEndpoints() } catch (e: Throwable) {}
        synchronized(pares) { pares.clear() }
        MeshService.parar(ctx)
        // A fila persistente fica guardada para a proxima ligacao.
    }

    companion object { private const val ACK_PREFIX = "\u0001ACK:" }
}
