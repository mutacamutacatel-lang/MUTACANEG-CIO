#!/usr/bin/env python3
"""Verifica o contrato entre index.html e o codigo nativo.
Falha a compilacao se faltar metodo obrigatorio ou voltar o OCR."""
import pathlib, sys
raiz = pathlib.Path(__file__).resolve().parent.parent
html = (raiz / "app/src/main/assets/index.html").read_text(encoding="utf-8", errors="ignore")
kotlin = ""
for f in (raiz / "app/src/main/java").rglob("*.kt"):
    kotlin += f.read_text(encoding="utf-8", errors="ignore")
obrigatorios = [
    "meshConfigure", "meshSendSale", "meshAckSale", "meshStop",
    "requestLocation", "isMockLocation", "openMap", "sendSms",
    "getSimNumbers", "getAppSignature", "getDeviceId",
    "guardarMarcaSegura", "lerMarcaSegura", "shareFile", "saveDocument",
    "saveDownload", "scan", "generateQr", "exitApp",
]
faltam = [m for m in obrigatorios if ("fun " + m) not in kotlin]
if faltam:
    print("FALTAM metodos na ponte nativa:", faltam); sys.exit(1)
for proibido in ["TextRecognition", "mlkit", "tesseract", "Tesseract"]:
    if proibido in kotlin:
        print("OCR proibido encontrado:", proibido); sys.exit(1)
for callback in ["__mcbLocalizacaoNativa", "mnMeshReceber", "mnMeshEstado", "onNativeQrResult"]:
    if callback not in html and callback not in kotlin:
        print("Callback em falta:", callback); sys.exit(1)
print("Contrato OK: ponte completa, sem OCR, index.html presente (%d bytes)." % len(html.encode()))
