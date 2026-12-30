#!/usr/bin/env python3
"""Actualização aditiva MUTACABIZ 1.8.0."""
from pathlib import Path
import re, sys
root=Path(sys.argv[1]).resolve()

def put(path,s):
    (root/path).write_text(s,encoding="utf-8")

# Identidade e versão; o applicationId permanece inalterado para actualizar a instalação.
p=root/"settings.gradle"
put("settings.gradle",p.read_text(encoding="utf-8").replace('rootProject.name = "MUTACANEGOCIO"','rootProject.name = "MUTACABIZ"'))
p=root/"app/build.gradle"; s=p.read_text(encoding="utf-8")
s=re.sub(r'versionCode\s+\d+','versionCode 10800',s,count=1)
s=re.sub(r'versionName\s+"[^"]+"','versionName "1.8.0"',s,count=1); put("app/build.gradle",s)
p=root/"app/src/main/res/values/strings.xml"
put("app/src/main/res/values/strings.xml",p.read_text(encoding="utf-8").replace('<string name="app_name">MUTACANEGÓCIO</string>','<string name="app_name">MUTACABIZ</string>'))

# Marca visível nova; preservar o protocolo MQTT e os seeds de hash para compatibilidade.
p=root/"app/src/main/assets/index.html"; s=p.read_text(encoding="utf-8")
s=s.replace("MUTACANEGÓCIO","MUTACABIZ").replace("MUTACANEGOCIO","MUTACABIZ").replace("MUTACA-BIZ","MUTACABIZ")
s=s.replace("app:'MUTACABIZ'","app:'MUTACA-BIZ'")
s=s.replace("msg.app!=='MUTACABIZ'","msg.app!=='MUTACA-BIZ'")
s=s.replace("'MUTACABIZ|id|'","'MUTACA-BIZ|id|'").replace("'MUTACABIZ|tel|'","'MUTACA-BIZ|tel|'").replace("'MUTACABIZ|teste70|'","'MUTACA-BIZ|teste70|'")
s=s.replace("'payload','mutaca','MUTACABIZ'","'payload','mutaca','MUTACANEGOCIO'")
# Trial identity: telephone + date of birth; only the hash is published.
old=""" var tel=telIntl32(a.telefone||a.whatsapp,cod);
 if(!tel)return '';
 return hashForte32('MUTACA-BIZ|teste70|'+tel);"""
new=""" var tel=telIntl32(a.telefone||a.whatsapp,cod);
 var nasc=nascIso32(a.nascimento||a.nasc||a.dataNascimento||'');
 if(!tel||!nasc)return '';
 return hashForte32('MUTACA-BIZ|teste70|'+tel+'|'+nasc);"""
if new not in s:
    if old not in s: raise SystemExit("Chave de teste original não encontrada.")
    s=s.replace(old,new,1)
s=s.replace("window.__mcbTeste70={estado:estadoTeste32,\n registar:function(a){return estadoTeste32(a,Date.parse(a&&a.dataCadastro)||Date.now())}};",
"window.__mcbTeste70={estado:estadoTeste32,hash:testeHash32,\n registar:function(a){return estadoTeste32(a,Date.parse(a&&a.dataCadastro)||Date.now())}};",1)
s=s.replace("_pt?_pt.estado({telefone:tel,codigoPais:tel.length===9?'244':''},Date.now()):null;",
"_pt?_pt.estado({telefone:tel,codigoPais:tel.length===9?'244':'',nascimento:String(dia).padStart(2,'0')+'/'+String(mes).padStart(2,'0')+'/'+ano},Date.now()):null;",1)
s=s.replace("_pt2.estado({telefone:_tel2,codigoPais:_tel2.length===9?'244':''},Date.now())",
"_pt2.estado({telefone:_tel2,codigoPais:_tel2.length===9?'244':'',nascimento:S.cfg.nasc||''},Date.now())",1)
s=s.replace("S.trial={start:_e2.inicio,end:_e2.ate,tel:_tel2};",
"S.trial={start:_e2.inicio,end:_e2.ate,tel:_tel2,nasc:S.cfg.nasc||''};",1)
s=s.replace("S.trial={start:st,end:mgFimTeste({start:st}),tz:Intl.DateTimeFormat().resolvedOptions().timeZone};",
"S.trial={start:st,end:mgFimTeste({start:st}),tel:_tel2,nasc:S.cfg.nasc||'',tz:Intl.DateTimeFormat().resolvedOptions().timeZone};",1)
marker="function mgTrialJaEnviada(){ try{ if(S.trial) return true; if(localStorage.getItem('mg_trial_done')==='1') return true; if(localStorage.getItem('mg_trial_once')==='1') return true; if(S.trialReq && S.trialReq.sent && (S.trialReq.serial===mgSerial()||(S.dev&&S.trialReq.serial===S.dev.serialOld))) return true; }catch(e){} return false; }"
replacement="""function mgTrialJaEnviada(){ try{
 var conta={telefone:S.cfg.companyPhone||S.cfg.id||'',codigoPais:(String(S.cfg.companyPhone||S.cfg.id||'').replace(/\\D/g,'').length===9?'244':''),nascimento:S.cfg.nasc||''};
 var h=window.__mcbTeste70&&window.__mcbTeste70.hash?window.__mcbTeste70.hash(conta):'';
 var k=h?'mg_trial_once_'+h:'';
 if(k&&localStorage.getItem(k)==='1')return true;
 if(S.trial&&String(S.trial.tel||'').replace(/\\D/g,'')===String(conta.telefone).replace(/\\D/g,'')&&nascIso32(S.trial.nasc||'')===nascIso32(conta.nascimento))return true;
 if(S.trialReq&&S.trialReq.identityHash&&S.trialReq.identityHash===h)return true;
 }catch(e){} return false; }"""
if replacement not in s:
    if marker not in s: raise SystemExit("Controlo local de teste não encontrado.")
    s=s.replace(marker,replacement,1)
s=s.replace("var _testeMsg='Teste de 70 dias: uma única vez por número de telefone.';",
"var _testeMsg='Teste de 70 dias: uma única vez por número de telefone e data de nascimento.';",1)
# Correct legacy 30-day wording only inside the trial entry panel.
a=s.find("function mgPedirTeste(){"); b=s.find("\\nfunction mgAtivarTeste(){",a)
if a>=0 and b>a:
    s=s[:a]+s[a:b].replace("30 DIAS","70 DIAS").replace("30 dias","70 dias")+s[b:]
# Prevent a duplicate product in the same owner's showcase; image/name/price remain mandatory.
needle="  if(!im)return showToast('A vitrine só aceita produto com imagem, nome e preço. Adicione a imagem.','error');\n  const p={id:'prod_'"
repl="""  if(!im)return showToast('A vitrine só aceita produto com imagem, nome e preço. Adicione a imagem.','error');
  const normProduto=x=>String(x||'').normalize('NFD').replace(/[\\u0300-\\u036f]/g,'').trim().toLowerCase().replace(/\\s+/g,' ');
  const duplicado=(S.products||[]).some(x=>x&&String(x.ownerId||x.sellerId)===String(a.id)&&normProduto(x.nome||x.name)===normProduto(nome)&&Number(x.preco||x.price)===preco&&normProduto(x.local&&x.local.nome)===normProduto(ln));
  if(duplicado)return showToast('Este produto já existe nesta vitrine. Edite o produto existente em vez de duplicá-lo.','error');
  const p={id:'prod_'"""
if repl not in s:
    if needle not in s: raise SystemExit("Ponto de validação da vitrine não encontrado.")
    s=s.replace(needle,repl,1)
# Do not send, request or receive product images over mesh; images stay on each device.
append=r'''
<script id="mutacabiz-update-180">
(function(){
 'use strict';
 try{
  if(typeof window.listaImagensTodas==='function')window.listaImagensTodas=function(){return []};
  ['enviarImagens','vigiaImagens','compararImagensPeer','receberImagemMsg','tratarPedidoImagem'].forEach(function(n){
   if(typeof window[n]==='function')window[n]=function(){return false};
  });
  if(typeof window.tratarPayload==='function'){
   var oldPayload=window.tratarPayload;
   window.tratarPayload=function(bytes){
    try{if(bytes){var raw=bytes instanceof Uint8Array?new TextDecoder().decode(bytes):String(bytes);
     if(raw.indexOf('IMG_SYNC')>=0||raw.indexOf('IMG_REQUEST')>=0)return;}}catch(e){}
    return oldPayload.apply(this,arguments);
   };
  }
  if(typeof window.mnMeshFlush==='function'&&!window.mnMeshFlush.__mcbDeferred){
   var original=window.mnMeshFlush,timer=0;
   var deferred=function(force){if(timer)return 0;timer=setTimeout(function(){timer=0;try{original(!!force)}catch(e){}},180);return 0};
   deferred.__mcbDeferred=true;window.mnMeshFlush=deferred;
  }
 }catch(e){}
})();
</script>
'''
if 'id="mutacabiz-update-180"' not in s:
    pos=s.lower().rfind("</body>")
    s=s+append if pos<0 else s[:pos]+append+s[pos:]
put("app/src/main/assets/index.html",s)

# Keep the native bridge contract version and allow normal external web links to open quickly.
p=root/"app/src/main/java/com/mutacanegocio/app/Bridge.kt"; sb=p.read_text(encoding="utf-8")
sb=sb.replace('fun getContractVersion(): String = "1.7.9"','fun getContractVersion(): String = "1.8.0"',1); put("app/src/main/java/com/mutacanegocio/app/Bridge.kt",sb)
p=root/"app/src/main/java/com/mutacanegocio/app/MainActivity.kt"; sm=p.read_text(encoding="utf-8")
sm=sm.replace("Casca nativa do MUTACANEGOCIO 1.7.9.","Casca nativa do MUTACABIZ 1.8.0.",1)
old="""        val externo = u.startsWith("tel:") || u.startsWith("sms:") || u.startsWith("smsto:") ||
            u.startsWith("mailto:") || u.startsWith("geo:") || u.startsWith("whatsapp:") ||
            u.contains("google.com/maps") || u.contains("maps.app.goo.gl") ||
            u.contains("wa.me/") || u.contains("api.whatsapp.com")"""
new="""        val externo = u.startsWith("tel:") || u.startsWith("sms:") || u.startsWith("smsto:") ||
            u.startsWith("mailto:") || u.startsWith("geo:") || u.startsWith("whatsapp:") ||
            u.startsWith("https://") || u.startsWith("http://")"""
if new not in sm:
    if old not in sm: raise SystemExit("Regra de abertura de links externos não encontrada.")
    sm=sm.replace(old,new,1)
put("app/src/main/java/com/mutacanegocio/app/MainActivity.kt",sm)
print("MUTACABIZ 1.8.0 aplicado.")
