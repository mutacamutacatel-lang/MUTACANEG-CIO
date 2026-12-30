#!/usr/bin/env python3
"""MUTACABIZ 1.10.0: histórico interno de voltar e sincronização de vitrine responsiva."""
from pathlib import Path
import re, sys

root = Path(sys.argv[1]).resolve()

def read(rel):
    p = root / rel
    return p.read_text(encoding="utf-8")

def write(rel, value):
    (root / rel).write_text(value, encoding="utf-8")

# Versionar APK mantendo package id, namespace, ícone, permissões e assinatura configurada.
p = "app/build.gradle"
s = read(p)
s, n1 = re.subn(r'versionCode\s+\d+', 'versionCode 11000', s, count=1)
s, n2 = re.subn(r'versionName\s+"[^"]+"', 'versionName "1.10.0"', s, count=1)
assert n1 == 1 and n2 == 1, "Não foi possível actualizar a versão Gradle"
write(p, s)

# Botão/gesto Android: consultar primeiro a pilha JavaScript; depois histórico WebView;
# só na raiz, sem camada interna, minimizar a Activity (não terminar processo/sessão).
p = "app/src/main/java/com/mutacanegocio/app/MainActivity.kt"
s = read(p)
old = '''        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Um toque = uma pagina anterior (o HTML gere os modais).
                if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
            }
        })'''
new = '''        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // A pilha da aplicação (modal/pesquisa/página) tem prioridade sobre o WebView.
                if (!::web.isInitialized) { moveTaskToBack(true); return }
                web.evaluateJavascript(
                    "(function(){try{return window.__appBack?String(window.__appBack()):'false'}catch(e){return 'false'}})()"
                ) { resultado ->
                    if (isFinishing || isDestroyed) return@evaluateJavascript
                    if (resultado == "true" || resultado == "\\\\"true\\\\"") return@evaluateJavascript
                    if (web.canGoBack()) web.goBack()
                    else moveTaskToBack(true)
                }
            }
        })'''
assert old in s, "Bloco OnBackPressedDispatcher original não encontrado"
s = s.replace(old, new, 1)
write(p, s)

# HTML: substitui o ciclo lento de 15s/120s por push MQTT + verificação adaptativa.
# A verificação não publica se offline; com MQTT activo é apenas verificação de 30s,
# sem MQTT, a vitrine visível verifica a cada 2s. Mudanças locais disparam envio em 500ms.
p = "app/src/main/assets/index.html"
s = read(p)
old = "setInterval(function(){if(!document.hidden)publicarSnapshot(false)},15000);"
new = """var mcbUltimaVerificacaoPush=0;
setInterval(function(){
 if(document.hidden||navigator.onLine===false)return;
 var pushAtivo=conns.some(function(c){return c&&c.ligado&&c.ws&&c.ws.readyState===1});
 var agora=Date.now();
 if(pushAtivo){if(agora-mcbUltimaVerificacaoPush<30000)return;mcbUltimaVerificacaoPush=agora;}
 publicarSnapshot(false);
},2000);"""
assert old in s, "Intervalo antigo de publicação 15s não encontrado"
s = s.replace(old, new, 1)
old = "setInterval(function(){publicarEspelhos(false)},120000);"
assert old in s, "Intervalo antigo de espelhos 120s não encontrado"
s = s.replace(old, "/* Sem retransmissão periódica de catálogo: o dono publica a sua vitrine e alterações. */", 1)
old = "setInterval(retomar,120000);"
assert old in s, "Intervalo antigo de retomar 120s não encontrado"
s = s.replace(old, "/* Em segundo plano, a sincronização pausa; visibilitychange/pageshow/online retomam. */", 1)

marker = 'id="mutacabiz-back-sync-110"'
if marker not in s:
    js = r'''
<script id="mutacabiz-back-sync-110">
(function(){
 'use strict';
 var paginas=[],ultima=null,restaurando=false,timerPublicar=0;
 var campos=['page','geoScope','selectedCountry','countryCode','categoryType','categoryName','tab','linkType','q'];
 function capturar(){
  var o={};
  try{campos.forEach(function(k){o[k]=S[k]})}catch(e){}
  o.scroll=window.scrollY||document.documentElement.scrollTop||0;
  try{var p=document.querySelector('.main-page');o.panelScroll=p?p.scrollTop:0}catch(e){o.panelScroll=0}
  return o;
 }
 function chave(o){return campos.map(function(k){return String(o&&o[k]==null?'':o[k])}).join('|')}
 function render(){
  try{saveState()}catch(e){}
  try{
   if(typeof routeHash==='function')history.replaceState({page:S.page,internal:true},'',routeHash());
   if(typeof recordCurrentHistory==='function')recordCurrentHistory();
  }catch(e){}
  try{renderApp()}catch(e){}
 }
 var renderOriginal=window.renderApp;
 if(typeof renderOriginal==='function'){
  window.renderApp=function(){
   var antes=ultima||capturar(),agora=capturar();
   if(!restaurando&&ultima&&chave(antes)!==chave(agora)){
    antes.scroll=window.scrollY||document.documentElement.scrollTop||0;
    try{var p=document.querySelector('.main-page');antes.panelScroll=p?p.scrollTop:antes.panelScroll||0}catch(e){}
    paginas.push(antes);if(paginas.length>60)paginas.shift();
   }
   var r=renderOriginal.apply(this,arguments);
   ultima=capturar();
   return r;
  };
 }
 function fecharPesquisa(){
  var box=document.getElementById('mainSuggestions');
  if(box&&String(box.innerHTML||'').trim()){
   box.innerHTML='';
   var input=document.getElementById('mainSearch');if(input)input.blur();
   return true;
  }
  return false;
 }
 function fecharPainel(){
  var sels=['.drawer.open','.side-panel.open','.side-drawer.open','.search-panel.open','[data-panel].open'];
  for(var i=0;i<sels.length;i++){
   var el=document.querySelector(sels[i]);if(!el)continue;
   var b=el.querySelector('[data-close],.close,.close-btn,[aria-label="Fechar"],[aria-label="Close"]');
   if(b){b.click();return true}
  }
  return false;
 }
 window.__appBack=function(){
  try{
   if(typeof modalStack!=='undefined'&&modalStack.length){closeModal();return true}
  }catch(e){}
  if(fecharPainel())return true;
  if(fecharPesquisa())return true;
  var active=document.activeElement;
  if(active&&(/^(INPUT|TEXTAREA|SELECT)$/.test(active.tagName)||active.isContentEditable)){
   active.blur();return true;
  }
  if(paginas.length){
   var anterior=paginas.pop();
   restaurando=true;
   try{campos.forEach(function(k){if(Object.prototype.hasOwnProperty.call(anterior,k))S[k]=anterior[k]})}catch(e){}
   try{render()}finally{restaurando=false}
   ultima=capturar();
   setTimeout(function(){
    try{window.scrollTo(0,+anterior.scroll||0)}catch(e){}
    try{var p=document.querySelector('.main-page');if(p)p.scrollTop=+anterior.panelScroll||0}catch(e){}
   },60);
   return true;
  }
  return false;
 };
 // O mesmo caminho é usado por botões/gestos que enviem popstate.
 window.addEventListener('popstate',function(e){
  if(window.__appBack&&window.__appBack()){
   try{history.pushState({mcbInternalBack:1},'',location.href)}catch(x){}
  }
 },true);
 // Guardar alterações localmente e publicar a vitrine logo após o debounce curto.
 // O espelhamento só envia quando há ligação; a fila CRDT existente conserva eventos offline.
 function agendarPublicacao(){
  clearTimeout(timerPublicar);
  timerPublicar=setTimeout(function(){
   try{if(navigator.onLine!==false&&window.__mcb23Publicar)window.__mcb23Publicar(false)}catch(e){}
  },500);
 }
 ['saveState','saveStateNow'].forEach(function(nome){
  var fn=window[nome];if(typeof fn!=='function'||fn.__mcbBackSync110)return;
  var wrap=function(){var r=fn.apply(this,arguments);agendarPublicacao();return r};
  wrap.__mcbBackSync110=true;window[nome]=wrap;
 });
 document.addEventListener('visibilitychange',function(){
  if(document.hidden){
   try{if(typeof diffNow==='function')diffNow();if(typeof flushOutbox==='function')flushOutbox()}catch(e){}
  }else{
   try{if(window.__mcb23Publicar)window.__mcb23Publicar(true)}catch(e){}
  }
 });
 window.addEventListener('online',function(){
  try{if(typeof diffNow==='function')diffNow();if(typeof flushOutbox==='function')flushOutbox();if(window.__mcb23Publicar)window.__mcb23Publicar(true)}catch(e){}
 });
 window.addEventListener('pagehide',function(){
  try{if(typeof diffNow==='function')diffNow();if(typeof flushOutbox==='function')flushOutbox()}catch(e){}
 });
 ultima=capturar();
})();
</script>
'''
    pos = s.lower().rfind("</body>")
    s = s + js if pos < 0 else s[:pos] + js + s[pos:]
write(p, s)

print("MUTACABIZ 1.10.0: voltar nativo chama __appBack; pilha interna preserva página/scroll; remove verificações de 120s e usa push/2s visível; alterações agendam publicação em 500ms.")
