#!/usr/bin/env python3
"""MUTACABIZ 1.9.0: assinatura de mesh, LEDs reais, privacidade e diagnóstico GPS."""
from pathlib import Path
import re, sys

root = Path(sys.argv[1]).resolve()

def read(rel):
    return (root / rel).read_text(encoding="utf-8")

def write(rel, value):
    (root / rel).write_text(value, encoding="utf-8")

# Versão
p = "app/build.gradle"
s = read(p)
s, n1 = re.subn(r'versionCode\\s+\\d+', 'versionCode 10900', s, count=1)
s, n2 = re.subn(r'versionName\\s+"[^"]+"', 'versionName "1.9.0"', s, count=1)
assert n1 == 1 and n2 == 1, "Versão Gradle não encontrada"
write(p, s)

p = "app/src/main/java/com/mutacanegocio/app/Bridge.kt"
s = read(p)
s = s.replace('fun getContractVersion(): String = "1.8.0"', 'fun getContractVersion(): String = "1.9.0"')
old = '''        if (loc == null) {
            js("try{window.__mcbLocalizacaoNativa&&window.__mcbLocalizacaoNativa(null)}catch(e){}")
            return
        }'''
new = '''        if (loc == null) {
            // Diagnóstico explícito; o HTML mantém a última posição conhecida como fallback.
            js("try{window.__mcbGpsDiagnostico&&window.__mcbGpsDiagnostico('GPS não conseguiu achar um dispositivo ativo. Verifique permissão, sinal, rede e hardware; será usada a última localização conhecida quando disponível.')}catch(e){}")
            js("try{window.__mcbLocalizacaoNativa&&window.__mcbLocalizacaoNativa(null)}catch(e){}")
            return
        }'''
if old in s:
    s = s.replace(old, new, 1)
elif 'GPS não conseguiu achar um dispositivo ativo' not in s:
    raise SystemExit("Não foi possível localizar o retorno GPS nulo.")
write(p, s)

# Mesh: só dispositivos com o mesmo certificado de assinatura conseguem descobrir-se
# e trocar dados. O handshake valida o certificado antes de aceitar payloads.
p = "app/src/main/java/com/mutacanegocio/app/MeshManager.kt"
s = read(p)
if 'import android.net.wifi.WifiManager' not in s:
    s = s.replace('import android.os.Handler', 'import android.net.wifi.WifiManager\\nimport android.os.Handler')
if 'private val autenticados' not in s:
    s = s.replace('private val pares = mutableSetOf<String>()',
                  'private val pares = mutableSetOf<String>()\\n    private val autenticados = mutableSetOf<String>()')
if 'private var receptorWifi' not in s:
    s = s.replace('private var receptorBt: BroadcastReceiver? = null',
                  'private var receptorBt: BroadcastReceiver? = null\\n    private var receptorWifi: BroadcastReceiver? = null')
if 'private fun assinaturaAplicacao()' not in s:
    anchor = '''    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
'''
    add = anchor + '''
    /** Fingerprint SHA-256 do certificado que realmente assinou este APK. */
    private fun assinaturaAplicacao(): String = try {
        val pm = ctx.packageManager
        val bytes = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray() ?: ByteArray(0)
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray() ?: ByteArray(0)
        }
        if (bytes.isEmpty()) "" else MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) { "" }

    private fun emitirEstadoRede() {
        val bt = try { BluetoothAdapter.getDefaultAdapter()?.isEnabled == true } catch (_: Throwable) { false }
        val wifi = try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.isWifiEnabled == true
        } catch (_: Throwable) { false }
        val o = JSONObject().put("wifi", wifi).put("bluetooth", bt)
        js("try{window.mnEstadoRedeNative&&window.mnEstadoRedeNative(" + o.toString() + ")}catch(e){}")
    }
'''
    assert anchor in s, "Âncora SHA-256 do MeshManager não encontrada"
    s = s.replace(anchor, add, 1)

old = 'serviceId = "com.mutacanegocio.mesh." + sha256(companyId + "|" + meshKey).take(32)'
new = '''val assinatura = assinaturaAplicacao()
        if (assinatura.isBlank()) { estado("Assinatura do MUTACABIZ indisponível; ligação recusada"); return }
        serviceId = "com.mutacabiz.mesh." + sha256(companyId + "|" + meshKey + "|" + assinatura).take(32)'''
if old in s:
    s = s.replace(old, new, 1)
elif 'com.mutacabiz.mesh.' not in s:
    raise SystemExit("Service ID da mesh não encontrado")
# Envia hello depois da ligação; só aceita dados depois de confirmar o mesmo certificado.
old = '''                synchronized(pares) { pares.add(endpointId) }
                estadoActual()
                entregarFila(endpointId)'''
new = '''                synchronized(pares) { pares.add(endpointId) }
                synchronized(autenticados) { autenticados.remove(endpointId) }
                estadoActual()
                enviarPara(endpointId, HELLO_PREFIX + assinaturaAplicacao())'''
if old in s:
    s = s.replace(old, new, 1)
old = '''                    if (texto.isEmpty()) return@execute
                    if (texto.startsWith(ACK_PREFIX)) {'''
new = '''                    if (texto.isEmpty()) return@execute
                    if (texto.startsWith(HELLO_PREFIX)) {
                        val assinaturaRemota = texto.removePrefix(HELLO_PREFIX).trim()
                        if (assinaturaRemota.isNotBlank() && assinaturaRemota == assinaturaAplicacao()) {
                            synchronized(autenticados) { autenticados.add(endpointId) }
                            handler.post { entregarFila(endpointId) }
                        } else {
                            try { client.disconnectFromEndpoint(endpointId) } catch (_: Throwable) {}
                        }
                        return@execute
                    }
                    if (!synchronized(autenticados) { autenticados.contains(endpointId) }) return@execute
                    if (texto.startsWith(ACK_PREFIX)) {'''
if old in s:
    s = s.replace(old, new, 1)
elif 'texto.startsWith(HELLO_PREFIX)' not in s:
    raise SystemExit("Recepção de payload mesh não encontrada")
s = s.replace('val destinos = synchronized(pares) { pares.toList() }',
              'val destinos = synchronized(autenticados) { autenticados.toList() }')
# Ao desligar Bluetooth, encerra imediatamente publicidade, descoberta e LEDs.
old = '''                } else if (estadoBt == BluetoothAdapter.STATE_OFF) {
                    aAnunciar = false; aProcurar = false
                    synchronized(pares) { pares.clear() }
                    estado("Bluetooth desligado: ligue o Bluetooth")
                }'''
new = '''                } else if (estadoBt == BluetoothAdapter.STATE_OFF) {
                    aAnunciar = false; aProcurar = false
                    try { client.stopAdvertising() } catch (_: Throwable) {}
                    try { client.stopDiscovery() } catch (_: Throwable) {}
                    try { client.stopAllEndpoints() } catch (_: Throwable) {}
                    synchronized(pares) { pares.clear() }
                    synchronized(autenticados) { autenticados.clear() }
                    estado("Bluetooth desligado: ligue o Bluetooth")
                }
                emitirEstadoRede()'''
if old in s:
    s = s.replace(old, new, 1)
# Recebe alteração do Wi-Fi sem polling; o LED desliga no próprio evento do Android.
if 'receptorWifi = object' not in s:
    old = '''        try {
            ctx.registerReceiver(receptorBt, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        } catch (e: Throwable) {}
    }'''
    new = '''        try {
            ctx.registerReceiver(receptorBt, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        } catch (e: Throwable) {}
        receptorWifi = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { emitirEstadoRede() }
        }
        try {
            ctx.registerReceiver(receptorWifi, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION))
        } catch (_: Throwable) {}
        emitirEstadoRede()
    }'''
    assert old in s, "Registo do receptor Bluetooth não encontrado"
    s = s.replace(old, new, 1)
# Limpa autorização do endpoint quando desconecta ou pára.
s = s.replace('synchronized(pares) { pares.remove(endpointId) }',
              'synchronized(pares) { pares.remove(endpointId) }\\n            synchronized(autenticados) { autenticados.remove(endpointId) }')
s = s.replace('synchronized(pares) { pares.clear() }\\n        MeshService.parar(ctx)',
              'synchronized(pares) { pares.clear() }\\n        synchronized(autenticados) { autenticados.clear() }\\n        MeshService.parar(ctx)')
if 'private const val HELLO_PREFIX' not in s:
    s = s.replace('companion object { private const val ACK_PREFIX = "\\u0001ACK:" }',
                  'companion object { private const val ACK_PREFIX = "\\u0001ACK:"; private const val HELLO_PREFIX = "\\u0001MUTACABIZ_CERT:" }')
write(p, s)

# Privacidade: não permitir backup automático de bases locais privadas pelo Android.
p = "app/src/main/AndroidManifest.xml"
s = read(p)
s = s.replace('android:allowBackup="true"', 'android:allowBackup="false"')
write(p, s)

# WebView: aceleração gráfica e conteúdo misto bloqueado; mantém HTML/assets e cache normal.
p = "app/src/main/java/com/mutacanegocio/app/MainActivity.kt"
s = read(p)
if 'import android.view.View\\n' not in s:
    s = s.replace('import android.view.ViewGroup', 'import android.view.View\\nimport android.view.ViewGroup')
if 'web.setLayerType(View.LAYER_TYPE_HARDWARE, null)' not in s:
    s = s.replace('setContentView(web)', 'setContentView(web)\\n        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)', 1)
if 's.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW' not in s:
    s = s.replace('s.cacheMode = WebSettings.LOAD_DEFAULT',
                  's.cacheMode = WebSettings.LOAD_DEFAULT\\n        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW', 1)
write(p, s)

# Actualização visual: LEDs seguem eventos nativos; sem timers que continuem a piscar offline.
p = "app/src/main/assets/index.html"
s = read(p)
marker = 'id="mutacabiz-native-security-190"'
if marker not in s:
    js = r'''
<script id="mutacabiz-native-security-190">
(function(){
 'use strict';
 function leds(tipo,ligado){
  var seletores=tipo==='wifi'
   ? '[data-network-led="wifi"],[data-network="wifi"],#wifiLed,#ledWifi,#wifi-led,.wifi-led,.led-wifi'
   : '[data-network-led="bluetooth"],[data-network="bluetooth"],#bluetoothLed,#ledBluetooth,#bluetooth-led,.bluetooth-led,.led-bluetooth';
  var itens=[];try{itens=Array.prototype.slice.call(document.querySelectorAll(seletores))}catch(e){}
  try{Array.prototype.forEach.call(document.querySelectorAll('[id]'),function(el){
   var id=String(el.id||'').toLowerCase();
   if(id.indexOf(tipo)>=0&&/(led|indicador)/.test(id)&&itens.indexOf(el)<0)itens.push(el);
  })}catch(e){}
  itens.forEach(function(el){
   el.setAttribute('data-network-active',ligado?'1':'0');
   el.classList.toggle('network-on',!!ligado);
   el.classList.toggle('network-off',!ligado);
   el.style.opacity=ligado?'1':'0.25';
   if(!ligado)el.style.animation='none';
   else if(el.style.animation==='none')el.style.animation='';
   el.setAttribute('aria-label',(tipo==='wifi'?'Wi-Fi':'Bluetooth')+(ligado?' ligado':' desligado'));
  });
 }
 window.mnEstadoRedeNative=function(estado){
  estado=estado||{};
  leds('wifi',estado.wifi===true);
  leds('bluetooth',estado.bluetooth===true);
  document.documentElement.setAttribute('data-mcb-wifi',estado.wifi?'on':'off');
  document.documentElement.setAttribute('data-mcb-bluetooth',estado.bluetooth?'on':'off');
 };
 window.__mcbGpsDiagnostico=function(mensagem){
  try{if(typeof showToast==='function')showToast(String(mensagem),'warning',7500);
   else console.warn(String(mensagem));}catch(e){}
 };
})();
</script>
'''
    pos = s.lower().rfind("</body>")
    s = s + js if pos < 0 else s[:pos] + js + s[pos:]
write(p, s)

print("MUTACABIZ 1.9.0: assinatura de APK no isolamento mesh, handshake, LEDs por estado real, diagnóstico GPS, aceleração WebView e backup automático desactivado.")
