package com.example.paymentpanel;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.telecom.TelecomManager;
import android.util.Log;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class UssdManager {

    private static final String TAG = "UssdManager";

    // Settle delay before dialing the next queued item (lets the previous dialer fully close).
    public static final long NEXT_ITEM_DELAY_MS = 5000L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable PROCESS_NEXT_RUNNABLE = UssdManager::processNext;
    private static final Queue<JSONObject> executionQueue = new LinkedList<>();
    private static boolean isRunning = false;
    private static long runGeneration = 0L;
    private static Context appContext;

    // The request currently being dialed, so we can build the result report on completion.
    private static JSONObject currentRequest;

    private static final Pattern TRX_PATTERN =
            Pattern.compile("(?:TrxID|TxnID|Trx ID|Txn ID|TXN)\\s*[:#]?\\s*([A-Za-z0-9]+)");

    /** Domain rule: recipient numbers arrive with a 2-char prefix that must be trimmed before dialing. */
    private static String trimFirstTwoDigits(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        if (trimmed.startsWith("88")) {
            return trimmed.substring(2);
        }
        return trimmed;
    }

    public static void init(Context context) {
        appContext = context.getApplicationContext();
    }

    public static synchronized void addToQueue(List<JSONObject> requests) {
        if (requests == null) return;
        for (JSONObject request : requests) {
            String id = request.optString("_id");
            String activeId = currentRequest != null ? currentRequest.optString("_id") : null;
            boolean alreadyInQueue = id.equals(activeId);
            if (!alreadyInQueue) {
                for (JSONObject qItem : executionQueue) {
                    if (qItem.optString("_id").equals(id)) {
                        alreadyInQueue = true;
                        break;
                    }
                }
            }
            if (!alreadyInQueue) {
                executionQueue.add(request);
                Log.d(TAG, "Added to queue: " + id);
            }
        }
        if (!requests.isEmpty() && appContext != null) {
            // Hold foreground priority for the whole pipeline, not just the active dial, so the
            // USSD call activity can still launch with no visible app UI (background activity
            // launch is exempted for an active foreground service).
            WithdrawalForegroundService.start(appContext);
        }
        processNext();
    }

    private static synchronized void processNext() {
        if (isRunning || executionQueue.isEmpty()) {
            return;
        }

        isRunning = true;
        final JSONObject request = executionQueue.poll();
        if (request == null) {
            isRunning = false;
            return;
        }
        currentRequest = request;
        final long generation = runGeneration;

        final String id = request.optString("_id");

        if (WithdrawalManager.wasAlreadyDialed(id)) {
            // This withdrawal already produced a definitive USSD result before (e.g. the result
            // submission failed and the backend re-served the same _id) - never dial it again.
            Notify.eventError(TAG, "Skipping " + id + ": already completed previously, refusing to re-dial");
            finishCurrent();
            WithdrawalManager.onWithdrawalRejected(id, "duplicate_dial_guard");
            return;
        }

        Notify.event(TAG, "Processing withdrawal: " + id);

        // ---- Resolve provider + its encrypted PIN + currently active selected SIM ----
        String provider = resolveProvider(request);

        String channelCode = ProviderUtils.channelCodeFor(provider);
        if (channelCode == null) {
            Notify.eventError(TAG, "Rejected " + id + ": unsupported/missing provider");
            finishCurrent();
            WithdrawalManager.onWithdrawalRejected(id, "unsupported_or_missing_provider");
            return;
        }
        Notify.event(TAG, "Provider " + provider + " -> channel " + channelCode);

        PaymentProvider paymentProvider = PaymentProvider.fromNormalized(provider);
        String pin = PaymentSettingsManager.get().getSavedPin(paymentProvider);
        if (pin.isEmpty()) {
            finishCurrent();
            WithdrawalManager.onConfigurationRequired(id,
                    "Save a " + paymentProvider.displayName + " PIN in Payment settings.");
            return;
        }

        SimSubscriptionResolver.Resolution sim =
                new SimSubscriptionResolver(appContext).resolve(paymentProvider);
        if (!sim.available) {
            finishCurrent();
            WithdrawalManager.onConfigurationRequired(id, sim.error);
            return;
        }

        // ---- Build steps with dynamic params + the provider's securely saved PIN ----
        List<String> steps = buildSteps(request, id, pin);
        if (steps == null) {
            // Missing backend recipient/amount. Reject safely.
            Notify.eventError(TAG, "Rejected " + id + ": missing required field");
            finishCurrent();
            WithdrawalManager.onWithdrawalRejected(id, "missing_required_field");
            return;
        }
        Notify.event(TAG, "Built " + steps.size() + " USSD step(s) for " + id);

        final String dialCode = channelCode;
        final String resolvedProvider = provider;
        final List<String> dialSteps = steps;
        final SimSubscriptionResolver.Resolution resolvedSim = sim;

        MAIN_HANDLER.post(() -> {
            if (!isRunActive(generation)) return;
            Notify.event(TAG, "Dialing " + resolvedProvider + " using SIM "
                    + (resolvedSim.slotIndex + 1));
            // Keep the CPU awake for the dial + on-screen automation window so a locked/idle
            // device doesn't doze mid-sequence; released in finishCurrent().
            WithdrawalForegroundService.acquireWakeLock(appContext);
            if (dialUssd(appContext, dialCode, resolvedSim)) {
                UssdAccessibilityService.startSequence(id, dialSteps, new UssdAccessibilityService.OnSequenceCompleteListener() {
                    @Override
                    public void onComplete(String finishedId, String finalMessage) {
                        if (!isRunActive(generation)) {
                            Log.w(TAG, "onComplete ignored: run no longer active for " + finishedId);
                            return;
                        }
                        Notify.event(TAG, "USSD finished: " + finishedId);
                        // Keep isRunning true through the result API so queue order is preserved.
                        reportResult(finishedId, request, resolvedProvider, finalMessage, generation);
                    }

                    @Override
                    public void onError(String failedId, String errorMessage) {
                        if (!isRunActive(generation)) {
                            Log.w(TAG, "onError ignored: run no longer active for " + failedId);
                            return;
                        }
                        Notify.eventError(TAG, "USSD failed: " + errorMessage);
                        finishCurrent();
                        WithdrawalManager.onWithdrawalRetryable(failedId, "ussd_error");
                    }
                });
            } else {
                Notify.eventError(TAG, "Failed to launch dialer for " + dialCode);
                finishCurrent();
                WithdrawalManager.onWithdrawalRetryable(id, "dial_failed");
            }
        });
    }

    /**
     * Resolves the normalized provider from the withdraw-requests doc.
     * The backend uses "bank_name" (top-level and inside payload), e.g. "bkash" / "nagad".
     */
    private static String resolveProvider(JSONObject request) {
        String provider = ProviderUtils.normalizeProvider(request.optString("provider", ""));
        if (!provider.isEmpty()) return provider;

        provider = ProviderUtils.normalizeProvider(request.optString("bank_name", ""));
        if (!provider.isEmpty()) return provider;

        JSONObject payload = request.optJSONObject("payload");
        if (payload != null) {
            provider = ProviderUtils.normalizeProvider(payload.optString("bank_name", ""));
            if (!provider.isEmpty()) return provider;
        }

        // Last resort: infer from an explicit channelCode if one was ever supplied.
        return ProviderUtils.providerFromChannelCode(request.optString("channelCode", ""));
    }

    /** Builds the ordered USSD input steps, or null if a required dynamic field is missing. */
    private static List<String> buildSteps(JSONObject request, String id, String pin) {
        // Any doc-provided "steps" are deliberately ignored (they may embed a PIN);
        // steps are always rebuilt from individual fields + the encrypted provider PIN.
        String firstEntry = request.optString("firstEntry", "1");
        if (firstEntry.isEmpty()) firstEntry = "1"; // menu selection, not a financial value

        JSONObject payload = request.optJSONObject("payload");
        String recipientRaw = payload != null ? payload.optString("account_number", "") : "";
        String amount = payload != null ? payload.optString("amount", "") : "";
        if (amount.isEmpty()) {
            amount = request.optString("amount", ""); // backend also sends amount at top level
        }
        String recipient = trimFirstTwoDigits(recipientRaw);

        if (recipient.isEmpty()) {
            Notify.eventError(TAG, "Missing recipient for " + id);
            return null;
        }
        if (amount.isEmpty()) {
            Notify.eventError(TAG, "Missing amount for " + id);
            return null;
        }
        if (pin == null || pin.isEmpty()) {
            Notify.eventError(TAG, "Missing provider PIN for " + id);
            return null;
        }

        List<String> steps = new ArrayList<>();
        steps.add(firstEntry);
        steps.add(recipient);
        steps.add(amount);
        steps.add(pin); // never logged
        return steps;
    }

    /**
     * Builds and POSTs the withdrawal result. The queue only advances to the NEXT item once
     * this create-withdrawal call has returned a response: the callback first clears the active
     * item (finishCurrent) and then hands off to WithdrawalManager, which decides whether to
     * process the next queued item or fetch a fresh batch. Items are thus handled strictly
     * one-at-a-time: enter inputs -> create-withdrawal -> response -> next item.
     */
    private static void reportResult(final String id, JSONObject request, String provider,
                                     String finalMessage, long generation) {
        String status = ResultStatusMapper.mapStatus(finalMessage);
        boolean isSuccess = ResultStatusMapper.APPROVED.equals(status);

        if (!ResultStatusMapper.PENDING.equals(status)) {
            // A definitive final USSD response was captured (approved or rejected) - permanently
            // remember this _id so it is never dialed again, even if the result-submission call
            // below fails or the backend later re-serves the same _id as still pending.
            WithdrawalManager.markDialed(id);
        }

        // Not a clear success (rejected/pending): the on-screen message can't be trusted to
        // contain real transaction data, so only rawMessage + status + withdrawalId go out;
        // every other param is sent as "null" rather than guessed/parsed.
        String amount = "null";
        String receiver = "null";
        String trxId = "null";
        String sender = "null";
        String deviceId = appContext != null ? DeviceUtils.getDeviceId(appContext) : "null";
        String receivedAtIso = nowIso();
        String apiProvider = provider;

        if (isSuccess) {
            // Extract the API params from the ACTUAL final USSD (success) message. Fall back to
            // the request doc only for fields the on-screen message does not contain.
            SmsData parsed = SmsParser.parse(finalMessage == null ? "" : finalMessage);

            JSONObject payload = request.optJSONObject("payload");
            String reqAmount = payload != null ? payload.optString("amount", "") : "";
            String reqReceiver = payload != null ? payload.optString("account_number", "") : "";

            amount = !parsed.amount.isEmpty() ? parsed.amount : reqAmount;
            // For a cash-in, the "to" number printed on screen is the recipient/account number.
            receiver = !parsed.sender.isEmpty() ? parsed.sender : reqReceiver;
            trxId = !parsed.trxId.isEmpty() ? parsed.trxId : extractTrxId(finalMessage);
            // The agent/sender number is not present in the cash-in message; take it from the doc,
            // falling back to the withdraw-request's account number if the doc has no sender at all
            // (the backend requires a non-empty sender to accept the result).
            sender = request.optString("sender", "");
            if (sender.isEmpty()) {
                sender = reqReceiver;
            }
        }

        Notify.event(TAG, "Submitting withdrawal result: status=" + status);

        ApiSender.createWithdrawalResult(
                appContext, id, trxId, deviceId, finalMessage, amount, apiProvider,
                sender, receiver, receivedAtIso, status,
                (success, httpCode, serverMessage) -> {
                    if (!isRunActive(generation)) return;
                    Notify.event(TAG, "create-withdrawal response (" + httpCode + ") for " + id);
                    // Clear the active item FIRST so the advance below can start the next one.
                    finishCurrent();
                    if (httpCode == 401) {
                        // Auth lost; queue already stopped. Keep item for retry after re-login.
                        WithdrawalManager.onWithdrawalRetryable(id, "result_unauthorized");
                    } else if (success) {
                        WithdrawalManager.onWithdrawalFinished(id);
                    } else if (httpCode == 400 || httpCode == 403 || httpCode == 422) {
                        // Client/terminal error: payload won't succeed on retry -> drop it.
                        WithdrawalManager.onWithdrawalFinished(id);
                    } else {
                        // 429 / 5xx / network (httpCode 0): retry later.
                        WithdrawalManager.onWithdrawalRetryable(id, "result_api_" + httpCode);
                    }
                }
        );
    }

    /**
     * Clears the active-item state. Does NOT advance the queue - advancement is decided by
     * WithdrawalManager (onWithdrawalFinished / onWithdrawalRetryable): process the next queued
     * item if one exists, otherwise call the withdraw-requests API for a fresh batch.
     */
    static synchronized void finishCurrent() {
        currentRequest = null;
        isRunning = false;
        WithdrawalForegroundService.releaseWakeLock();
    }

    /** @return true if more items are waiting in the local execution queue. */
    public static synchronized boolean hasPendingInQueue() {
        return !executionQueue.isEmpty();
    }

    /** @return true if an item is currently being dialed or is waiting in the queue. */
    public static synchronized boolean isBusy() {
        return isRunning || !executionQueue.isEmpty();
    }

    /** Drops only the in-memory execution queue; persisted withdrawals remain unless logging out. */
    public static synchronized void clearPendingQueue() {
        executionQueue.clear();
    }

    /** Cancels the active run, delayed callbacks, accessibility inputs, and all queued items. */
    public static synchronized void cancelAll() {
        runGeneration++;
        executionQueue.clear();
        currentRequest = null;
        isRunning = false;
        MAIN_HANDLER.removeCallbacks(PROCESS_NEXT_RUNNABLE);
        UssdAccessibilityService.cancelSequence();
        WithdrawalForegroundService.releaseWakeLock();
        if (appContext != null) WithdrawalForegroundService.stop(appContext);
        Notify.log(TAG, "USSD processing cancelled");
    }

    private static synchronized boolean isRunActive(long generation) {
        return generation == runGeneration && isRunning && ApiSender.hasToken();
    }

    /** Schedules processing of the next queued item after a settle delay. */
    public static void scheduleProcessNext(long delayMs) {
        MAIN_HANDLER.removeCallbacks(PROCESS_NEXT_RUNNABLE);
        MAIN_HANDLER.postDelayed(PROCESS_NEXT_RUNNABLE, delayMs);
    }

    private static String extractTrxId(String message) {
        if (message == null) return "";
        Matcher m = TRX_PATTERN.matcher(message);
        return m.find() ? m.group(1) : "";
    }

    private static String nowIso() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date());
    }

    private static boolean dialUssd(Context context, String code,
                                    SimSubscriptionResolver.Resolution sim) {
        try {
            String encodedHash = Uri.encode("#");
            String ussd = code.replace("#", encodedHash);
            Intent intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + ussd));
            intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim.phoneAccountHandle);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to dial USSD: " + e.getClass().getSimpleName());
            return false;
        }
    }
}
