package com.example.paymentpanel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

/**
 * Central log + Toast helper so every step of the flow is visible in Logcat and on screen.
 *
 * SECURITY: never pass a PIN, bearer token, OTP, or full FCM token to these methods.
 * Toasts are user-visible and logs are world-readable on debug builds.
 */
public final class Notify {

    private Notify() {}

    /** Shared Logcat tag mirrored for EVERY toast, so all toasts are greppable in one place. */
    public static final String TOAST_TAG = "TOAST";

    private static Context app;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static void init(Context context) {
        if (context != null && app == null) {
            app = context.getApplicationContext();
        }
    }

    /** Logcat only. */
    public static void log(String tag, String message) {
        Log.d(tag, message);
    }

    public static void error(String tag, String message) {
        Log.e(tag, message);
    }

    /** Toast (main thread) + a mirrored Logcat line under the shared TOAST tag. */
    public static void toast(final String message) {
        if (message == null) return;
        Log.d(TOAST_TAG, message);
        if (app == null) return;
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_SHORT).show());
    }

    /** Log (debug) + Toast together — the default for visible events. */
    public static void event(String tag, String message) {
        Log.d(tag, message);
        toast(message);
    }

    /** Log (error) + Toast together — for failures. */
    public static void eventError(String tag, String message) {
        Log.e(tag, message);
        toast(message);
    }
}
