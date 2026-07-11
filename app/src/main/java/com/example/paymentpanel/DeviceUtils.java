package com.example.paymentpanel;

import android.content.Context;
import android.os.Build;
import android.provider.Settings;

import java.util.Locale;
public final class DeviceUtils {

    private DeviceUtils() {}

    public static String getDeviceId(Context context) {
        SessionManager.initialize(context);
        return SessionManager.get().getOrCreateInstallationId();
    }

    /** Returns a user-facing device name such as "Samsung Galaxy F62". */
    public static String getDeviceName(Context context) {
        String manufacturer = clean(Build.MANUFACTURER);
        String friendlyName = clean(Settings.Global.getString(
                context.getContentResolver(), Settings.Global.DEVICE_NAME));
        if (friendlyName.isEmpty()) friendlyName = clean(Build.MODEL);

        String displayManufacturer = titleCase(manufacturer);
        if (friendlyName.toLowerCase(Locale.ROOT)
                .startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return titleCaseFirst(friendlyName);
        }
        if (displayManufacturer.isEmpty()) return titleCaseFirst(friendlyName);
        return displayManufacturer + (friendlyName.isEmpty() ? "" : " " + friendlyName);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static String titleCase(String value) {
        if (value.isEmpty()) return "";
        String[] words = value.toLowerCase(Locale.ROOT).split("\\s+");
        StringBuilder result = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) continue;
            if (result.length() > 0) result.append(' ');
            result.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return result.toString();
    }

    private static String titleCaseFirst(String value) {
        if (value.isEmpty()) return "";
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }
}
