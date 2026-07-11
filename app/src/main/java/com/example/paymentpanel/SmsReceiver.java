package com.example.paymentpanel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.telephony.SmsMessage;
import android.util.Log;

import java.util.Locale;

public class SmsReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {

        Bundle bundle = intent.getExtras();

        if (bundle == null) return;

        Object[] pdus = (Object[]) bundle.get("pdus");
        String format = bundle.getString("format");

        if (pdus == null) return;

        // A single logical SMS may arrive as multiple concatenated PDU parts in one broadcast;
        // reassemble them into one message before classifying, otherwise a provider message that
        // spans a segment boundary gets processed as a truncated fragment (missing TrxID/amount).
        String senderId = null;
        StringBuilder fullBody = new StringBuilder();
        for (Object pdu : pdus) {
            SmsMessage sms = SmsMessage.createFromPdu((byte[]) pdu, format);
            if (sms == null) continue;
            if (senderId == null) {
                senderId = sms.getDisplayOriginatingAddress();
            }
            CharSequence part = sms.getMessageBody();
            if (part != null) {
                fullBody.append(part);
            }
        }

        if (senderId == null || fullBody.length() == 0) {
            return;
        }
        String rawMessage = fullBody.toString();
        String msg = rawMessage.toLowerCase(Locale.ROOT);

        // Cash-in confirmations are already reported through the withdrawal-result API
        // (the USSD flow this app drives is itself a cash-in); skip the audit report here
        // so the same event isn't reported twice.
        if (msg.contains("cash in")) {
            return;
        }

        boolean isBkash = senderId.equals("bKash") && msg.contains("cash out");

        boolean isNagad = senderId.equals("NAGAD") && msg.contains("cash out received");

        if (isBkash || isNagad) {

            SmsData data = SmsParser.parse(rawMessage);

            String deviceId =
                    DeviceUtils.getDeviceId(context);

            if (ApiSender.hasToken()) {
                ApiSender.sendSmsToServer(
                        data.trxId,
                        deviceId,
                        data.rawMessage,
                        data.amount,
                        data.provider,
                        data.sender,
                        data.transactionType,
                        data.receivedAt
                );

            } else {
                Log.e("SmsReceiver", "Auth unavailable; SMS report skipped");
            }
        }
    }
}
