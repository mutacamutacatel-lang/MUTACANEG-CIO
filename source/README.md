# MUTACANEGÓCIO 1.7.9 — código nativo do APK

Projecto Android (Kotlin) que embrulha o `index.html` **sem o alterar**
(`app/src/main/assets/index.html`) e expõe a ponte nativa que o HTML já
esperava. É esta ponte que faltava para o GPS achar o dispositivo activo,
o mapa abrir, o SMS de 6 dígitos sair e a mesh ligar.

## O que a ponte nativa faz (`AndroidQR`, também `MutacaSIM`/`MutacaNative`/`Android`)

- **GPS real**: `requestLocation()` lê o FusedLocation do Android e devolve
  por `window.__mcbLocalizacaoNativa(json)` com `{lat,lng,acc,ts,mock,provider}`.
  `mock=true` (GPS simulado) é rejeitado pelo HTML. `isMockLocation()` expõe a marca.
- **Mapa**: `openMap(lat,lng,rótulo)` abre o Google Maps por intent `geo:`
  (o `target="_blank"` dentro do WebView não abre nada).
- **SMS de confirmação**: `sendSms(numero,texto)` envia o código de 6 dígitos
  pelo SIM do próprio aparelho (offline e online).
- **SIM**: `getSimNumbers()` devolve os números dos cartões inseridos
  (`;` entre SIM 1 e SIM 2), `getSimCountryIso()`, `getNetworkOperator()`.
  Nota: algumas operadoras não gravam o número no SIM; nesse caso devolve
  vazio e o HTML pede o número real e confirma por SMS.
- **Assinatura**: `getAppSignature()` devolve o SHA-256 do certificado.
  Mensagens de outra assinatura são recusadas pelo HTML.
- **Mesh**: `meshConfigure/meshSendSale/meshAckSale/meshStop` com Nearby
  Connections P2P_CLUSTER, anunciar + procurar nos dois papéis, ligação
  automática só à mesma empresa+chave, fila persistente, serviço em
  primeiro plano `connectedDevice`, reinício ao ligar o Bluetooth.
- **QR**: `scan()` (ZXing, sem OCR) devolve por `window.onNativeQrResult`;
  `generateQr(texto)` devolve PNG em data URL.
- **Ficheiros**: `saveDownload`, `saveDocument`, `shareFile`,
  `exportBackup/importBackup`, abertura de `.json` por intent
  (`window.onNativeJsonOpened`).
- **Marca silenciosa**: `guardarMarcaSegura/lerMarcaSegura` em
  `Documents/MUTACA_MARCA.txt`, consultar-e-actualizar, nunca duplicar,
  nunca mostrar Toast.

## Compilar no GitHub (acompanhar a compilação)

1. Criar repositório e enviar **todo o conteúdo desta pasta** (incluindo
   `.github/workflows/build-apk.yml`).
2. Abrir o separador **Actions** → workflow **Compilar MUTACANEGOCIO 1.7.9**.
   Arranca sozinho no push para `main`/`master`, ou em **Run workflow**.
3. No fim, descarregar o artefacto **MUTACANEGOCIO_1.7.9**
   (`MUTACANEGOCIO_1.7.9.apk`).
4. Se algum passo ficar vermelho, abrir o passo e ler o erro; o passo
   "Verificar contrato da ponte" falha se faltar método obrigatório.

## Actualizar o APK já instalado (importante)

Para o Android aceitar como **actualização** (sem desinstalar e sem perder
dados), têm de coincidir com o APK actual:

- `applicationId` em `app/build.gradle` (agora `com.mutacanegocio.app`;
  se o actual for outro, mudar aqui);
- a **chave de assinatura**. Para release assinado, criar os secrets do
  repositório: `KEYSTORE_BASE64` (keystore em base64), `KEYSTORE_PASSWORD`,
  `KEY_ALIAS`, `KEY_PASSWORD`. Sem secrets, compila o debug instalável,
  mas com outra assinatura (só instala desinstalando o anterior).

`versionCode 10709`, `versionName 1.7.9`. Em cada actualização subir o
`versionCode`.

## Permissões pedidas ao utilizador

Localização (GPS), SMS, números do telefone (SIM), Bluetooth/Wi-Fi
próximos (mesh), câmara (QR/foto) e notificações (serviço da mesh).
Cada uma é pedida só quando a função é usada.

## Segurança e privacidade

A ponte só expõe o necessário à MUTACA-BIZ. Não lê contactos, mensagens,
ficheiros nem dados fora da app. O espelhamento transporta apenas os dados
básicos de negócio/publicidade que o HTML já define; dados privados
(senha, caixa, custos) não saem do dispositivo.
