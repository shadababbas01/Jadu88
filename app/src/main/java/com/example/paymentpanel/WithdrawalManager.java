package com.example.paymentpanel;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns the withdrawal queue lifecycle.
 *
 * Fetch is EVENT-DRIVEN (no periodic polling). The withdraw API is called when:
 *   1. The user logs in ({@link #start()}).
 *   2. The app is opened/resumed AND a session is already logged in ({@link #onAppResumed()}).
 *   3. The local pending list drains to empty after processing an item.
 * When the API returns no pending items, we simply stop until the next app-open.
 *
 * Security:
 *   - The login token and provider PINs are restored only through Keystore-backed managers.
 *   - Provider PINs are never copied into the persisted withdrawal documents or logs.
 */
public class WithdrawalManager {

    private static final String PREFS_NAME = "WithdrawalPrefs";
    private static final String KEY_WITHDRAWALS = "withdrawals";
    // Permanent (never auto-cleared) record of withdrawal _ids whose USSD sequence already
    // produced a definitive final response. Prevents re-dialing (and risking a real duplicate
    // transaction) if the backend re-serves the same _id after a failed result submission.
    private static final String KEY_DIALED_IDS = "dialed_withdrawal_ids";
    private static final String TAG = "WithdrawalManager";

    private static final int MAX_PROCESS_ATTEMPTS = 3; // USSD-level retries before terminal-fail

    private static Context appContext;

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static final AtomicBoolean fetchInFlight = new AtomicBoolean(false);

    // USSD-level attempt counters, keyed by withdrawal _id.
    private static final Map<String, Integer> attempts = new ConcurrentHashMap<>();

    public static void init(Context ctx) {
        appContext = ctx.getApplicationContext();
    }

    // ---------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------

    /** Idempotent. Call on every login success; processes local items, then fetches if empty. */
    public static void start() {
        if (!ApiSender.hasToken()) {
            Notify.log(TAG, "start() ignored: no auth token");
            return;
        }
        if (!PaymentSettingsManager.get().isAnyProviderConfigured()) {
            Notify.eventError(TAG, "Configure at least one payment provider (bKash or Nagad) before processing");
            return;
        }
        boolean firstStart = started.compareAndSet(false, true);
        Notify.event(TAG, firstStart ? "Withdrawal queue started" : "Queue already running - refreshing");
        pump();
    }

    /**
     * Entry point for an FCM push that signals a new withdrawal request (e.g. bKash).
     * Triggers an immediate fetch regardless of whether the UI is in the foreground.
     *
     * @param normalizedProvider the provider this push is for ("" if it could not be determined).
     */
    public static void onPushTrigger(String normalizedProvider) {
        if (!ApiSender.hasToken()) {
            Notify.eventError(TAG, "Push received but not logged in - cannot process until login");
            return;
        }
        if (!PaymentSettingsManager.get().isAnyProviderConfigured()) {
            Notify.eventError(TAG, "Payment settings are required before processing withdrawals");
            return;
        }
        // Ignore pushes that arrive mid-processing: a withdrawal is being dialed or already queued.
        // The current batch will fetch again on its own once the queue drains (advanceQueue()).
        if (UssdManager.isBusy()) {
            Notify.event(TAG, "Push ignored - already processing a withdrawal");
            return;
        }
        started.set(true);
        String tag = normalizedProvider == null || normalizedProvider.isEmpty() ? "unknown" : normalizedProvider;
        Notify.event(TAG, "Push trigger (" + tag + ") - fetching withdraw-requests");
        fetchWithdrawals();
    }

    /** Called when the app is opened/resumed. Fetches only if already logged in. */
    public static void onAppResumed() {
        if (!ApiSender.hasToken()) {
            Notify.log(TAG, "App resumed but not logged in - skipping withdraw API");
            return;
        }
        started.set(true);
        Notify.event(TAG, "App opened - checking withdrawals");
        pump();
    }

    /** Called on 401. Stops the queue until a fresh login. */
    public static void onUnauthorized() {
        started.set(false);
        UssdManager.clearPendingQueue();
        if (appContext != null) WithdrawalForegroundService.stop(appContext);
        Notify.eventError(TAG, "Unauthorized (401) - login required, queue stopped");
        // Do NOT clear the persisted pending list; it will be retried after re-login.
    }

    private static void pump() {
        if (!started.get() || !ApiSender.hasToken()) {
            return;
        }
        List<JSONObject> local = getWithdrawalList();
        List<JSONObject> toProcess = new ArrayList<>();

        for (JSONObject request : local) {
            String providerStr = resolveProvider(request);
            PaymentProvider provider = PaymentProvider.fromNormalized(providerStr);
            if (provider != null && PaymentSettingsManager.get().isConfigured(provider)) {
                toProcess.add(request);
            }
        }

        if (!toProcess.isEmpty()) {
            Notify.event(TAG, "Processing " + toProcess.size() + " configured withdrawal(s)");
            UssdManager.addToQueue(toProcess);
        } else {
            // Only fetch from API if we don't have anything local OR if we have local items
            // but none of them match our current configuration (to see if new matching ones exist).
            Notify.event(TAG, local.isEmpty() ? "Local list empty - calling withdraw API"
                    : "No local items match current config - checking API for more");
            fetchWithdrawals();
        }
    }

    // ---------------------------------------------------------------------------------
    // Fetch (single worker, no timers)
    // ---------------------------------------------------------------------------------

    private static void fetchWithdrawals() {
        if (!ApiSender.hasToken()) {
            Notify.log(TAG, "Fetch skipped: no token");
            return;
        }
        if (!fetchInFlight.compareAndSet(false, true)) {
            Notify.log(TAG, "Fetch skipped: already in flight");
            return;
        }

        Notify.event(TAG, "Calling withdraw-requests API...");

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(Config.withdrawRequestsUrl());
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Authorization", "Bearer " + ApiSender.getAuthToken());
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);

                int code = conn.getResponseCode();
                Notify.event(TAG, "Withdraw API response: " + code);

                if (code == 401) {
                    ApiSender.handleUnauthorized();
                    return;
                }
                if (code == 403) {
                    Notify.eventError(TAG, "403 Forbidden - queue stopped");
                    started.set(false);
                    return;
                }
                if (code == 429) {
                    Notify.eventError(TAG, "429 Rate limited - will retry on next app open");
                    return;
                }
                if (code >= 500) {
                    Notify.eventError(TAG, "Server error " + code + " - will retry on next app open");
                    return;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    Notify.eventError(TAG, "Unexpected code " + code + " - will retry on next app open");
                    return;
                }

                // The operator may have logged out while this request was in flight.
                if (!started.get() || !ApiSender.hasToken()) return;

                String responseString = readBody(conn);
                int seen = parseAndStore(responseString);
                if (seen < 0) {
                    Notify.eventError(TAG, "Malformed withdraw API response");
                    return;
                }

                List<JSONObject> pending = getWithdrawalList();
                if (!started.get() || !ApiSender.hasToken()) return;
                if (!pending.isEmpty()) {
                    Notify.event(TAG, "Fetched " + seen + " item(s), queuing " + pending.size());
                    UssdManager.addToQueue(pending);
                } else {
                    Notify.event(TAG, "No pending withdrawals");
                    if (appContext != null) WithdrawalForegroundService.stop(appContext);
                }
            } catch (Exception e) {
                // Network / timeout: do NOT delete local pending; retry on next app open.
                Notify.eventError(TAG, "Withdraw API network error: " + e.getClass().getSimpleName());
            } finally {
                fetchInFlight.set(false);
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    private static String readBody(HttpURLConnection conn) throws Exception {
        InputStream is = conn.getInputStream();
        BufferedReader in = new BufferedReader(new InputStreamReader(is));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) sb.append(line);
        in.close();
        return sb.toString();
    }

    /**
     * Parses the response and persists docs (deduped by _id).
     * @return number of docs seen, or -1 on malformed JSON.
     */
    private static int parseAndStore(String responseString) {
        try {
            JSONObject jsonResponse = new JSONObject(responseString);
            if (jsonResponse.optBoolean("status") && jsonResponse.has("data")) {
                JSONArray docs = jsonResponse.getJSONObject("data").optJSONArray("docs");
                if (docs != null) {
                    saveWithdrawals(docs);
                    return docs.length();
                }
            }
            return 0;
        } catch (Exception e) {
            Log.e(TAG, "Malformed withdrawals JSON");
            return -1;
        }
    }

    // ---------------------------------------------------------------------------------
    // Persistence (PIN/steps stripped before saving; deduped by _id)
    // ---------------------------------------------------------------------------------

    /**
     * Resolves the normalized provider from a withdraw-requests doc, matching
     * {@link UssdManager}'s resolution order: "provider", then top-level "bank_name",
     * then payload "bank_name", then a channel-code fallback. Empty if unsupported.
     */
    private static String resolveProvider(JSONObject doc) {
        String provider = ProviderUtils.normalizeProvider(doc.optString("provider", ""));
        if (!provider.isEmpty()) return provider;

        provider = ProviderUtils.normalizeProvider(doc.optString("bank_name", ""));
        if (!provider.isEmpty()) return provider;

        JSONObject payload = doc.optJSONObject("payload");
        if (payload != null) {
            provider = ProviderUtils.normalizeProvider(payload.optString("bank_name", ""));
            if (!provider.isEmpty()) return provider;
        }

        return ProviderUtils.providerFromChannelCode(doc.optString("channelCode", ""));
    }

    private static void saveWithdrawals(JSONArray docs) {
        if (appContext == null) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Map<String, JSONObject> map = getWithdrawalMap();
        for (int i = 0; i < docs.length(); i++) {
            JSONObject doc = docs.optJSONObject(i);
            if (doc == null || !doc.has("_id")) continue;
            String id = doc.optString("_id");

            // Persist both supported withdrawal providers; reject unknown providers.
            String provider = resolveProvider(doc);
            if (!ProviderUtils.isSupported(provider)) {
                Notify.log(TAG, "Skipping unsupported provider (" + provider + "): " + id);
                continue;
            }

            // Provider PINs come only from encrypted device settings.
            doc.remove("pin");
            doc.remove("steps"); // pre-built steps may embed the PIN; we rebuild at process time

            map.put(id, doc);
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
            Log.e(TAG, "Error parsing saved withdrawals");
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
            Notify.log(TAG, "Removed withdrawal _id: " + id);
        }
    }

    public static void clearWithdrawals() {
        if (appContext == null) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().remove(KEY_WITHDRAWALS).apply();
    }

    // ---------------------------------------------------------------------------------
    // Duplicate-dial guard (permanent; survives logout/removal of the pending withdrawal)
    // ---------------------------------------------------------------------------------

    /** True once this withdrawal's USSD sequence already produced a definitive final response. */
    public static boolean wasAlreadyDialed(String id) {
        if (appContext == null) return false;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getStringSet(KEY_DIALED_IDS, Collections.emptySet()).contains(id);
    }

    /** Permanently remembers that this withdrawal's USSD sequence already completed. */
    public static void markDialed(String id) {
        if (appContext == null) return;
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        Set<String> ids = new HashSet<>(prefs.getStringSet(KEY_DIALED_IDS, Collections.emptySet()));
        ids.add(id);
        prefs.edit().putStringSet(KEY_DIALED_IDS, ids).apply();
    }

    // ---------------------------------------------------------------------------------
    // Completion callbacks from UssdManager
    // ---------------------------------------------------------------------------------

    /** Item reached a terminal state (result API succeeded, or terminal failure recorded). */
    public static void onWithdrawalFinished(String id) {
        removeWithdrawal(id);
        attempts.remove(id);
        advanceQueue();
    }

    /**
     * Decides what happens after the current item is done:
     *   - if the local execution queue still has items -> process the next one;
     *   - otherwise -> call the withdraw-requests API for a fresh batch.
     */
    private static void advanceQueue() {
        if (!started.get() || !ApiSender.hasToken()) return;
        if (UssdManager.hasPendingInQueue()) {
            Notify.event(TAG, "Next item available - processing next");
            UssdManager.scheduleProcessNext(UssdManager.NEXT_ITEM_DELAY_MS);
        } else {
            Notify.event(TAG, "Queue empty - calling withdraw-requests API for next batch");
            fetchWithdrawals();
        }
    }

    /** Item is rejected and must not be processed. Terminal: remove so it does not loop. */
    public static void onWithdrawalRejected(String id, String reason) {
        Notify.eventError(TAG, "Withdrawal rejected: " + reason + " (" + id + ")");
        onWithdrawalFinished(id);
    }

    /** Pauses without deleting the current item when secure provider settings need attention. */
    public static void onConfigurationRequired(String id, String reason) {
        started.set(false);
        UssdManager.clearPendingQueue();
        if (appContext != null) WithdrawalForegroundService.stop(appContext);
        Notify.eventError(TAG, reason + " Withdrawal paused: " + id);
    }

    /** Clears user-bound local work when the operator explicitly logs out. */
    public static void onLogout() {
        started.set(false);
        fetchInFlight.set(false);
        attempts.clear();
        UssdManager.cancelAll();
        clearWithdrawals();
    }

    /**
     * Transient processing/result failure. Keep the item for retry unless we've exhausted
     * {@link #MAX_PROCESS_ATTEMPTS}, in which case fail it terminally. Retries happen on the
     * next app-open / queue drain (no timer).
     * @return true if it will be retried, false if it was failed terminally.
     */
    public static boolean onWithdrawalRetryable(String id, String reason) {
        int n = attempts.merge(id, 1, Integer::sum);
        Notify.eventError(TAG, "Withdrawal retry " + n + "/" + MAX_PROCESS_ATTEMPTS + ": " + reason);
        if (n >= MAX_PROCESS_ATTEMPTS) {
            Notify.eventError(TAG, "Max attempts reached - failing " + id);
            onWithdrawalFinished(id); // advances the queue
            return false;
        }
        // Item stays persisted for a later retry; advance so the rest of the queue keeps moving.
        advanceQueue();
        return true;
    }
}
