package com.example.paymentpanel;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class WithdrawalManager {

    private static final String PREFS_NAME = "WithdrawalPrefs";
    private static final String KEY_WITHDRAWALS = "withdrawals";
    private static final String TAG = "WithdrawalManager";
    private static final String API_URL = "https://api-staging.testapi440.xyz:2350/v1/admin/messages/withdraw-requests";
    
    private static ScheduledExecutorService scheduler;
    private static Context appContext;

    public static void init(Context ctx) {
        appContext = ctx.getApplicationContext();
    }

    public static void startPolling() {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(WithdrawalManager::fetchWithdrawals, 0, 10, TimeUnit.SECONDS);
    }

    private static void fetchWithdrawals() {
        try {
            if (!ApiSender.hasToken()) {
                Log.d(TAG, "No token yet, skipping");
                return;
            }

            URL url = new URL(API_URL);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            String token = ApiSender.getAuthToken();
            conn.setRequestProperty(
                    "Authorization",
                    "Bearer " + token
            );
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);

            Log.d(TAG, "Hitting URL: " + API_URL);

            int responseCode = conn.getResponseCode();

            Log.d(TAG, "responseCode: " + responseCode);

            if (responseCode == 429) {
                Log.e(TAG, "429 Too Many Requests, sleeping for 60s");
                Thread.sleep(60000);
                return;
            }

            if (responseCode == HttpURLConnection.HTTP_OK) {
                BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder response = new StringBuilder();
                String line;
                while ((line = in.readLine()) != null) response.append(line);
                in.close();

                String responseString = response.toString();
                Log.d(TAG, "Response: " + responseString);

                JSONObject jsonResponse = new JSONObject(responseString);
                if (jsonResponse.optBoolean("status") && jsonResponse.has("data")) {
                    JSONArray docs = jsonResponse.getJSONObject("data").optJSONArray("docs");
                    if (docs != null) {
                        saveWithdrawals(docs);
                        // Trigger automation for new items
                        UssdManager.addToQueue(getWithdrawalList());
                    }
                }
            }

            conn.disconnect();
        } catch (Exception e) {
            Log.e(TAG, "Error fetching withdrawals: " + e.getMessage());
        }
    }

    private static void saveWithdrawals(JSONArray docs) {
        if (appContext == null) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Map<String, JSONObject> map = getWithdrawalMap();
        for (int i = 0; i < docs.length(); i++) {
            JSONObject doc = docs.optJSONObject(i);
            if (doc != null && doc.has("_id")) {
                map.put(doc.optString("_id"), doc);
            }
        }
        
        JSONArray updatedArray = new JSONArray(map.values());
        prefs.edit().putString(KEY_WITHDRAWALS, updatedArray.toString()).apply();
    }

    public static Map<String, JSONObject> getWithdrawalMap() {
        Map<String, JSONObject> map = new HashMap<>();
        if (appContext == null) return map;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY_WITHDRAWALS, "[]");
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                map.put(obj.optString("_id"), obj);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error parsing saved withdrawals", e);
        }
        return map;
    }

    public static List<JSONObject> getWithdrawalList() {
        return new ArrayList<>(getWithdrawalMap().values());
    }

    public static void removeWithdrawal(String id) {
        if (appContext == null) return;
        Map<String, JSONObject> map = getWithdrawalMap();
        if (map.containsKey(id)) {
            map.remove(id);
            SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_WITHDRAWALS, new JSONArray(map.values()).toString()).apply();
            Log.d(TAG, "Removed withdrawal with _id: " + id);
        }
    }
    
    public static void clearWithdrawals() {
        if (appContext == null) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().remove(KEY_WITHDRAWALS).apply();
    }
}
