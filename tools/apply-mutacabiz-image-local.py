#!/usr/bin/env python3
"""Desactiva o transporte de imagens; mantém os ficheiros locais."""
from pathlib import Path
import sys
root=Path(sys.argv[1]).resolve()
p=root/"app/src/main/assets/index.html"
s=p.read_text(encoding="utf-8")
if 'id="mutacabiz-image-local-180"' not in s:
    js=r'''
<script id="mutacabiz-image-local-180">
(function(){
 'use strict';
 function limparImagem(o){
  if(Array.isArray(o))return o.map(limparImagem);
  if(!o||typeof o!=='object')return o;
  var r={};Object.keys(o).forEach(function(k){
   if(/^(foto|fotoRef|fotoPasse\d*|fotoRepresentante|imagem|imagens|imagemVeiculo|documentoBI)$/i.test(k))return;
   r[k]=limparImagem(o[k]);
  });
  if((r.nome||r.name)&&Number(r.preco||r.price)>0)r.imagemLocal=true;
  return r;
 }
 function limparPacote(txt){
  if(typeof txt!=='string'||!txt)return txt;
  try{var m=JSON.parse(txt);
   if(['img','tem','pede'].indexOf(String(m.tipo||''))>=0||['IMG_SYNC','IMG_REQUEST','IMG_ACK'].indexOf(String(m.type||''))>=0)return null;
   return JSON.stringify(limparImagem(m));
  }catch(e){return txt}
 }
 try{
  if(typeof window.publicar==='function'&&!window.publicar.__mcbNoImages){
   var pub=window.publicar;
   var safePub=function(topic,payload,retain){var clean=limparPacote(payload);if(clean===null)return false;return pub.call(this,topic,clean,retain)};
   safePub.__mcbNoImages=true;window.publicar=safePub;
  }
  if(typeof window.mcbMeshPublico==='function'&&!window.mcbMeshPublico.__mcbNoImages){
   var meshPub=window.mcbMeshPublico;
   var safeMesh=function(txt){var clean=limparPacote(txt);if(clean===null)return false;return meshPub.call(this,clean)};
   safeMesh.__mcbNoImages=true;window.mcbMeshPublico=safeMesh;
  }
  if(typeof window.produtoValido32==='function'){
   window.produtoValido32=function(p){return !!(p&&String(p.nome||'').trim()&&Number(p.preco)>0&&(((p.imagens&&p.imagens[0])||p.imagem)||p.imagemLocal===true))};
   window.__mcbProdutoValido=window.produtoValido32;
  }
  if(typeof window.vitrineRefs32==='function')window.vitrineRefs32=function(snap){return limparImagem(snap)};
  if(typeof window.publicarPartes32==='function'&&!window.publicarPartes32.__mcbNoImages){
   var parts=window.publicarPartes32;
   var safeParts=function(snap,ts,relay){return parts.call(this,limparImagem(snap),ts,relay)};
   safeParts.__mcbNoImages=true;window.publicarPartes32=safeParts;
  }
  if(typeof window.aplicarComImg32==='function'){
   window.aplicarComImg32=function(snap,ts){
    try{
     var c=Object.assign({},snap.conta||{});
     var localC=(S.accounts||[]).find(function(a){return String(a.id)===String(c.id)});
     c.foto=localC&&localC.foto||'';delete c.fotoRef;
     var ps=(snap.produtos||[]).map(function(p){
      var q=Object.assign({},p),local=(S.products||[]).find(function(x){return String(x.id)===String(q.id)});
      q.imagens=local&&Array.isArray(local.imagens)?local.imagens.slice():[];
      if(local&&local.imagem)q.imagem=local.imagem;else delete q.imagem;
      q.imagemLocal=true;return q;
     });
     window.aplicarSnapshot32(Object.assign({},snap,{conta:c,produtos:ps}),ts);
    }catch(e){}
   };
  }
  ['garantirImg32','enviarImg32','pedirImg32','chegouImg32','tratarImg32','enviarImagens','vigiaImagens','compararImagensPeer','receberImagemMsg','tratarPedidoImagem','enviarMeshImg','pedirImagens','ackImagem'].forEach(function(n){
   if(typeof window[n]==='function')window[n]=function(){return false};
  });
  if(typeof window.listaImagensTodas==='function')window.listaImagensTodas=function(){return []};
  if(typeof window.tratarPayload==='function'&&!window.tratarPayload.__mcbNoImages){
   var payload=window.tratarPayload;
   var safePayload=function(bytes){try{var t=bytes instanceof Uint8Array?new TextDecoder().decode(bytes):String(bytes);if(/IMG_SYNC|IMG_REQUEST|IMG_ACK/.test(t))return;}catch(e){}return payload.apply(this,arguments)};
   safePayload.__mcbNoImages=true;window.tratarPayload=safePayload;
  }
 }catch(e){}
})();
</script>
'''
    pos=s.lower().rfind("</body>")
    s=s+js if pos<0 else s[:pos]+js+s[pos:]
p.write_text(s,encoding="utf-8")
print("Transporte de imagens desactivado; dados de negócio mantidos.")
