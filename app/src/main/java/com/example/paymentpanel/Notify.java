package com.example.paymentpanel;

import android.util.Log;

/**
 * Central logging helper. User-facing Toasts are reserved for approved create-withdrawal results.
 *
 * SECURITY: never pass a PIN, bearer token, OTP, or full FCM token to these methods.
 * Logs are world-readable on debug builds.
 */
public final class Notify {

    private Notify() {}

    /** Logcat only. */
    public static void log(String tag, String message) {
        Log.d(tag, message);
    }

    public static void error(String tag, String message) {
        Log.e(tag, message);
    }

    /** Debug event. Kept off-screen so background processing does not interrupt the user. */
    public static void event(String tag, String message) {
        Log.d(tag, message);
    }

    /** Error event. Kept off-screen; callers explicitly opt in to user feedback when needed. */
    public static void eventError(String tag, String message) {
        Log.e(tag, message);
    }
}
