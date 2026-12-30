#!/usr/bin/env python3
from pathlib import Path
import sys

root = Path(sys.argv[1])
bridge = root / "app/src/main/java/com/mutacanegocio/app/Bridge.kt"
s = bridge.read_text(encoding="utf-8")

old = """        ultimaLocalizacao = loc
        val o = JSONObject()
            .put("lat", loc.latitude).put("lng", loc.longitude)
            .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
            .put("ts", loc.time).put("mock", ehSimulada(loc))
            .put("provider", loc.provider ?: "")
"""
new = """        ultimaLocalizacao = loc
        val o = JSONObject()
            .put("lat", loc.latitude).put("lng", loc.longitude)
            .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
            .put("ts", loc.time).put("mock", ehSimulada(loc))
            .put("provider", loc.provider ?: "")
        // Persistir apenas a última localização GPS da MUTACANEGÓCIO.
        // Não lê nem recolhe outros dados pessoais do dispositivo.
        try {
            activity.getSharedPreferences("mutaca_device_location_v1", 0)
                .edit().putString("last_location", o.toString()).apply()
        } catch (_: Throwable) {}
"""
assert old in s, "bloco GPS nativo não encontrado"
s = s.replace(old, new, 1)

old = """    @JavascriptInterface fun getLastKnownLocation(): String {
        val loc = ultimaLocalizacao ?: return ""
        return JSONObject()
            .put("lat", loc.latitude).put("lng", loc.longitude)
            .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
            .put("ts", loc.time).put("mock", ehSimulada(loc))
            .put("provider", loc.provider ?: "").toString()
    }

    @JavascriptInterface fun isMockLocation(): Boolean =
        ultimaLocalizacao?.let { ehSimulada(it) } ?: false
"""
new = """    @JavascriptInterface fun getLastKnownLocation(): String {
        val loc = ultimaLocalizacao
        if (loc != null) {
            return JSONObject()
                .put("lat", loc.latitude).put("lng", loc.longitude)
                .put("acc", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 999.0)
                .put("ts", loc.time).put("mock", ehSimulada(loc))
                .put("provider", loc.provider ?: "").toString()
        }
        // Sobrevive ao encerramento do processo e ao reinício da aplicação.
        return try {
            activity.getSharedPreferences("mutaca_device_location_v1", 0)
                .getString("last_location", "") ?: ""
        } catch (_: Throwable) { "" }
    }

    @JavascriptInterface fun isMockLocation(): Boolean {
        val loc = ultimaLocalizacao
        if (loc != null) return ehSimulada(loc)
        return try {
            val raw = activity.getSharedPreferences("mutaca_device_location_v1", 0)
                .getString("last_location", "") ?: return false
            JSONObject(raw).optBoolean("mock", false)
        } catch (_: Throwable) { false }
    }
"""
assert old in s, "bloco getLastKnownLocation não encontrado"
s = s.replace(old, new, 1)

old = """    @JavascriptInterface fun openMap(lat: Double, lng: Double, rotulo: String): Boolean {
        val q = Uri.encode("$lat,$lng($rotulo)")
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$q"))
            .setPackage("com.google.android.apps.maps")
        return try {
            activity.startActivity(geo); true
        } catch (e: Throwable) {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lng")))
                true
            } catch (e2: Throwable) { false }
        }
    }

    @JavascriptInterface fun openExternal(url: String): Boolean {
        return try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))); true
        } catch (e: Throwable) { false }
    }
"""
new = """    @JavascriptInterface fun openMap(lat: Double, lng: Double, rotulo: String): Boolean {
        if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
        val q = Uri.encode("$lat,$lng($rotulo)")
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lng?q=$q"))
        return try {
            // Preferir Google Maps quando instalado; se não existir, abrir
            // o selector de mapas do Android e, por fim, o URL web oficial.
            val google = Intent(geo).setPackage("com.google.android.apps.maps")
            try {
                activity.startActivity(google)
            } catch (_: Throwable) {
                try { activity.startActivity(geo) }
                catch (_: Throwable) {
                    activity.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://www.google.com/maps/search/?api=1&query=$lat,$lng")))
                }
            }
            true
        } catch (_: Throwable) { false }
    }

    @JavascriptInterface fun openExternal(url: String): Boolean {
        return try {
            val uri = Uri.parse(url)
            val scheme = (uri.scheme ?: "").lowercase()
            if (scheme !in setOf("https", "http", "tel", "sms", "smsto", "mailto", "geo", "whatsapp")) return false
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri)); true
        } catch (_: Throwable) { false }
    }
"""
assert old in s, "bloco mapa/links não encontrado"
s = s.replace(old, new, 1)
bridge.write_text(s, encoding="utf-8")
print("Actualização nativa aplicada: GPS persistente, Google Maps com fallback e validação de links externos.")
