package com.example.paymentpanel;

import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Single place that talks to the backend.
 *
 * Auth rules:
 *  - The bearer token comes ONLY from the native login response or encrypted session restore.
 *  - No hard-coded JWT anywhere.
 *  - On HTTP 401 we clear the token, flag login-required, and stop the queue.
 *
 * Logging rules:
 *  - Never log the bearer token, the FCM token value, or any PIN/financial secret.
 *  - Log only safe debug info: present yes/no, lengths, HTTP response codes.
 */
public class ApiSender {

    private static final String TAG = "ApiSender";

    // Runtime copy of the token. The durable copy is encrypted by SessionManager.
    private static volatile String authToken = null;
    private static volatile String fcmToken = null;
    private static volatile boolean loginRequired = false;
    private static volatile Context appContext;

    /** Callback for the withdrawal-result API so the queue can decide remove vs. retry. */
    public interface ResultCallback {
        void onResult(boolean success, int httpCode, String serverMessage);
    }

    // ---------------------------------------------------------------------------------
    // Auth token
    // ---------------------------------------------------------------------------------

    public static void initialize(Context context) {
        appContext = context.getApplicationContext();
        SessionManager.initialize(appContext);
        boolean usableSession = SessionManager.get().hasUsableSession();
        String storedToken = usableSession ? SessionManager.get().getAccessToken() : "";
        authToken = storedToken.isEmpty() ? null : storedToken;
        loginRequired = !usableSession;
    }

    public static void setAuthToken(String token) {
        authToken = token;
        loginRequired = false;
        Log.d(TAG, "Auth token set (present=" + hasToken() + ")");
    }

    public static String getAuthToken() {
        return authToken;
    }

    public static boolean hasToken() {
        return authToken != null && !authToken.isEmpty();
    }

    public static void clearAuthToken() {
        authToken = null;
    }

    public static void logout() {
        authToken = null;
        fcmToken = null;
        loginRequired = true;
    }

    public static boolean isLoginRequired() {
        return loginRequired;
    }

    /** Called whenever any endpoint returns 401. Stops the world until a fresh login. */
    public static void handleUnauthorized() {
        Log.e(TAG, "401 Unauthorized - clearing token, login required");
        clearAuthToken();
        if (appContext != null) SessionManager.get().clearSession();
        loginRequired = true;
        WithdrawalManager.onUnauthorized();
        if (appContext != null) {
            Intent intent = new Intent(appContext, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            appContext.startActivity(intent);
        }
    }

    // ---------------------------------------------------------------------------------
    // FCM token
    // ---------------------------------------------------------------------------------

    public static void setFcmToken(String token) {
        fcmToken = token;
        Log.d(TAG, "FCM token cached (present=" + (token != null && !token.isEmpty()) + ")");
    }

    public static boolean hasFcmToken() {
        return fcmToken != null && !fcmToken.isEmpty();
    }

    /**
     * Registers the cached FCM token with the backend using the login bearer token.
     * No-op (deferred) if either token is missing.
     */
    public static void registerFcm() {
        if (!hasToken()) {
            Log.d(TAG, "registerFcm skipped: no auth token yet (will register after login)");
            return;
        }
        if (!hasFcmToken()) {
            Log.d(TAG, "registerFcm skipped: no FCM token yet");
            return;
        }

        final String token = authToken;
        final String fcm = fcmToken;

        Notify.event(TAG, "Registering FCM token...");

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(Config.fcmRegisterUrl());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("PUT");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);
                conn.setDoOutput(true);

                JSONObject json = new JSONObject();
                json.put("fcmToken", fcm);

                writeBody(conn, json.toString());

                int code = conn.getResponseCode();
                Notify.event(TAG, "FCM register response: " + code);
                if (code == 401) {
                    handleUnauthorized();
                }
            } catch (Exception e) {
                Notify.eventError(TAG, "FCM register failed: " + e.getClass().getSimpleName());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    // ---------------------------------------------------------------------------------
    // SMS report (kept; routed through Config + real token; no token logging)
    // ---------------------------------------------------------------------------------

    public static void sendSmsToServer(
            String trxId,
            String deviceId,
            String rawMessage,
            String amount,
            String provider,
            String sender,
            String transactionType,
            String receivedAt
    ) {
        if (!hasToken()) {
            Log.e(TAG, "sendSmsToServer skipped: no auth token");
            return;
        }
        final String token = authToken;

        Notify.event(TAG, "Reporting SMS (" + provider + ") to server...");

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(Config.messagesCreateUrl());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + token);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setDoOutput(true);

                JSONObject json = new JSONObject();
                json.put("trxId", trxId);
                json.put("deviceId", deviceId);
                json.put("rawMessage", rawMessage);
                json.put("amount", amount);
                json.put("provider", provider);
                json.put("sender", sender);
                json.put("transactionType", transactionType);
                json.put("receivedAt", receivedAt);

                writeBody(conn, json.toString());

                int code = conn.getResponseCode();
                Notify.event(TAG, "SMS report response: " + code);
                if (code == 401) {
                    handleUnauthorized();
                }
            } catch (Exception e) {
                Notify.eventError(TAG, "SMS report failed: " + e.getClass().getSimpleName());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    // ---------------------------------------------------------------------------------
    // Withdrawal result (create-withdrawal) + approved-result Toast feedback
    // ---------------------------------------------------------------------------------

    /**
     * Reports the final withdrawal result to the backend. Only approved transactions surface
     * a Toast, showing whether the create-withdrawal submission succeeded or failed.
     *
     * @param amount numeric string; sent as a number when parseable, otherwise as a string.
     * @param status one of approved/rejected/pending (see {@link ResultStatusMapper}).
     */
    public static void createWithdrawalResult(
            final Context context,
            final String withdrawalId,
            final String trxId,
            final String deviceId,
            final String rawMessage,
            final String amount,
            final String provider,
            final String sender,
            final String receiver,
            final String receivedAtIso,
            final String status,
            final ResultCallback callback
    ) {
        final boolean showApprovedFeedback = ResultStatusMapper.APPROVED.equals(status);
        if (!hasToken()) {
            Log.e(TAG, "createWithdrawalResult skipped: no auth token");
            if (showApprovedFeedback) {
                toast(context, "Approved withdrawal could not be submitted: please log in again");
            }
            if (callback != null) callback.onResult(false, 401, "No auth token");
            return;
        }

        final Context appContext = context != null ? context.getApplicationContext() : null;
        final String token = authToken;

        Notify.event(TAG, "Calling create-withdrawal API (status=" + status + ")...");

        // Build the body once. The USSD sequence has ALREADY completed, so on a network/timeout
        // failure we retry ONLY this HTTP submission (never the USSD), to avoid re-dialing and
        // double-processing the withdrawal.
        final JSONObject json = new JSONObject();
        try {
            json.put("trxId", nullIfEmpty(trxId));
            json.put("deviceId", nullIfEmpty(deviceId));
            json.put("rawMessage", nullIfEmpty(rawMessage));
            json.put("amount", parseAmount(amount));
            json.put("provider", nullIfEmpty(provider));
            json.put("sender", nullIfEmpty(sender));
            json.put("receiver", nullIfEmpty(receiver));
            json.put("receivedAt", nullIfEmpty(receivedAtIso));
            json.put("transactionType", "withdraw");
            json.put("withdrawalId", nullIfEmpty(withdrawalId));
            json.put("status", status == null ? ResultStatusMapper.PENDING : status);
        } catch (Exception e) {
            Log.e(TAG, "create-withdrawal body build failed: " + e.getClass().getSimpleName());
        }
        final String payload = json.toString();

        new Thread(() -> {
            final int MAX_TRIES = 3;
            String lastError = "Unknown";

            for (int attempt = 1; attempt <= MAX_TRIES; attempt++) {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(Config.createWithdrawalUrl());
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                    // Critical write: allow more time than the read-only endpoints (server may be
                    // slow on a cold first call right after install/login).
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(20000);
                    conn.setDoOutput(true);

                    writeBody(conn, payload);

                    int code = conn.getResponseCode();
                    Log.d(TAG, "create-withdrawal response code: " + code + " status=" + status
                            + " (attempt " + attempt + "/" + MAX_TRIES + ")");

                    String body = readBody(conn, code);
                    String serverMessage = extractMessage(body);

                    // Got a definitive HTTP response -> report it and STOP (no more retries).
                    if (code == 401) {
                        handleUnauthorized();
                    }
                    if (showApprovedFeedback) {
                        if (code >= 200 && code < 300) {
                            toast(appContext, serverMessage != null
                                    ? serverMessage : "Approved withdrawal submitted successfully");
                        } else {
                            toast(appContext, "Approved withdrawal submission failed (" + code + ")"
                                    + (serverMessage != null ? ": " + serverMessage : ""));
                        }
                    }
                    boolean ok = code >= 200 && code < 300;
                    if (callback != null) callback.onResult(ok, code, serverMessage);
                    return; // definitive response: done

                } catch (Exception e) {
                    lastError = e.getClass().getSimpleName();
                    Log.e(TAG, "create-withdrawal attempt " + attempt + "/" + MAX_TRIES
                            + " failed: " + lastError + " - " + e.getMessage());
                    // Retry ONLY the submission (USSD already done). Brief backoff between tries.
                    if (attempt < MAX_TRIES) {
                        Notify.event(TAG, "Retrying create-withdrawal (" + (attempt + 1) + "/" + MAX_TRIES + ")...");
                        try {
                            Thread.sleep(2000);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }

            // Exhausted all in-place retries on network/timeout.
            Log.e(TAG, "create-withdrawal gave up after " + MAX_TRIES + " attempts: " + lastError);
            // Surface the failure mode (SocketTimeoutException=timeout, ConnectException=refused,
            // UnknownHostException=DNS, SSLHandshakeException=TLS).
            if (showApprovedFeedback) {
                toast(appContext, "Approved withdrawal submission failed: " + lastError);
            }
            // httpCode 0 == network/timeout -> caller keeps the item retryable.
            if (callback != null) callback.onResult(false, 0, lastError);
        }).start();
    }

    // ---------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------

    private static String nullIfEmpty(String s) {
        return (s == null || s.trim().isEmpty()) ? "null" : s;
    }

    private static void writeBody(HttpURLConnection conn, String body) throws Exception {
        OutputStream os = conn.getOutputStream();
        os.write(body.getBytes("UTF-8"));
        os.flush();
        os.close();
    }

    private static String readBody(HttpURLConnection conn, int code) {
        InputStream stream = null;
        try {
            stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) return null;
            BufferedReader in = new BufferedReader(new InputStreamReader(stream));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = in.readLine()) != null) sb.append(line);
            in.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Safely extracts the "message" field; returns null on malformed JSON. */
    private static String extractMessage(String body) {
        if (body == null || body.isEmpty()) return null;
        try {
            return new JSONObject(body).optString("message", null);
        } catch (Exception e) {
            Log.e(TAG, "Malformed JSON response");
            return null;
        }
    }

    /** Sends amount as an int/double when possible (backend sample uses a number), else the raw string. */
    private static Object parseAmount(String amount) {
        if (amount == null || amount.trim().isEmpty()) return "null";
        String a = amount.trim().replace(",", "");
        try {
            if (a.contains(".")) return Double.parseDouble(a);
            return Long.parseLong(a);
        } catch (NumberFormatException e) {
            return a;
        }
    }

    private static void toast(final Context context, final String message) {
        if (message == null) return;
        Log.d(TAG, "Approved create-withdrawal feedback: " + message);
        if (context == null) return;
        TopToast.show(context, message, Toast.LENGTH_LONG);
    }
}
