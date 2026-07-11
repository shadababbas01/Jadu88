package com.example.paymentpanel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-checks for pending withdrawals as soon as the device finishes booting, instead of waiting
 * for the next FCM push or a manual app open, if a login session is already persisted.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (ApiSender.hasToken()) {
            WithdrawalManager.start();
        }
    }
}
