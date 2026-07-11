package com.example.paymentpanel;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;

import androidx.core.content.ContextCompat;

/** Resolves a saved logical SIM slot to the currently active subscription and call account. */
public final class SimSubscriptionResolver {

    public static final class Resolution {
        public final boolean available;
        public final int slotIndex;
        public final int subscriptionId;
        public final PhoneAccountHandle phoneAccountHandle;
        public final String carrierName;
        public final String error;

        private Resolution(boolean available, int slotIndex, int subscriptionId,
                           PhoneAccountHandle phoneAccountHandle, String carrierName, String error) {
            this.available = available;
            this.slotIndex = slotIndex;
            this.subscriptionId = subscriptionId;
            this.phoneAccountHandle = phoneAccountHandle;
            this.carrierName = carrierName;
            this.error = error;
        }

        static Resolution unavailable(int slot, String error) {
            return new Resolution(false, slot, SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                    null, "", error);
        }
    }

    private final Context context;

    public SimSubscriptionResolver(Context context) {
        this.context = context.getApplicationContext();
    }

    public Resolution resolve(PaymentProvider provider) {
        Integer slot = PaymentSettingsManager.get().getSelectedSimSlot(provider);
        if (slot == null) {
            return Resolution.unavailable(-1,
                    "Please select a SIM for " + provider.displayName + " in Payment settings.");
        }
        return resolveSlot(slot);
    }

    public Resolution resolveSlot(int slot) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED) {
            return Resolution.unavailable(slot,
                    "Phone permission is required to use the selected SIM.");
        }

        SubscriptionManager manager = context.getSystemService(SubscriptionManager.class);
        if (manager == null) {
            return Resolution.unavailable(slot, "SIM information is unavailable on this device.");
        }

        SubscriptionInfo info;
        try {
            info = manager.getActiveSubscriptionInfoForSimSlotIndex(slot);
        } catch (SecurityException e) {
            return Resolution.unavailable(slot,
                    "Phone permission is required to use the selected SIM.");
        }
        if (info == null) {
            return Resolution.unavailable(slot,
                    "SIM " + (slot + 1) + " is not currently available.");
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return Resolution.unavailable(slot,
                    "Reliable automatic SIM calling requires Android 13 or newer on this device.");
        }

        PhoneAccountHandle handle = findPhoneAccountHandle(info.getSubscriptionId());
        if (handle == null) {
            return Resolution.unavailable(slot,
                    "The selected SIM cannot be used for calls on this device.");
        }

        CharSequence carrier = info.getCarrierName();
        return new Resolution(true, slot, info.getSubscriptionId(), handle,
                carrier == null ? "" : carrier.toString(), "");
    }

    private PhoneAccountHandle findPhoneAccountHandle(int subscriptionId) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null;
        TelecomManager telecomManager = context.getSystemService(TelecomManager.class);
        TelephonyManager telephonyManager = context.getSystemService(TelephonyManager.class);
        if (telecomManager == null || telephonyManager == null) return null;
        try {
            for (PhoneAccountHandle handle : telecomManager.getCallCapablePhoneAccounts()) {
                if (telephonyManager.getSubscriptionId(handle) == subscriptionId) return handle;
            }
        } catch (SecurityException | UnsupportedOperationException ignored) {
            return null;
        }
        return null;
    }

    public String getSlotLabel(int slot) {
        Resolution resolution = resolveSlot(slot);
        String base = "SIM " + (slot + 1);
        if (resolution.available && !resolution.carrierName.isEmpty()) {
            return base + " — " + resolution.carrierName;
        }
        return base + " — Not available";
    }
}
