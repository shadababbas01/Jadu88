package com.example.paymentpanel;

import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;
import java.util.Locale;

public class FcmService extends FirebaseMessagingService {
    private static final String TAG = "FcmService";

    @Override
    public void onNewToken(@NonNull String token) {
        super.onNewToken(token);
        Log.d(TAG, "New FCM token: " + token);
        ApiSender.setFcmToken(token);
        if (ApiSender.hasToken()) {
            // Auth available -> register immediately.
            ApiSender.registerFcm();
        } else {
            // No auth yet -> will be registered on the next login success.
            Log.d(TAG, "Auth token absent; FCM registration deferred until login");
        }
    }

    @Override
    public void onMessageReceived(@NonNull RemoteMessage remoteMessage) {
        super.onMessageReceived(remoteMessage);

        String title = null;
        String body = null;
        RemoteMessage.Notification notification = remoteMessage.getNotification();
        if (notification != null) {
            title = notification.getTitle();
            body = notification.getBody();
        }

        Map<String, String> data = remoteMessage.getData();

        // Fall back to the data payload when there is no notification block (data-only message).
        if (TextUtils.isEmpty(title) && data.containsKey("title")) {
            title = data.get("title");
        }
        if (TextUtils.isEmpty(body)) {
            if (data.containsKey("body")) {
                body = data.get("body");
            } else if (data.containsKey("message")) {
                body = data.get("message");
            }
        }

        Log.d(TAG, "FCM message received (dataPresent=" + !data.isEmpty() + ")");

        // Build the text to surface to the user.
        String toastText;
        if (!TextUtils.isEmpty(title) && !TextUtils.isEmpty(body)) {
            toastText = title + ": " + body;
        } else if (!TextUtils.isEmpty(body)) {
            toastText = body;
        } else if (!TextUtils.isEmpty(title)) {
            toastText = title;
        } else if (!data.isEmpty()) {
            toastText = "New payment notification received";
        } else {
            toastText = "New notification received";
        }

        showToast(toastText);

        // A withdrawal push should kick off the flow immediately, whether or not the UI is open.
        maybeTriggerWithdrawal(title, body, data);
    }

    /**
     * Decides whether this push is a supported withdrawal trigger and, if so, asks the queue to
     * fetch + process. Provider is read from the data payload first, then inferred from the text.
     *
     * Provider is read from data["bank_name"] / data["provider"], then inferred from text.
     */
    private void maybeTriggerWithdrawal(String title, String body, Map<String, String> data) {
        // Request foreground priority as early as possible in the push-handling path, before the
        // withdraw-requests network round trip even starts, so the process has already been
        // promoted to foreground by the time UssdManager attempts to launch the USSD call.
        WithdrawalForegroundService.start(getApplicationContext());

        // 1) Prefer an explicit provider field in the data payload.
        String raw = data != null ? data.get("bank_name") : null;
        if (TextUtils.isEmpty(raw) && data != null) raw = data.get("provider");
        String provider = ProviderUtils.normalizeProvider(raw == null ? "" : raw);

        // 2) Fall back to scanning the visible text for a provider keyword.
        if (provider.isEmpty()) {
            String hay = ((title == null ? "" : title) + " " + (body == null ? "" : body))
                    .toLowerCase(Locale.ROOT);
            if (hay.contains("bkash")) {
                provider = ProviderUtils.BKASH;
            } else if (hay.contains("nagad")) {
                provider = ProviderUtils.NAGAD;
            }
        }

        // Both bKash and Nagad are supported. An unknown provider still triggers a safe fetch;
        // unsupported documents are filtered by WithdrawalManager.
        WithdrawalManager.onPushTrigger(provider);
    }

    /** Toasts must run on the main thread; FCM callbacks arrive on a background thread. */
    private void showToast(final String text) {
        if (text == null) return;
        Log.d(Notify.TOAST_TAG, text); // mirror every toast under the shared TOAST tag
        final android.content.Context context = getApplicationContext();
        TopToast.show(context, text, Toast.LENGTH_LONG);
    }
}
