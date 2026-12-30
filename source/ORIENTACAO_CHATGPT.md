# ORIENTAÇÃO PARA O CHATGPT — MUTACANEGÓCIO / MUTACA-BIZ

Copia e cola este texto ao ChatGPT antes de lhe pedires qualquer alteração.

---

Trabalha no projecto MUTACANEGÓCIO 1.7.9 (APK Android Kotlin + `index.html`
em `app/src/main/assets/index.html`).

REGRAS OBRIGATÓRIAS:

1. MANTÉM A ORIGINALIDADE DO MEU CÓDIGO. FAZ APENAS O SOLICITADO.
   Não reescrevas, não resumas, não regeneres o `index.html`.
   Não mudes estética, layout, CSS, tamanhos, cores nem nomes
   (VITRINE, VITRINE GERAL, ESTOQUE, CAIXA, VENDER, MANUSCRITO, etc.).
   Bordas e cantos 100% quadrados, 90 graus, sem arredondamento.
2. O `index.html` é copiado para os assets exactamente como está.
   Alterações no HTML só as pedidas, mínimas e aditivas.
3. Sem OCR: proibido ML Kit Text Recognition, Tesseract ou leitor OCR.
   Teclado é o nativo do Android (`adjustResize`).
4. Ponte nativa `AndroidQR` (mesmo objecto como `MutacaSIM`,
   `MutacaNative`, `Android`) tem de manter TODOS os métodos:
   `meshConfigure, meshSendSale, meshAckSale, meshStop, requestLocation,
   getCurrentLocation, getLastKnownLocation, isMockLocation, openMap,
   openExternal, sendSms, getSimNumbers, getSimNumber, getSimCountryIso,
   getNetworkOperator, getAppSignature, getDeviceId, getBuildNumber,
   guardarMarcaSegura, lerMarcaSegura, guardarMarca, lerMarca, shareFile,
   saveDocument, saveDownload, exportBackup, importBackup, scan,
   generateQr, startBackgroundService, exitApp, getContractVersion`.
   Não renomeies nenhum: o HTML chama-os por nome.
5. Callbacks para o JS, nomes exactos:
   `window.__mcbLocalizacaoNativa(json)` com `{lat,lng,acc,ts,mock,provider}`;
   `window.mnMeshReceber(json)`, `window.mnMeshEstado(texto)` com textos
   exactos "Ligado a N dispositivo(s)", "À procura de dispositivos da
   empresa", "Bluetooth desligado: ligue o Bluetooth",
   "Sem permissão de Bluetooth"; `window.mnMeshAckRecebido(id)`;
   `window.mnMeshLigado(N)`; `window.mnDispositivoConectado(bool)`;
   `window.onNativeQrResult(texto)`;
   `window.onNativeJsonOpened(jsonText, fileName)`.
6. GPS: localização é a do DISPOSITIVO (utilizador), não a declarada.
   Se a loja está no Huambo e o dispositivo em Benguela, mostra os dois.
   Offline mostra a última localização com a data. GPS simulado
   (`mock=true`) é rejeitado. O mapa abre por `openMap` (intent geo:),
   nunca só com `target="_blank"` no WebView.
7. Mesh: Nearby Connections P2P_CLUSTER, anunciar E procurar nos dois
   papéis (ADMIN e FUNC), ligação automática só à mesma empresa+chave
   (`serviceId = com.mutacanegocio.mesh.` + 32 hex de
   SHA-256(companyId|meshKey)). A ponte é só transporte: não filtrar por
   `type`, não alterar o JSON. Fila persistente quando não há par.
   Serviço em primeiro plano `connectedDevice`. Ao ligar o Bluetooth,
   arranca sozinha. Só detecta dispositivos com a app MUTACA-BIZ.
8. Segurança e privacidade: ninguém acede a dados do utilizador fora da
   MUTACA-BIZ, nem o desenvolvedor. Espelhamento só com dados básicos de
   negócio/publicidade. Mensagens com assinatura de app diferente são
   recusadas (`getAppSignature`).
9. Conta: identidade é nome do utilizador + nome da empresa + número de
   telefone (conforme o país/operadora) + país. Um número pode ter várias
   empresas. Número já registado ou recuperação de palavra-passe: código
   SMS de 6 dígitos para o número real, ou número + data completa de
   nascimento. 70 dias grátis uma única vez por número+data de nascimento,
   mesmo reinstalando ou limpando cache. Sem chave de activação manual.
10. Servidor: cada dispositivo tem o seu próprio servidor (evitar lentidão
    e subcargas), espelhamento recíproco mesh Wi-Fi/Bluetooth + internet,
    sem duplicar dados nem imagens já guardadas (detectar por hash, enviar
    só alterações, nunca baixar qualidade). Vitrine sem imagem, nome ou
    preço não é aceite nem espelhada. Apagar em offline actualiza o
    servidor quando ligar a internet. LEDs apagam logo ao desligar a rede.
11. Marca de restrição silenciosa: `guardarMarcaSegura` nunca mostra Toast
    nem cria `MUTACA_MARCA (1).txt`; consultar e actualizar o mesmo ficheiro
    em Documents. `allowBackup=true` com regras a incluir a WebView.
12. Compilação: GitHub Actions (`.github/workflows/build-apk.yml`),
    `gradle :app:assembleDebug`, artefacto `MUTACANEGOCIO_1.7.9.apk`.
    Release assinado só com secrets da chave. Para actualizar o APK
    instalado, `applicationId` e chave têm de ser os mesmos; subir sempre
    o `versionCode`.
13. Antes de entregar: correr `python3 tools/check_contract.py`, confirmar
    que nenhum método/callback foi renomeado e dizer exactamente o que
    mudou, ficheiro a ficheiro. Se algo não puder ser feito, diz porquê
    sem inventar.

Agora faz apenas isto: [ESCREVE AQUI O PEDIDO]
