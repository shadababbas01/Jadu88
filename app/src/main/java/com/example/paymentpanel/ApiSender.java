package com.example.paymentpanel;

import android.util.Log;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class ApiSender {

    private static String authToken = null;

    public static void setAuthToken(String token) {
        authToken = token;
    }

    public static String getAuthToken() {
        return authToken;
    }

    public static boolean hasToken() {
        return authToken != null && !authToken.isEmpty();
    }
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

        new Thread(() -> {

            try {

                URL url =
                        new URL("https://api-staging.testapi440.xyz:2350/v1/admin/messages/create");

                HttpURLConnection conn =
                        (HttpURLConnection) url.openConnection();

                conn.setRequestMethod("POST");
                conn.setRequestProperty(
                        "Content-Type",
                        "application/json"
                );
                String token = ApiSender.getAuthToken();

                if (token != null && !token.isEmpty()) {
                    conn.setRequestProperty(
                            "Authorization",
                            "Bearer " + token
                    );

                    Log.d("AUTH_HEADER", "Bearer token attached");
                } else {
                    Log.e("AUTH_HEADER", "Token not available");
                }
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

                Log.d("SMS_PAYLOAD", json.toString());

                OutputStream os =
                        conn.getOutputStream();

                os.write(
                        json.toString().getBytes("UTF-8")
                );

                os.flush();
                os.close();

                int responseCode =
                        conn.getResponseCode();

                Log.d(
                        "API_RESPONSE",
                        String.valueOf(responseCode)
                );

                conn.disconnect();

            } catch (Exception e) {

                Log.e(
                        "SMS_API_ERROR",
                        e.toString()
                );
            }

        }).start();
    }


}