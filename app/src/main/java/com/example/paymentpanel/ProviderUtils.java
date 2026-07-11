package com.example.paymentpanel;

import java.util.Locale;

/**
 * Provider normalization and USSD channel-code mapping.
 *
 * Supported providers:
 *   bkash -> *247#
 *   nagad -> *167#
 * Anything else is treated as unsupported (callers must reject the withdrawal safely).
 */
public final class ProviderUtils {

    private ProviderUtils() {}

    public static final String BKASH = "bkash";
    public static final String NAGAD = "nagad";

    /**
     * Normalizes raw provider strings.
     * "bkash" / "bKash" / "BKASH" -> "bkash"
     * "nagad" / "NAGAD"           -> "nagad"
     * Unsupported / null / empty  -> "" (empty)
     */
    public static String normalizeProvider(String raw) {
        if (raw == null) {
            return "";
        }
        String p = raw.trim().toLowerCase(Locale.ROOT);
        switch (p) {
            case "bkash":
                return BKASH;
            case "nagad":
                return NAGAD;
            default:
                return "";
        }
    }

    /** Maps a normalized provider to its USSD channel code, or null if unsupported. */
    public static String channelCodeFor(String normalizedProvider) {
        if (BKASH.equals(normalizedProvider)) {
            return "*247#";
        }
        if (NAGAD.equals(normalizedProvider)) {
            return "*167#";
        }
        return null;
    }

    /** Best-effort inverse: infer a normalized provider from a known channel code. Empty if unknown. */
    public static String providerFromChannelCode(String channelCode) {
        if (channelCode == null) {
            return "";
        }
        String c = channelCode.trim();
        if ("*247#".equals(c)) {
            return BKASH;
        }
        if ("*167#".equals(c)) {
            return NAGAD;
        }
        return "";
    }

    public static boolean isSupported(String normalizedProvider) {
        return BKASH.equals(normalizedProvider) || NAGAD.equals(normalizedProvider);
    }
}
