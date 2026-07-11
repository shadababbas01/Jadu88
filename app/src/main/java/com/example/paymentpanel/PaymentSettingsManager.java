package com.example.paymentpanel;

import android.content.Context;

/** Encrypted, provider-specific SIM and PIN settings. SIM slots are zero-based internally. */
public final class PaymentSettingsManager {

    private static final String BKASH_SLOT = "payment_bkash_slot";
    private static final String NAGAD_SLOT = "payment_nagad_slot";
    private static final String BKASH_PIN = "payment_bkash_pin";
    private static final String NAGAD_PIN = "payment_nagad_pin";

    private static volatile PaymentSettingsManager instance;
    private final SecurePreferences securePreferences;

    private PaymentSettingsManager(Context context) {
        securePreferences = new SecurePreferences(context);
    }

    public static void initialize(Context context) {
        if (instance == null) {
            synchronized (PaymentSettingsManager.class) {
                if (instance == null) instance = new PaymentSettingsManager(context);
            }
        }
    }

    public static PaymentSettingsManager get() {
        if (instance == null) {
            throw new IllegalStateException("PaymentSettingsManager is not initialized");
        }
        return instance;
    }

    public synchronized boolean saveSettings(
            int bkashSlot, String bkashPin, int nagadSlot, String nagadPin) {
        if (!isValidSlot(bkashSlot) || !isValidSlot(nagadSlot)
                || isBlank(bkashPin) || isBlank(nagadPin)) return false;
        boolean saved = securePreferences.putString(BKASH_SLOT, String.valueOf(bkashSlot));
        saved &= securePreferences.putString(BKASH_PIN, bkashPin);
        saved &= securePreferences.putString(NAGAD_SLOT, String.valueOf(nagadSlot));
        saved &= securePreferences.putString(NAGAD_PIN, nagadPin);
        if (!saved) clear();
        return saved;
    }

    public Integer getSelectedSimSlot(PaymentProvider provider) {
        String value = securePreferences.getString(slotKey(provider));
        if (value == null) return null;
        try {
            int slot = Integer.parseInt(value);
            return isValidSlot(slot) ? slot : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public String getSavedPin(PaymentProvider provider) {
        String pin = securePreferences.getString(pinKey(provider));
        return pin == null ? "" : pin;
    }

    public boolean isConfigured(PaymentProvider provider) {
        return getSelectedSimSlot(provider) != null && !isBlank(getSavedPin(provider));
    }

    public boolean areAllProvidersConfigured() {
        return isConfigured(PaymentProvider.BKASH) && isConfigured(PaymentProvider.NAGAD);
    }

    public void clear() {
        securePreferences.remove(BKASH_SLOT, NAGAD_SLOT, BKASH_PIN, NAGAD_PIN);
    }

    private static String slotKey(PaymentProvider provider) {
        return provider == PaymentProvider.NAGAD ? NAGAD_SLOT : BKASH_SLOT;
    }

    private static String pinKey(PaymentProvider provider) {
        return provider == PaymentProvider.NAGAD ? NAGAD_PIN : BKASH_PIN;
    }

    private static boolean isValidSlot(int slot) {
        return slot == 0 || slot == 1;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isEmpty();
    }
}
