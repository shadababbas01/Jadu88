package com.example.paymentpanel;

import android.app.Application;

public final class PaymentApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        SessionManager.initialize(this);
        PaymentSettingsManager.initialize(this);
        ApiSender.initialize(this);
        WithdrawalManager.init(this);
        UssdManager.init(this);
    }
}
