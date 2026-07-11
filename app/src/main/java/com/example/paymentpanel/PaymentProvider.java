package com.example.paymentpanel;

public enum PaymentProvider {
    BKASH(ProviderUtils.BKASH, "bKash"),
    NAGAD(ProviderUtils.NAGAD, "Nagad");

    public final String apiName;
    public final String displayName;

    PaymentProvider(String apiName, String displayName) {
        this.apiName = apiName;
        this.displayName = displayName;
    }

    public static PaymentProvider fromNormalized(String provider) {
        if (ProviderUtils.BKASH.equals(provider)) return BKASH;
        if (ProviderUtils.NAGAD.equals(provider)) return NAGAD;
        return null;
    }
}
