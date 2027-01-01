package com.mutacanegocio.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;

public final class MutacaSmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null ||
            !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) return;
        try {
            SmsMessage[] mensagens = Telephony.Sms.Intents.getMessagesFromIntent(intent);
            if (mensagens == null || mensagens.length == 0) return;
            StringBuilder corpo = new StringBuilder();
            String remetente = "";
            for (SmsMessage mensagem : mensagens) {
                if (mensagem == null) continue;
                if (remetente.isEmpty() && mensagem.getOriginatingAddress() != null) {
                    remetente = mensagem.getOriginatingAddress();
                }
                String parte = mensagem.getMessageBody();
                if (parte != null) corpo.append(parte);
            }
            if (corpo.length() > 0) {
                MutacaSmsBridge.entregarSmsRecebido(corpo.toString(), remetente);
            }
        } catch (Throwable ignored) {}
    }
}
