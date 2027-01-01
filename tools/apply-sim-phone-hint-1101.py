#!/usr/bin/env python3
"""MUTACANEGOCIO: integração Android Phone Number Hint e cache por operadora."""
from pathlib import Path
import re, sys

root = Path(sys.argv[1]).resolve()

# Identificar inequivocamente esta compilação.
vp = root / "app/build.gradle"
vs = vp.read_text(encoding="utf-8")
vs, c1 = re.subn(r"versionCode\s+\d+", "versionCode 11003", vs, count=1)
vs, c2 = re.subn(r'versionName\s+"[^"]+"', 'versionName "1.10.3"', vs, count=1)
assert c1 == 1 and c2 == 1, "Não foi possível actualizar a versão do APK"
vp.write_text(vs, encoding="utf-8")

def read(rel):
    p = root / rel
    return p.read_text(encoding="utf-8")

def write(rel, value):
    (root / rel).write_text(value, encoding="utf-8")

# Google Play Services Identity: Phone Number Hint oficial.
p = "app/build.gradle"
s = read(p)
dep = 'implementation "com.google.android.gms:play-services-auth:21.3.0"'
if dep not in s:
    marker = 'implementation "com.google.android.gms:play-services-nearby:19.0.0"'
    assert marker in s, "Dependência Nearby não encontrada"
    s = s.replace(marker, marker + "\n    " + dep, 1)
write(p, s)

# Ponte nativa: diagnóstico SIM, Phone Number Hint e persistência por operadora.
p = "app/src/main/java/com/mutacanegocio/app/MutacaSimBridge.kt"
s = read(p)
if "GetPhoneNumberHintIntentRequest" not in s:
    s = s.replace(
        "import android.webkit.WebView\n",
        "import android.webkit.WebView\n"
        "import com.google.android.gms.auth.api.identity.GetPhoneNumberHintIntentRequest\n"
        "import com.google.android.gms.auth.api.identity.Identity\n",
        1
    )
    anchor = '''    @JavascriptInterface
    fun getSimNumbers(): String {'''
    addition = r'''    /** Abre a folha oficial Google/Android; o utilizador escolhe, não escreve. */
    @JavascriptInterface
    fun requestPhoneNumberHint(): Boolean {
        activity.runOnUiThread {
            try {
                val request = GetPhoneNumberHintIntentRequest.builder().build()
                Identity.getSignInClient(activity).getPhoneNumberHintIntent(request)
                    .addOnSuccessListener { pending ->
                        try {
                            activity.startIntentSenderForResult(
                                pending.intentSender, MainActivity.COD_PHONE_HINT,
                                null, 0, 0, 0
                            )
                        } catch (_: Throwable) {
                            notifyHintError("Não foi possível abrir a selecção do número.")
                        }
                    }
                    .addOnFailureListener {
                        notifyHintError("O Google Play Services não disponibilizou um número. Verifique se está actualizado e se existe um SIM activo.")
                    }
            } catch (_: Throwable) {
                notifyHintError("Phone Number Hint indisponível neste aparelho.")
            }
        }
        return true
    }

    /** Guarda apenas o número escolhido pelo utilizador, separado por país/operadora. */
    fun savePhoneNumberHint(raw: String): Boolean {
        val number = normalize(raw)
        if (number.isEmpty()) return false
        val key = operatorStorageKey()
        if (key.isEmpty()) return false
        prefs.edit().putString("selected_$key", number).apply()
        notifyPhoneHintSelected(number)
        return true
    }

    @JavascriptInterface
    fun getSavedPhoneNumber(): String {
        val key = operatorStorageKey()
        if (key.isEmpty()) return ""
        return prefs.getString("selected_$key", "") ?: ""
    }

    @JavascriptInterface
    fun getSimDiagnostics(): String {
        if (!hasSimPermission()) return "PERMISSION_DENIED"
        return try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            val active = sm?.activeSubscriptionInfoList.orEmpty()
            if (active.isEmpty()) "NO_ACTIVE_SIM"
            else if (readNumbers().isEmpty()) "SIM_NO_MSISDN"
            else "NUMBER_AVAILABLE"
        } catch (_: Throwable) { "SIM_STATUS_UNAVAILABLE" }
    }

    private fun operatorStorageKey(): String {
        return try {
            val sm = activity.getSystemService(SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            val active = sm?.activeSubscriptionInfoList.orEmpty()
            val preferredId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                SubscriptionManager.getDefaultVoiceSubscriptionId()
            } else SubscriptionManager.INVALID_SUBSCRIPTION_ID
            val info = active.firstOrNull { it.subscriptionId == preferredId }
                ?: active.sortedBy { it.simSlotIndex }.firstOrNull()
                ?: return ""
            val carrier = (info.carrierName?.toString() ?: "operadora")
                .lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
            val country = (info.countryIso ?: "").lowercase()
            if (carrier.isBlank()) "" else country + "_" + carrier
        } catch (_: Throwable) { "" }
    }

    private fun notifyHintError(message: String) {
        activity.runOnUiThread {
            try {
                webView.evaluateJavascript(
                    "try{window.__mcbSimHintError&&window.__mcbSimHintError(" +
                        JSONObject.quote(message) + ")}catch(e){}", null
                )
            } catch (_: Throwable) {}
        }
    }

    private fun notifyPhoneHintSelected(number: String) {
        activity.runOnUiThread {
            try {
                webView.evaluateJavascript(
                    "try{window.__mcbSimHintSelected&&window.__mcbSimHintSelected(" +
                        JSONObject.quote(number) + ")}catch(e){}", null
                )
            } catch (_: Throwable) {}
        }
    }

'''
    assert anchor in s, "Ponto de inserção da ponte SIM não encontrado"
    s = s.replace(anchor, addition + anchor, 1)
write(p, s)

# Activity: recebe o resultado da folha Google e devolve à ponte/web.
p = "app/src/main/java/com/mutacanegocio/app/MainActivity.kt"
s = read(p)
if "COD_PHONE_HINT" not in s:
    s = s.replace(
        "import com.google.zxing.integration.android.IntentIntegrator\n",
        "import com.google.zxing.integration.android.IntentIntegrator\n"
        "import com.google.android.gms.auth.api.identity.Identity\n",
        1
    )
    anchor = '''        val qr = IntentIntegrator.parseActivityResult(requestCode, resultCode, data)'''
    insert = '''        if (requestCode == COD_PHONE_HINT) {
            if (resultCode == Activity.RESULT_OK) {
                val number = try { Identity.getSignInClient(this).getPhoneNumberFromIntent(data) } catch (_: Throwable) { "" }
                if (number.isNotBlank()) {
                    val saved = mutacaSimBridge?.savePhoneNumberHint(number) ?: false
                    if (!saved) js("try{window.__mcbSimHintError&&window.__mcbSimHintError('O número foi escolhido, mas não foi possível associá-lo à operadora activa.')}catch(e){}")
                } else {
                    js("try{window.__mcbSimHintError&&window.__mcbSimHintError('O Android não devolveu um número seleccionado.')}catch(e){}")
                }
            } else {
                js("try{window.__mcbSimHintError&&window.__mcbSimHintError('Selecção do número cancelada.')}catch(e){}")
            }
            return
        }
'''
    assert anchor in s, "Ponto de retorno onActivityResult não encontrado"
    s = s.replace(anchor, insert + anchor, 1)
    s = s.replace("const val COD_IMPORTAR = 107", "const val COD_IMPORTAR = 107\n        const val COD_PHONE_HINT = 108", 1)
write(p, s)

# Index: substitui apenas o último bloco SIM; mantém o restante HTML intacto.
p = "app/src/main/assets/index.html"
s = read(p)
marker = "<!-- MUTACABIZ: autorização SIM explícita, recuperável e sem pedidos repetidos -->"
start = s.rfind(marker)
assert start >= 0, "Bloco final de autorização SIM não encontrado"
end_tag = "</script>"
end = s.find(end_tag, start)
assert end >= 0, "Fecho do script SIM não encontrado"
end += len(end_tag)

new_block = r'''<!-- MUTACABIZ: leitura SIM + Phone Number Hint oficial + cache por operadora -->
<script>
(function(){
  'use strict';
  var mcbAutoAsked=false, mcbHintAsked=false, mcbBusy=false;
  function bridge(){return window.MutacaSIM||null}
  function status(){
    try{var b=bridge();return b&&b.getSimPermissionStatus?String(b.getSimPermissionStatus()):'UNAVAILABLE'}
    catch(e){return 'UNAVAILABLE'}
  }
  function activeCount(){
    try{var b=bridge();var a=JSON.parse(b&&b.getSimDetails?b.getSimDetails():'[]');return Array.isArray(a)?a.length:0}
    catch(e){return 0}
  }
  function nums(){
    try{
      var b=bridge();if(!b)return [];
      var saved=b.getSavedPhoneNumber?String(b.getSavedPhoneNumber()||''):'';
      var raw=b.getSimNumbers?String(b.getSimNumbers()||''):'';
      if(saved)raw=saved+(raw?','+raw:'');
      return raw.split(',').map(function(v){
        var x=String(v||'').trim(),d=x.replace(/\D/g,'');
        return d.length>=7&&d.length<=15?(x.charAt(0)==='+'?'+':'')+d:'';
      }).filter(Boolean).filter(function(v,i,a){return a.indexOf(v)===i});
    }catch(e){return []}
  }
  function toast(msg,type){
    try{if(typeof showToast==='function')showToast(msg,type||'info',5000);else alert(msg)}catch(e){}
  }
  function panel(input){
    var box=document.getElementById('mcbSimPermissionPanel');
    if(!box){
      box=document.createElement('div');box.id='mcbSimPermissionPanel';
      box.style.cssText='margin:5px 0;padding:8px;border:1px solid #d5dbe5;border-radius:8px;background:#f8fafc;font-size:11px;color:#333';
      input.insertAdjacentElement('afterend',box);
    }
    var st=status(),msg='';
    if(st==='GRANTED'){
      var diag='';try{diag=bridge().getSimDiagnostics()}catch(e){}
      msg=diag==='NO_ACTIVE_SIM'?'Nenhum cartão SIM activo foi detectado.':
          diag==='SIM_NO_MSISDN'?'SIM activo, mas a operadora não disponibilizou o MSISDN. Será aberta a selecção oficial do Android.':
          'Permissão concedida. A leitura automática está activa.';
    }else if(st==='SETTINGS_REQUIRED'){
      msg='A autorização Telefone foi bloqueada. Abra as Definições da aplicação e active a permissão.';
    }else msg='Autorize o acesso ao estado/número do SIM para tentar a leitura automática.';
    if(box.dataset.message!==msg){box.dataset.message=msg;box.textContent=msg;}
    var btn=document.getElementById('mcbReadDeviceNumber');
    if(!btn){
      btn=document.createElement('button');btn.id='mcbReadDeviceNumber';btn.type='button';
      btn.textContent='LER NUMERO DO APARELHO';
      btn.style.cssText='display:block;width:100%;margin-top:7px;padding:9px 10px;border-radius:7px;background:#800000;color:#fff;font-weight:bold';
      btn.addEventListener('click',function(){
        var b=bridge();if(!b)return toast('Ponte SIM indisponível.','error');
        if(status()!=='GRANTED'){
          if(status()==='SETTINGS_REQUIRED'&&b.openSimPermissionSettings)b.openSimPermissionSettings();
          else if(b.requestSimPermission)b.requestSimPermission();
          return;
        }
        abrirHint(true);
      });
      box.appendChild(btn);
    }else if(btn.parentNode!==box){box.appendChild(btn)}
  }
  function camposVisiveis(){
    return Array.prototype.slice.call(document.querySelectorAll(
      '#mgTel,input[name="telefone"],input[type="tel"],input[id*="Tel"],input[id*="tel"]'
    )).filter(function(el){
      if(!el||el.disabled||el.type==='hidden')return false;
      try{return !!el.getClientRects().length&&getComputedStyle(el).visibility!=='hidden'}catch(e){return true}
    });
  }
  function preencher(n, bloquear){
    var list=camposVisiveis();
    list.forEach(function(el){
      if(!String(el.value||'').trim()||el.id==='mgTel'){
        el.value=n;
        try{el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}))}catch(e){}
      }
      if(bloquear){el.readOnly=true;el.setAttribute('data-mcb-sim-number','1')}
    });
    var sel=document.getElementById('mgSimSelect');if(sel)sel.remove();
  }
  function abrirHint(manual){
    if(mcbBusy)return;
    var b=bridge();if(!b||typeof b.requestPhoneNumberHint!=='function'){
      toast('Esta versão ainda não tem Phone Number Hint. Actualize o APK.','error');return;
    }
    if(activeCount()===0){
      toast('Nenhum SIM activo detectado. Insira/active um cartão SIM e tente novamente.','error');return;
    }
    mcbBusy=true;mcbHintAsked=true;
    try{b.requestPhoneNumberHint()}catch(e){mcbBusy=false;toast('Não foi possível abrir a selecção do número.','error')}
    setTimeout(function(){mcbBusy=false},12000);
  }
  function fill(){
    var list=camposVisiveis(),input=document.getElementById('mgTel')||list[0];
    if(!input)return;
    panel(input);
    var values=nums();
    if(values.length){
      preencher(values[0],!!(bridge()&&bridge().getSavedPhoneNumber&&bridge().getSavedPhoneNumber()));
      return;
    }
    if(status()==='GRANTED'&&!mcbHintAsked&&activeCount()>0){
      mcbHintAsked=true;
      setTimeout(function(){if(document.getElementById('mgTel')||camposVisiveis().length)abrirHint(false)},700);
    }
  }
  window.__mcbSimHintSelected=function(number){
    mcbBusy=false;
    var d=String(number||'').replace(/[^\d+]/g,'');
    if(d.replace(/\D/g,'').length<7){toast('O Android devolveu um número inválido.','error');return}
    preencher(d,true);
    toast('Número seleccionado e guardado para esta operadora.','success',5000);
    fill();
  };
  window.__mcbSimHintError=function(message){
    mcbBusy=false;
    toast(String(message||'Número indisponível. Verifique o Google Play Services e o SIM.'),'error',6000);
  };
  window.__mcbSimPronto=function(){mcbBusy=false;fill()};
  function watch(){
    fill();
    if(!mcbAutoAsked&&status()!=='GRANTED'){
      mcbAutoAsked=true;
      try{var b=bridge();if(b&&b.requestSimPermission)b.requestSimPermission()}catch(e){}
    }
    try{new MutationObserver(function(){fill()}).observe(document.documentElement,{childList:true,subtree:true})}catch(e){}
    document.addEventListener('focusin',function(e){
      if(e.target&&(/tel/i.test(e.target.type||'')||/tel|telefone/i.test(e.target.id||e.target.name||'')))fill();
    });
  }
  if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',watch,{once:true});
  else watch();
})();
</script>'''
s = s[:start] + new_block + s[end:]
write(p, s)
print("Phone Number Hint, diagnóstico SIM, botão de leitura e cache local por operadora aplicados.")


# MUTACANEGOCIO 1.10.3 — chamada curta com encerramento automático e validação de rede.
# A confirmação de propriedade continua a depender do código SMS recebido.
p = "app/src/main/java/com/mutacanegocio/app/MainActivity.kt"
s = read(p)
for imp, anchor in [
    ("import android.telecom.TelecomManager\n", "import android.os.Bundle\n"),
    ("import android.os.Handler\n", "import android.os.Bundle\n"),
    ("import android.os.Looper\n", "import android.os.Bundle\n"),
    ("import android.telephony.ServiceState\n", "import android.telecom.TelecomManager\n"),
    ("import android.telephony.SubscriptionManager\n", "import android.telephony.ServiceState\n"),
    ("import android.telephony.TelephonyManager\n", "import android.telephony.SubscriptionManager\n")
]:
    if imp.strip() not in s:
        assert anchor in s, "Import Android não encontrado: " + anchor.strip()
        s = s.replace(anchor, anchor + imp, 1)

old_call = '''    /** Inicia uma chamada celular normal; o Android apresenta a interface nativa. */
    fun iniciarChamada(numero: String): String {
        val digits = numero.filter { it.isDigit() }
        if (digits.length !in 7..15) return "INVALID_NUMBER"
        val tel = when {
            numero.trim().startsWith("+") -> "+$digits"
            digits.length == 9 -> "+244$digits"
            digits.startsWith("244") -> "+$digits"
            else -> "+$digits"
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE)
            != PackageManager.PERMISSION_GRANTED) {
            pedirPermissoes(arrayOf(Manifest.permission.CALL_PHONE), COD_CALL)
            return "PERMISSION_REQUIRED"
        }
        return try {
            runOnUiThread {
                startActivity(Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(tel))))
            }
            "STARTED"
        } catch (e: Throwable) { "CALL_FAILED" }
    }'''
new_call = '''    /** Chamada normal da operadora; tenta terminar automaticamente após 2 segundos. */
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val state = tm?.serviceState?.state
                    state == ServiceState.STATE_IN_SERVICE ||
                        (state == null && tm?.simState == TelephonyManager.SIM_STATE_READY)
                } else {
                    tm?.simState == TelephonyManager.SIM_STATE_READY
                }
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
    }'''
if old_call in s:
    s = s.replace(old_call, new_call, 1)
elif "Chamada normal da operadora; tenta terminar automaticamente após 2 segundos." not in s:
    raise SystemExit("Função iniciarChamada não encontrada; actualização cancelada.")
write(p, s)

# Actualizar o fluxo do botão VALIDAR sem redesenhar o formulário.
p = "app/src/main/assets/index.html"
s = read(p)
pattern = re.compile(r"async function mgValidarTelefoneCadastro\(\)\{.*?\n \}\n(?=async function mgRegistar)", re.S)
new_js = r'''async function mgValidarTelefoneCadastro(){
   var el=document.getElementById('mgTel'),tel=String(el&&el.value||'').replace(/\D/g,'');
   if(!tel||tel.length<7||tel.length>15)return mgErroCadastro('Introduza um número de telefone válido.','mgTel');
   if(window.__mgTelCadastroOk===tel)return aviso('Este número já foi confirmado por SMS.');
   var fn=window.mcbConfirmarCodigoSms;
   if(typeof fn!=='function')return mgErroCadastro('O módulo de confirmação SMS não está disponível.','mgTel');
   var b=window.AndroidQR||window.MutacaNative||window.Android;
   if(!b||typeof b.startVoiceCall!=='function')return mgErroCadastro('A chamada nativa não está disponível. Actualize o APK.','mgTel');
   var chamada='';
   try{chamada=String(b.startVoiceCall(tel)||'')}catch(e){chamada='CALL_FAILED'}
   if(chamada==='SIM_PERMISSION_REQUIRED')return mgErroCadastro('Autorize o estado do cartão SIM nas permissões do Android e toque novamente em VALIDAR.','mgTel');
   if(chamada==='NO_SIM')return mgErroCadastro('Nenhum cartão SIM activo foi detectado. Insira ou active um SIM antes de validar.','mgTel');
   if(chamada==='NO_COVERAGE')return mgErroCadastro('Sem cobertura de rede móvel. Verifique as duas operadoras e tente novamente.','mgTel');
   if(chamada==='CALL_BUSY')return mgErroCadastro('Existe outra chamada em curso. Termine-a e tente novamente.','mgTel');
   if(chamada==='PERMISSION_REQUIRED')return mgErroCadastro('Autorize a permissão de chamadas do Android e toque novamente em VALIDAR.','mgTel');
   if(chamada!=='STARTED')return mgErroCadastro('A operadora não permitiu iniciar a chamada. Verifique o SIM, saldo de voz e cobertura.','mgTel');
   window.__mcbCallAutoEndOk=null;
   try{showToast('A chamada será terminada automaticamente após 2 segundos. Não precisa atender.','info',3500)}catch(e){}
   await new Promise(function(resolve){setTimeout(resolve,2300)});
   if(window.__mcbCallAutoEndOk===false){
     try{showToast('Este Android não autorizou o encerramento automático. Termine a chamada manualmente; a validação SMS continuará.','warning',6000)}catch(e){}
   }
   return await fn({tel:tel,pais:'Angola',titulo:'VALIDAÇÃO DO TELEFONE',descricao:'A chamada de verificação foi iniciada pela operadora. Confirme a titularidade inserindo o código de 6 dígitos recebido por SMS.',finalidade:'cadastro_empresa',onOk:function(){
     window.__mgTelCadastroOk=tel;
     var btn=document.getElementById('mgValidarTelefoneBtn');if(btn){btn.textContent='APROVADO';btn.style.background='#15803d'}
     try{showToast('Número aprovado com sucesso.','success',5000)}catch(e){}
   }});
 }
window.__mcbCallAutoEndResult=function(ok){window.__mcbCallAutoEndOk=!!ok;};
'''
m = pattern.search(s)
if m:
    s = pattern.sub(lambda _: new_js, s, count=1)
elif "window.__mcbCallAutoEndResult=function(ok)" not in s:
    raise SystemExit("Função mgValidarTelefoneCadastro não encontrada; index não foi alterado.")
write(p, s)
print("MUTACANEGOCIO 1.10.3: verificação SIM/cobertura, chamada curta, SMS OTP e bloqueio do cadastro actualizados.")
