package com.example.paymentpanel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.telephony.SmsMessage;
import android.util.Log;

public class SmsReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {

        Bundle bundle = intent.getExtras();

        if (bundle == null) return;

        Object[] pdus = (Object[]) bundle.get("pdus");

        if (pdus == null) return;

        for (Object pdu : pdus) {

            SmsMessage sms = SmsMessage.createFromPdu((byte[]) pdu);

            String senderId = sms.getDisplayOriginatingAddress();
            String rawMessage = sms.getMessageBody();

            Log.d("SMS_SENDER", senderId);
            Log.d("SMS_RECEIVED", rawMessage);

            if (senderId == null || rawMessage == null) {
                continue;
            }

            String msg = rawMessage.toLowerCase();

            boolean isBkash = senderId.equals("bKash")
                    && (msg.contains("cash out") || msg.contains("cash in"));

            boolean isNagad = senderId.equals("NAGAD")
                    && (msg.contains("cash out received") || msg.contains("cash in successful"));

            if (isBkash || isNagad) {

                SmsData data = SmsParser.parse(rawMessage);

                String deviceId =
                        DeviceUtils.getDeviceId(context);

                // 🔥 LOG TOKEN STATUS
                if (ApiSender.hasToken()) {
                    Log.d("TOKEN_STATUS", "TOKEN IS AVAILABLE");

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
                    Log.e("TOKEN_STATUS", "TOKEN NOT AVAILABLE - SKIPPING API CALL");
                }
            }
        }
    }
}