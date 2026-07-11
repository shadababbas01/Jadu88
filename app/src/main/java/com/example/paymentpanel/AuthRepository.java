package com.example.paymentpanel;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import javax.net.ssl.SSLException;

/** Native login request implementation using the project's existing HttpURLConnection stack. */
final class AuthRepository {

    interface Callback {
        void onResult(Result result);
    }

    static final class Result {
        final LoginResponse response;
        final int httpCode;
        final String message;

        Result(LoginResponse response, int httpCode, String message) {
            this.response = response;
            this.httpCode = httpCode;
            this.message = message;
        }

        boolean isSuccessful() {
            return httpCode >= 200 && httpCode < 300
                    && response != null && response.isSuccessful();
        }
    }

    private static final String TAG = "AuthRepository";
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Future<?> activeRequest;

    synchronized void login(LoginRequest request, Callback callback) {
        cancel();
        activeRequest = executor.submit(() -> {
            Result result = performLogin(request);
            if (!Thread.currentThread().isInterrupted()) {
                mainHandler.post(() -> callback.onResult(result));
            }
        });
    }

    synchronized void cancel() {
        if (activeRequest != null) {
            activeRequest.cancel(true);
            activeRequest = null;
        }
    }

    void close() {
        cancel();
        executor.shutdownNow();
    }

    private Result performLogin(LoginRequest request) {
        HttpURLConnection connection = null;
        int code = 0;
        try {
            connection = (HttpURLConnection) new URL(Config.loginUrl()).openConnection();
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Accept", "application/json, text/plain, */*");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            connection.setDoOutput(true);

            byte[] body = request.toJson().toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }

            code = connection.getResponseCode();
            String responseBody = readBody(connection, code);
            LoginResponse response = null;
            if (responseBody != null && !responseBody.isEmpty()) {
                try {
                    response = LoginResponse.fromJson(responseBody);
                } catch (Exception parseError) {
                    Log.e(TAG, "Login response JSON was invalid");
                    return new Result(null, code, "Unexpected server response. Please try again.");
                }
            }

            if (code >= 200 && code < 300 && response != null && response.isSuccessful()) {
                return new Result(response, code, "");
            }
            String backendMessage = response != null ? safeBackendMessage(response.message) : "";
            return new Result(response, code,
                    !backendMessage.isEmpty() ? backendMessage : messageForHttpCode(code));
        } catch (SocketTimeoutException e) {
            return new Result(null, code, "The request timed out. Please try again.");
        } catch (UnknownHostException e) {
            return new Result(null, code, "No internet connection. Check your network and try again.");
        } catch (SSLException e) {
            return new Result(null, code, "A secure connection could not be established.");
        } catch (Exception e) {
            Log.e(TAG, "Login request failed: " + e.getClass().getSimpleName());
            return new Result(null, code, "Unable to sign in. Check your connection and try again.");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String readBody(HttpURLConnection connection, int code) {
        InputStream stream = null;
        try {
            stream = code >= 200 && code < 400
                    ? connection.getInputStream() : connection.getErrorStream();
            if (stream == null) return "";
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                StringBuilder body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
                return body.toString();
            }
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String safeBackendMessage(String message) {
        if (message == null) return "";
        String value = message.trim();
        if (value.isEmpty() || value.length() > 160) return "";
        return value.replace('_', ' ');
    }

    private static String messageForHttpCode(int code) {
        switch (code) {
            case 400:
            case 401:
            case 403:
            case 404:
            case 422:
                return "Invalid username or password.";
            case 429:
                return "Too many sign-in attempts. Please wait and try again.";
            default:
                return code >= 500
                        ? "The server is temporarily unavailable. Please try again."
                        : "Sign in failed. Please try again.";
        }
    }
}
