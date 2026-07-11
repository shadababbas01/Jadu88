package com.example.paymentpanel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Toast;

/** Displays all application Toast messages consistently near the top of the screen. */
public final class TopToast {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int TOP_OFFSET_DP = 64;

    private TopToast() {}

    public static void show(Context context, String message, int duration) {
        if (context == null || message == null) return;
        Context appContext = context.getApplicationContext();
        MAIN.post(() -> {
            Toast toast = Toast.makeText(appContext, message, duration);
            int offsetPx = Math.round(TOP_OFFSET_DP
                    * appContext.getResources().getDisplayMetrics().density);
            toast.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, offsetPx);
            toast.show();
        });
    }
}
