#!/usr/bin/env python3
"""Valida o contrato Android/SMS/SIM/Mesh do projecto Kotlin antes da compilacao (1.7.17)."""
from pathlib import Path
import sys

root = Path(__file__).resolve().parents[1] / "source"
main_path = root / "app/src/main/java/com/mutacanegocio/app/MainActivity.kt"
bridge_path = root / "app/src/main/java/com/mutacanegocio/app/Bridge.kt"
sim_path = root / "app/src/main/java/com/mutacanegocio/app/MutacaSimBridge.kt"
mesh_path = root / "app/src/main/java/com/mutacanegocio/app/MeshManager.kt"
manifest_path = root / "app/src/main/AndroidManifest.xml"
index_path = root / "app/src/main/assets/index.html"
sms_path = root / "app/src/main/java/com/mutacanegocio/app/MutacaSmsBridge.java"
receiver_path = root / "app/src/main/java/com/mutacanegocio/app/MutacaSmsReceiver.java"

files = [main_path, bridge_path, sim_path, mesh_path, manifest_path, index_path, sms_path, receiver_path]
missing = [str(p) for p in files if not p.is_file()]
if missing:
    print("Ficheiros obrigatorios em falta:", *missing, sep="\n")
    sys.exit(1)

main, bridge, sim, mesh, manifest, index, sms, receiver = [
    p.read_text(encoding="utf-8", errors="ignore") for p in files
]

required_main = [
    "MutacaSimBridge.register(this, web)",
    "mutacaSimBridge?.onRequestPermissionsResult(requestCode, grantResults)",
    "web.addJavascriptInterface(bridge, \"AndroidQR\")",
    "web.addJavascriptInterface(mutacaSmsBridge!!, \"MutacaSMS\")",
    "mutacaSmsBridge?.onRequestPermissionsResult(requestCode, grantResults)",
]
required_bridge = [
    "getContractVersion", "getBuildNumber", "getDeviceId", "getAppSignature",
    "sendSms", "meshConfigure", "meshSendSale", "meshAckSale", "meshStop",
    "shareFile", "saveDocument", "saveDownload", "exportBackup", "importBackup",
    "guardarMarcaSegura", "lerMarcaSegura", "scan", "generateQr", "exitApp",
]
required_sim = [
    "getSimNumbers", "getSimNumber", "getSimPhoneNumber", "getLine1Number",
    "getSimCountryIso", "getNetworkOperator", "getSimDetails",
    "hasSimPermission", "requestSimPermission",
    "getPhoneNumber(subId)", "createForSubscriptionId(subId)", "__mcbSimPronto",
]
required_mesh = ["P2P_CLUSTER", "startAdvertising", "startDiscovery", "Payload.fromStream"]
required_manifest = [
    "SEND_SMS", "RECEIVE_SMS", "SMS_RECEIVED",
    "BLUETOOTH_ADVERTISE", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN",
    "NEARBY_WIFI_DEVICES", "android.hardware.telephony",
]
required_index = ["MutacaSIM", "getSimNumbers", "__mcbSimPronto", "mcbAguardarSmsCadastro", "mgRegistar", "prepararRecepcaoSms", "__mcbSmsRecebido", "sendSms(", "7000", "requestPhoneVerification"]
required_sms = ["prepararRecepcaoSms", "sendSms", "entregarSmsRecebido", "RECEIVE_SMS", "SEND_SMS"]
required_receiver = ["SMS_RECEIVED_ACTION", "getMessagesFromIntent", "MutacaSmsBridge.entregarSmsRecebido"]
checks = [
    ("MainActivity.kt", main, required_main),
    ("Bridge.kt", bridge, required_bridge),
    ("MutacaSimBridge.kt", sim, required_sim),
    ("MeshManager.kt", mesh, required_mesh),
    ("AndroidManifest.xml", manifest, required_manifest),
    ("index.html", index, required_index),
    ("MutacaSmsBridge.java", sms, required_sms),
    ("MutacaSmsReceiver.java", receiver, required_receiver),
]
errors = []
for label, content, tokens in checks:
    for token in tokens:
        if token not in content:
            errors.append(f"Falta em {label}: {token}")

for forbidden in ["AndroidSimReader", "TextRecognition", "play-services-mlkit"]:
    if forbidden in main or forbidden in bridge or forbidden in sim or forbidden in mesh:
        errors.append("Componente proibido encontrado: " + forbidden)

for token in ["validarNumeroPorChamada", "MutacaCall", "startVoiceCall", "iniciarChamada", "verificationCodeInput", "confirmPhoneVerification"]:
    if token in index or token in main or token in manifest or token in bridge:
        errors.append("Método/campo antigo de chamada ou validação manual encontrado: " + token)

request_start = index.find("async function requestPhoneVerification(")
request_end = index.find("\nfunction openLoginModal", request_start)
if request_start >= 0:
    request_body = index[request_start:request_end if request_end > request_start else request_start + 7000]
    for token in ["fetch(", "MCB_SMS_ENDPOINT", "VERIFICATION_ENDPOINT"]:
        if token in request_body:
            errors.append("Validação de cadastro ainda usa internet/servidor: " + token)

if errors:
    print("\n".join(errors))
    sys.exit(1)

print("Contrato OK: validação automática SMS_RECEIVED, pontes SIM/AndroidQR, Mesh Nearby, QR e ficheiros.")
