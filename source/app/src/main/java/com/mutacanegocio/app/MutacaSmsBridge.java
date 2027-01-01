package com.mutacanegocio.app;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

public final class MutacaSmsBridge {
    private static final int REQ_SMS = 4403;
    private final Activity activity;
    private final WebView webView;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<WebView> webViewRef;

    public MutacaSmsBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        webViewRef = new WeakReference<>(webView);
    }

    @JavascriptInterface
    public boolean prepararRecepcaoSms() {
        boolean enviar = permitido(Manifest.permission.SEND_SMS);
        boolean receber = permitido(Manifest.permission.RECEIVE_SMS);
        if (enviar && receber) return true;
        handler.post(() -> {
            if (activity.isFinishing()) return;
            activity.requestPermissions(new String[]{
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_SMS
            }, REQ_SMS);
        });
        return false;
    }

    @JavascriptInterface
    public boolean sendSms(final String numero, final String texto) {
        if (numero == null || numero.trim().isEmpty() || texto == null || texto.trim().isEmpty()) return false;
        if (!permitido(Manifest.permission.SEND_SMS) || !permitido(Manifest.permission.RECEIVE_SMS)) return false;
        try {
            SmsManager sms = obterSmsManager();
            if (sms == null) return false;
            ArrayList<String> partes = sms.divideMessage(texto);
            if (partes == null || partes.isEmpty()) return false;
            if (partes.size() > 1) {
                ArrayList<android.app.PendingIntent> sent = null;
                sms.sendMultipartTextMessage(numero, null, partes, null, null);
            } else {
                sms.sendTextMessage(numero, null, texto, null, null);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private SmsManager obterSmsManager() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                int subId = SubscriptionManager.getDefaultSmsSubscriptionId();
                if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    return SmsManager.getSmsManagerForSubscriptionId(subId);
                }
                SmsManager manager = activity.getSystemService(SmsManager.class);
                if (manager != null) return manager;
            }
        } catch (Throwable ignored) {}
        try { return SmsManager.getDefault(); } catch (Throwable ignored) { return null; }
    }

    private boolean permitido(String permission) {
        return Build.VERSION.SDK_INT < 23 ||
            activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    public void onRequestPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode != REQ_SMS) return;
        boolean granted = grantResults != null && grantResults.length >= 2;
        if (granted) {
            for (int result : grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) { granted = false; break; }
            }
        }
        final boolean ok = granted && permitido(Manifest.permission.SEND_SMS)
                && permitido(Manifest.permission.RECEIVE_SMS);
        handler.post(() -> {
            try {
                webView.evaluateJavascript("window.__mcbSmsPermissionResult&&window.__mcbSmsPermissionResult(" + ok + ")", null);
            } catch (Throwable ignored) {}
        });
    }

    public static void entregarSmsRecebido(final String texto, final String remetente) {
        final WebView view = webViewRef != null ? webViewRef.get() : null;
        if (view == null || texto == null) return;
        final String js = "window.__mcbSmsRecebido&&window.__mcbSmsRecebido("
                + org.json.JSONObject.quote(texto) + ","
                + org.json.JSONObject.quote(remetente == null ? "" : remetente) + ");";
        view.post(() -> {
            try { view.evaluateJavascript(js, null); } catch (Throwable ignored) {}
        });
    }
}
