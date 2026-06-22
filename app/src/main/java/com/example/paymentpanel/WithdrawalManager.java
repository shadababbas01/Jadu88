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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 *   - The login token lives only in memory (see ApiSender); after a process death the app is
 *     "not logged in", so app-resume will not fetch until the user logs in again.
 *   - The PIN is runtime-only: captured in memory, never persisted, never logged.
 */
public class WithdrawalManager {

    private static final String PREFS_NAME = "WithdrawalPrefs";
    private static final String KEY_WITHDRAWALS = "withdrawals";
    private static final String TAG = "WithdrawalManager";

    private static final int MAX_PROCESS_ATTEMPTS = 3; // USSD-level retries before terminal-fail

    private static Context appContext;

    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static final AtomicBoolean fetchInFlight = new AtomicBoolean(false);

    // Runtime-only PIN store (never persisted, never logged), keyed by withdrawal _id.
    private static final Map<String, String> sessionPins = new ConcurrentHashMap<>();
    // Single runtime "agent PIN" used when the backend does not supply a per-item PIN.
    private static volatile String runtimePin = "";

    // ===========================================================================
    // TEST-ONLY: temporary fallback PIN so the USSD dialer can be verified end-to-end
    // while the real runtime PIN source (Android.setWithdrawPin) is wired up.
    // TODO(REMOVE BEFORE RELEASE): delete TEST_PIN and the fallback in getRuntimePin().
    // ===========================================================================
    private static final String TEST_PIN = "56891";

    // USSD-level attempt counters, keyed by withdrawal _id.
    private static final Map<String, Integer> attempts = new ConcurrentHashMap<>();

    public static void init(Context ctx) {
        appContext = ctx.getApplicationContext();
        Notify.init(appContext);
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
        boolean firstStart = started.compareAndSet(false, true);
        Notify.event(TAG, firstStart ? "Withdrawal queue started" : "Queue already running - refreshing");
        pump();
    }

    /**
     * Entry point for an FCM push that signals a new withdrawal request (e.g. bKash).
     * Triggers an immediate fetch regardless of whether the UI is in the foreground.
     *
     * LIMITATION (by design): the auth token and runtime PIN live only in memory, so after a
     * cold start (process killed) we cannot auto-process — the user must log in again first.
     * In that case this logs and no-ops rather than failing silently.
     *
     * @param normalizedProvider the provider this push is for ("" if it could not be determined).
     */
    public static void onPushTrigger(String normalizedProvider) {
        if (!ApiSender.hasToken()) {
            Notify.eventError(TAG, "Push received but not logged in - cannot process until login");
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
        Notify.eventError(TAG, "Unauthorized (401) - login required, queue stopped");
        // Do NOT clear the persisted pending list; it will be retried after re-login.
    }

    /** Decides the next action: process local items first, otherwise fetch from the API. */
    private static void pump() {
        if (!started.get() || !ApiSender.hasToken()) {
            return;
        }
        List<JSONObject> local = getWithdrawalList();
        if (!local.isEmpty()) {
            Notify.event(TAG, "Processing " + local.size() + " local withdrawal(s) first");
            UssdManager.addToQueue(local);
        } else {
            Notify.event(TAG, "Local list empty - calling withdraw API");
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

                String responseString = readBody(conn);
                int seen = parseAndStore(responseString);
                if (seen < 0) {
                    Notify.eventError(TAG, "Malformed withdraw API response");
                    return;
                }

                List<JSONObject> pending = getWithdrawalList();
                if (!pending.isEmpty()) {
                    Notify.event(TAG, "Fetched " + seen + " item(s), queuing " + pending.size());
                    UssdManager.addToQueue(pending);
                } else {
                    Notify.event(TAG, "No pending withdrawals");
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

            // Only save bKash items; skip Nagad (and any other provider) entirely.
            String provider = resolveProvider(doc);
            if (!ProviderUtils.BKASH.equals(provider)) {
                Notify.log(TAG, "Skipping non-bKash item (" + provider + "): " + id);
                continue;
            }
            // // Only save nagad items; skip Nagad (and any other provider) entirely.
            // String provider = resolveProvider(doc);
            // if (!ProviderUtils.nagad.equals(provider)) {
            //     Notify.log(TAG, "Skipping non-nagad item (" + provider + "): " + id);
            //     continue;
            // }

            // Capture PIN into the runtime-only store, then strip secrets before persisting.
            String pin = doc.optString("pin", "");
            if (!pin.isEmpty()) {
                sessionPins.put(id, pin);
            }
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
    // PIN access (runtime-only)
    // ---------------------------------------------------------------------------------

    /** Returns the runtime-only per-item PIN, or "" if not available this session. */
    public static String getSessionPin(String id) {
        String pin = sessionPins.get(id);
        return pin == null ? "" : pin;
    }

    /** Sets the session "agent PIN" used for all auto-processed withdrawals. Never persisted/logged. */
    public static void setRuntimePin(String pin) {
        runtimePin = pin == null ? "" : pin;
        Notify.event(TAG, "Withdraw PIN set (present=" + !runtimePin.isEmpty() + ")");
    }

    public static String getRuntimePin() {
        if (!runtimePin.isEmpty()) {
            return runtimePin;
        }
        // TEST-ONLY fallback. TODO(REMOVE BEFORE RELEASE): return "" here instead.
        return TEST_PIN;
    }

    // ---------------------------------------------------------------------------------
    // Completion callbacks from UssdManager
    // ---------------------------------------------------------------------------------

    /** Item reached a terminal state (result API succeeded, or terminal failure recorded). */
    public static void onWithdrawalFinished(String id) {
        removeWithdrawal(id);
        sessionPins.remove(id);
        attempts.remove(id);
        advanceQueue();
    }

    /**
     * Decides what happens after the current item is done:
     *   - if the local execution queue still has items -> process the next one;
     *   - otherwise -> call the withdraw-requests API for a fresh batch.
     */
    private static void advanceQueue() {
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
