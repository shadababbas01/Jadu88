package com.example.paymentpanel;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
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

    // ---------------------------------------------------------------------------------
    // TEST HARNESS  --  TODO(REMOVE BEFORE RELEASE)
    // The FULL real flow still runs: withdraw-request -> dial USSD -> enter all 4 inputs.
    // ONLY the final on-screen message is overridden: once the sequence completes, we
    // ignore whatever the dialer actually showed and feed TEST_FINAL_MESSAGE into the
    // exact production result path:
    //     reportResult() -> ResultStatusMapper.mapStatus() -> createWithdrawalResult()
    // This lets create-withdrawal be verified with a deterministic message while still
    // exercising real dialing + input entry.
    //
    // To test the SUCCESS path, leave TEST_FINAL_MESSAGE as a "successful" message.
    // To test the FAILURE path, change it to e.g. "Withdraw failed. Wrong PIN." -- it
    // will be classified REJECTED and submitted as a failure for that withdrawal id.
    private static final boolean TEST_OVERRIDE_FINAL_MESSAGE = true;
    private static final String TEST_FINAL_MESSAGE =
            "Cash In Tk 413.00 to 0178XXXX195 successful. Fee Tk 0.00. "
                    + "Balance Tk 259,129.25. TrxID DF843YZJHQ at 08/06/2026 16:27";

    // Settle delay before dialing the next queued item (lets the previous dialer fully close).
    public static final long NEXT_ITEM_DELAY_MS = 5000L;

    private static final Queue<JSONObject> executionQueue = new LinkedList<>();
    private static boolean isRunning = false;
    private static Context appContext;

    // The request currently being dialed, so we can build the result report on completion.
    private static JSONObject currentRequest;

    private static final Pattern TRX_PATTERN =
            Pattern.compile("(?:TrxID|TxnID|Trx ID|Txn ID|TXN)\\s*[:#]?\\s*([A-Za-z0-9]+)");

    /** Domain rule: recipient numbers arrive with a 2-char prefix that must be trimmed before dialing. */
    private static String trimFirstTwoDigits(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() > 2 ? trimmed.substring(2) : "";
    }

    public static void init(Context context) {
        appContext = context.getApplicationContext();
        Notify.init(appContext);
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
        processNext();
    }

    /**
     * Manual USSD trigger from JS. PIN is runtime-only (passed in, never persisted/logged here).
     * Channel code is derived from the provider implied by the supplied channelCode.
     */
    public static void executeUssd(Context context, String channelCode, String firstEntry,
                                   String recipient, String amount, String pin) {
        try {
            appContext = context.getApplicationContext();

            JSONObject manualRequest = new JSONObject();
            manualRequest.put("_id", "manual_" + System.currentTimeMillis());
            manualRequest.put("channelCode", channelCode);
            manualRequest.put("firstEntry", (firstEntry != null && !firstEntry.isEmpty()) ? firstEntry : "1");
            // PIN held only on the in-memory request object for this manual run.
            manualRequest.put("pin", pin == null ? "" : pin);

            JSONObject payload = new JSONObject();
            payload.put("account_number", recipient == null ? "" : recipient);
            payload.put("amount", amount == null ? "" : amount);
            manualRequest.put("payload", payload);
            manualRequest.put("provider", ProviderUtils.providerFromChannelCode(channelCode));

            List<JSONObject> list = new ArrayList<>();
            list.add(manualRequest);
            addToQueue(list);
        } catch (Exception e) {
            Log.e(TAG, "Error adding manual USSD to queue: " + e.getClass().getSimpleName());
        }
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

        final String id = request.optString("_id");
        final boolean manual = id.startsWith("manual_");
        Notify.event(TAG, "Processing withdrawal: " + id);

        // ---- Resolve provider + channel code (dynamic; no hard-coded values) ----
        String provider = manual
                ? ProviderUtils.providerFromChannelCode(request.optString("channelCode", ""))
                : resolveProvider(request);

        String channelCode = ProviderUtils.channelCodeFor(provider);
        if (channelCode == null) {
            Notify.eventError(TAG, "Rejected " + id + ": unsupported/missing provider");
            finishCurrent();
            if (!manual) {
                WithdrawalManager.onWithdrawalRejected(id, "unsupported_or_missing_provider");
            } else {
                scheduleProcessNext(NEXT_ITEM_DELAY_MS);
            }
            return;
        }
        Notify.event(TAG, "Provider " + provider + " -> channel " + channelCode);

        // ---- Build steps with dynamic params + runtime PIN ----
        List<String> steps = buildSteps(request, manual, id);
        if (steps == null) {
            // Missing required field (recipient/amount/PIN). Reject safely.
            Notify.eventError(TAG, "Rejected " + id + ": missing required field");
            finishCurrent();
            if (!manual) {
                WithdrawalManager.onWithdrawalRejected(id, "missing_required_field");
            } else {
                scheduleProcessNext(NEXT_ITEM_DELAY_MS);
            }
            return;
        }
        Notify.event(TAG, "Built " + steps.size() + " USSD step(s) for " + id);

        final String dialCode = channelCode;
        final String resolvedProvider = provider;
        final List<String> dialSteps = steps;

        // TEST HARNESS: force the service to complete once all 4 inputs are entered, so the
        // create-withdrawal flow always runs even if the dialer never shows a final dialog.
        UssdAccessibilityService.setForceFinalAfterInputs(TEST_OVERRIDE_FINAL_MESSAGE);

        new Handler(Looper.getMainLooper()).post(() -> {
            Notify.event(TAG, "Dialing USSD: " + dialCode);
            if (dialUssd(appContext, dialCode)) {
                UssdAccessibilityService.startSequence(id, dialSteps, new UssdAccessibilityService.OnSequenceCompleteListener() {
                    @Override
                    public void onComplete(String finishedId, String finalMessage) {
                        Notify.event(TAG, "USSD finished: " + finishedId);
                        // TEST HARNESS: after the real 4 inputs, override the captured screen
                        // message with the canned test message before reporting the result.
                        String effectiveMessage = finalMessage;
                        if (TEST_OVERRIDE_FINAL_MESSAGE) {
                            Notify.event(TAG, "TEST MODE: overriding final message for " + finishedId);
                            Notify.event(TAG, "TEST MODE: final message -> " + TEST_FINAL_MESSAGE);
                            effectiveMessage = TEST_FINAL_MESSAGE;
                        }
                        if (!finishedId.startsWith("manual_")) {
                            // Do NOT reset state yet: isRunning stays true through the
                            // create-withdrawal call so no other item starts. The queue is
                            // advanced (next item OR fetch) inside WithdrawalManager AFTER the
                            // API responds - see reportResult() -> onWithdrawalFinished/Retryable.
                            reportResult(finishedId, request, resolvedProvider, effectiveMessage);
                        } else {
                            // Manual run: nothing to report; just continue any queued items.
                            finishCurrent();
                            scheduleProcessNext(NEXT_ITEM_DELAY_MS);
                        }
                    }

                    @Override
                    public void onError(String failedId, String errorMessage) {
                        Notify.eventError(TAG, "USSD failed: " + errorMessage);
                        if (!failedId.startsWith("manual_")) {
                            if (TEST_OVERRIDE_FINAL_MESSAGE) {
                                // TEST HARNESS fallback: even if the USSD sequence errored, submit
                                // create-withdrawal with the canned test message. The queue advances
                                // only after the API response (inside reportResult's callback).
                                Notify.event(TAG, "TEST MODE: reporting test message despite USSD error");
                                reportResult(failedId, request, resolvedProvider, TEST_FINAL_MESSAGE);
                            } else {
                                // Keep retryable (bounded attempts); this also advances the queue.
                                finishCurrent();
                                WithdrawalManager.onWithdrawalRetryable(failedId, "ussd_error");
                            }
                        } else {
                            finishCurrent();
                            scheduleProcessNext(NEXT_ITEM_DELAY_MS);
                        }
                    }
                });
            } else {
                Notify.eventError(TAG, "Failed to launch dialer for " + dialCode);
                finishCurrent();
                if (!manual) {
                    WithdrawalManager.onWithdrawalRetryable(id, "dial_failed");
                } else {
                    scheduleProcessNext(NEXT_ITEM_DELAY_MS);
                }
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
    private static List<String> buildSteps(JSONObject request, boolean manual, String id) {
        // Any doc-provided "steps" are deliberately ignored (they may embed a PIN);
        // steps are always rebuilt from individual fields + the runtime PIN.
        String firstEntry = request.optString("firstEntry", "1");
        if (firstEntry.isEmpty()) firstEntry = "1"; // menu selection, not a financial value

        JSONObject payload = request.optJSONObject("payload");
        String recipientRaw = payload != null ? payload.optString("account_number", "") : "";
        String amount = payload != null ? payload.optString("amount", "") : "";
        if (amount.isEmpty()) {
            amount = request.optString("amount", ""); // backend also sends amount at top level
        }
        String recipient = trimFirstTwoDigits(recipientRaw);

        String pin;
        if (manual) {
            pin = request.optString("pin", "");
        } else {
            // Runtime-only PIN: never from the API/persisted/logged. Prefer a per-item PIN if the
            // backend ever supplies one, otherwise fall back to the session agent PIN.
            pin = WithdrawalManager.getSessionPin(id);
            if (pin.isEmpty()) {
                pin = WithdrawalManager.getRuntimePin();
            }
        }

        if (recipient.isEmpty()) {
            Notify.eventError(TAG, "Missing recipient for " + id);
            return null;
        }
        if (amount.isEmpty()) {
            Notify.eventError(TAG, "Missing amount for " + id);
            return null;
        }
        if (pin == null || pin.isEmpty()) {
            // PIN is runtime-only; if unavailable (e.g. after restart) we cannot proceed.
            Notify.eventError(TAG, "Missing runtime PIN for " + id + " - set it via setWithdrawPin");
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
    private static void reportResult(final String id, JSONObject request, String provider, String finalMessage) {
        JSONObject payload = request.optJSONObject("payload");
        String amount = payload != null ? payload.optString("amount", "") : "";
        String receiver = payload != null ? payload.optString("account_number", "") : ""; // raw receiver number
        // TODO(backend): confirm the doc field that holds the agent/sender number.
        String sender = request.optString("sender", "880178945990");  // to do need to change
        String deviceId = appContext != null ? DeviceUtils.getDeviceId(appContext) : "";
        String trxId = extractTrxId(finalMessage);
        String receivedAtIso = nowIso();
        String status = ResultStatusMapper.mapStatus(finalMessage);
        Notify.event(TAG, "Submitting withdrawal result: status=" + status);

        ApiSender.createWithdrawalResult(
                appContext, id, trxId, deviceId, finalMessage, amount, provider,
                sender, receiver, receivedAtIso, status,
                (success, httpCode, serverMessage) -> {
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
    }

    /** @return true if more items are waiting in the local execution queue. */
    public static synchronized boolean hasPendingInQueue() {
        return !executionQueue.isEmpty();
    }

    /** @return true if an item is currently being dialed or is waiting in the queue. */
    public static synchronized boolean isBusy() {
        return isRunning || !executionQueue.isEmpty();
    }

    /** Schedules processing of the next queued item after a settle delay. */
    public static void scheduleProcessNext(long delayMs) {
        new Handler(Looper.getMainLooper()).postDelayed(UssdManager::processNext, delayMs);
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

    private static boolean dialUssd(Context context, String code) {
        try {
            String encodedHash = Uri.encode("#");
            String ussd = code.replace("#", encodedHash);
            Intent intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + ussd));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Failed to dial USSD: " + e.getClass().getSimpleName());
            return false;
        }
    }
}
