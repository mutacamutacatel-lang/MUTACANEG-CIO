package com.mutacanegocio.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.TelecomManager;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SmsManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.util.ArrayList;
import java.util.List;

public final class MutacaCallBridge {
    private static final int REQ_CALL = 4401;
    private static final long RING_WINDOW_MS = 2000L;
    private static final long CALL_TIMEOUT_MS = 20000L;

    private final Activity activity;
    private final WebView web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<TelephonyManager> listened = new ArrayList<>();
    private String pendingNumber, pendingToken;
    private boolean finished = true, sawRinging = false, sawOffhook = false;

    private final Runnable ringDone = new Runnable() {
        @Override public void run() {
            if (finished || !sawRinging) return;
            if (endCall()) finish(true, "", false);
            else finish(false, "NAO_DESLIGOU", false);
        }
    };
    private final Runnable timeout = new Runnable() {
        @Override public void run() {
            if (finished) return;
            finish(false, sawOffhook ? "NUMERO_IMPROPRIO" : "CHAMADA_NAO_COMPLETOU", true);
        }
    };

    @SuppressWarnings("deprecation")
    private final PhoneStateListener stateListener = new PhoneStateListener() {
        @Override public void onCallStateChanged(int state, String incomingNumber) {
            if (finished) return;
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                sawRinging = true;
                main.removeCallbacks(ringDone);
                main.postDelayed(ringDone, RING_WINDOW_MS);
            } else if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
                sawOffhook = true;
            } else if (state == TelephonyManager.CALL_STATE_IDLE && (sawRinging || sawOffhook)) {
                if (sawRinging) finish(false, "CHAMADA_NAO_COMPLETOU", false);
                else finish(false, "CHAMADA_NAO_COMPLETOU", false);
            }
        }
    };

    public MutacaCallBridge(Activity activity, WebView web) {
        this.activity = activity;
        this.web = web;
    }

    @JavascriptInterface
    public void validarNumeroPorChamada(final String numero, final String token) {
        main.post(new Runnable() { @Override public void run() { start(numero, token); }});
    }

    @JavascriptInterface
    public boolean sendSms(String numero, String texto) {
        if (numero == null || numero.trim().isEmpty() || texto == null || texto.isEmpty()) return false;
        if (Build.VERSION.SDK_INT >= 23 &&
                activity.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            main.post(new Runnable() { @Override public void run() {
                activity.requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 4402);
            }});
            return false;
        }
        try {
            SmsManager sms = Build.VERSION.SDK_INT >= 31
                    ? activity.getSystemService(SmsManager.class) : SmsManager.getDefault();
            if (sms == null) return false;
            ArrayList<String> parts = sms.divideMessage(texto);
            if (parts.size() > 1) sms.sendMultipartTextMessage(numero, null, parts, null, null);
            else sms.sendTextMessage(numero, null, texto, null, null);
            return true;
        } catch (Throwable e) { return false; }
    }

    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_CALL || finished) return;
        boolean granted = results.length > 0;
        for (int result : results) if (result != PackageManager.PERMISSION_GRANTED) granted = false;
        if (granted) {
            String number = pendingNumber, token = pendingToken;
            finished = true;
            pendingNumber = null; pendingToken = null;
            start(number, token);
        } else finish(false, "SEM_PERMISSAO", false);
    }

    private void start(String raw, String token) {
        if (!finished) { respond(token, false, "CHAMADA_EM_CURSO"); return; }
        String number = raw == null ? "" : raw.replaceAll("[^0-9+]", "");
        if (number.replace("+", "").length() < 7 || number.replace("+", "").length() > 15) {
            respond(token, false, "NUMERO_IMPROPRIO"); return;
        }
        pendingNumber = number; pendingToken = token;
        finished = false; sawRinging = false; sawOffhook = false;

        String[] required = Build.VERSION.SDK_INT >= 26
                ? new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS}
                : new String[]{Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE};
        List<String> missing = new ArrayList<>();
        for (String permission : required) {
            if (Build.VERSION.SDK_INT >= 23 &&
                    activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
        }
        if (!missing.isEmpty()) {
            activity.requestPermissions(missing.toArray(new String[0]), REQ_CALL);
            return;
        }

        TelephonyManager base = (TelephonyManager) activity.getSystemService(Context.TELEPHONY_SERVICE);
        if (base == null || !simReady(base)) { finish(false, "SIM_NAO_INSERIDO", false); return; }
        if (!networkReady(base)) { finish(false, "SEM_COBERTURA", false); return; }
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom != null && telecom.isInCall()) { finish(false, "CHAMADA_EM_CURSO", false); return; }
        } catch (Throwable ignored) {}

        listen(base);
        main.postDelayed(timeout, CALL_TIMEOUT_MS);
        try {
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            if (telecom == null) { finish(false, "CHAMADA_NAO_COMPLETOU", false); return; }
            Bundle extras = new Bundle();
            telecom.placeCall(Uri.fromParts("tel", number, null), extras);
        } catch (SecurityException e) { finish(false, "SEM_PERMISSAO", false); }
          catch (Throwable e) { finish(false, "CHAMADA_NAO_COMPLETOU", false); }
    }

    private boolean simReady(TelephonyManager tm) {
        try {
            SubscriptionManager sm = (SubscriptionManager) activity.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            List<SubscriptionInfo> active = sm == null ? null : sm.getActiveSubscriptionInfoList();
            if (active == null || active.isEmpty()) return false;
            for (SubscriptionInfo sub : active) {
                TelephonyManager t = tm.createForSubscriptionId(sub.getSubscriptionId());
                if (t != null && t.getSimState() == TelephonyManager.SIM_STATE_READY) return true;
            }
            return false;
        } catch (Throwable e) {
            try { return tm.getSimState() == TelephonyManager.SIM_STATE_READY; }
            catch (Throwable ignored) { return false; }
        }
    }

    private boolean networkReady(TelephonyManager tm) {
        try {
            ServiceState state = tm.getServiceState();
            if (state != null && state.getState() != ServiceState.STATE_IN_SERVICE) return false;
            return tm.getNetworkOperator() != null && !tm.getNetworkOperator().trim().isEmpty();
        } catch (Throwable e) { return false; }
    }

    @SuppressWarnings("deprecation")
    private void listen(TelephonyManager base) {
        unlisten();
        try {
            listened.add(base);
            base.listen(stateListener, PhoneStateListener.LISTEN_CALL_STATE);
            SubscriptionManager sm = (SubscriptionManager) activity.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            List<SubscriptionInfo> active = sm == null ? null : sm.getActiveSubscriptionInfoList();
            if (active != null) for (SubscriptionInfo sub : active) {
                TelephonyManager t = base.createForSubscriptionId(sub.getSubscriptionId());
                if (t != null && !listened.contains(t)) {
                    listened.add(t);
                    t.listen(stateListener, PhoneStateListener.LISTEN_CALL_STATE);
                }
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void unlisten() {
        for (TelephonyManager tm : listened) {
            try { tm.listen(stateListener, PhoneStateListener.LISTEN_NONE); } catch (Throwable ignored) {}
        }
        listened.clear();
    }

    private boolean endCall() {
        // API publica a partir do Android 9 (API 28); exige ANSWER_PHONE_CALLS.
        if (Build.VERSION.SDK_INT < 28) return false;
        try {
            if (activity.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS)
                    != PackageManager.PERMISSION_GRANTED) return false;
            TelecomManager telecom = (TelecomManager) activity.getSystemService(Context.TELECOM_SERVICE);
            return telecom != null && telecom.endCall();
        } catch (Throwable e) { return false; }
    }

    private void finish(boolean ok, String reason, boolean tryEnd) {
        if (finished) return;
        finished = true;
        main.removeCallbacks(ringDone);
        main.removeCallbacks(timeout);
        unlisten();
        if (tryEnd) endCall();
        String token = pendingToken;
        pendingNumber = null; pendingToken = null;
        if (token != null) respond(token, ok, reason);
    }

    private void respond(final String token, final boolean ok, final String reason) {
        final String js = "window.__mcbChamadaResultado&&window.__mcbChamadaResultado(" +
                JSONObjectQuote.quote(token) + "," + (ok ? "true" : "false") + "," +
                JSONObjectQuote.quote(reason == null ? "" : reason) + ")";
        main.post(new Runnable() { @Override public void run() {
            try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {}
        }});
    }

    private static final class JSONObjectQuote {
        static String quote(String s) {
            if (s == null) return "\"\"";
            StringBuilder b = new StringBuilder("\"");
            for (int i=0;i<s.length();i++) {
                char c=s.charAt(i);
                if (c=='\\' || c=='"') b.append('\\').append(c);
                else if (c=='\n') b.append("\\n");
                else if (c=='\r') b.append("\\r");
                else if (c<32) b.append(String.format("\\u%04x",(int)c));
                else b.append(c);
            }
            return b.append('"').toString();
        }
    }
}
