package com.example.paymentpanel;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Queue;

public class UssdManager {
    private static final String TAG = "UssdManager";
    private static final Queue<JSONObject> executionQueue = new LinkedList<>();
    private static boolean isRunning = false;
    private static Context appContext;

    private static String trimFirstTwoDigits(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() > 2 ? trimmed.substring(2) : "";
    }

    public static void init(Context context) {
        appContext = context.getApplicationContext();
    }

    public static synchronized void addToQueue(List<JSONObject> requests) {
        for (JSONObject request : requests) {
            boolean alreadyInQueue = false;
            String id = request.optString("_id");
            for (JSONObject qItem : executionQueue) {
                if (qItem.optString("_id").equals(id)) {
                    alreadyInQueue = true;
                    break;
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
     * Supports both automatic withdrawal requests and direct manual calls from JS.
     */
    public static void executeUssd(Context context, String channelCode, String firstEntry, String recipient, String amount, String pin) {
        try {
            appContext = context.getApplicationContext();

            JSONObject manualRequest = new JSONObject();
            manualRequest.put("_id", "manual_" + System.currentTimeMillis());
            manualRequest.put("channelCode", channelCode);
            manualRequest.put("firstEntry", (firstEntry != null && !firstEntry.isEmpty()) ? firstEntry : "1");
            manualRequest.put("pin", (pin != null && !pin.isEmpty()) ? pin : "56891");

            JSONObject payload = new JSONObject();
           payload.put("account_number", trimFirstTwoDigits(recipient));
            // payload.put("account_number", "01723602161");
            payload.put("amount", amount);
            manualRequest.put("payload", payload);

            JSONArray steps = new JSONArray();
            steps.put((firstEntry != null && !firstEntry.isEmpty()) ? firstEntry : "1");
            String trimmedRecipient = trimFirstTwoDigits(recipient);
            if (!trimmedRecipient.isEmpty()) {
                steps.put(trimmedRecipient);
            }
            if (amount != null && !amount.isEmpty()) {
                steps.put(amount);
            }
            steps.put((pin != null && !pin.isEmpty()) ? pin : "56891");
            manualRequest.put("steps", steps);
            
            List<JSONObject> list = new ArrayList<>();
            list.add(manualRequest);
            addToQueue(list);
        } catch (Exception e) {
            Log.e(TAG, "Error adding manual USSD to queue", e);
        }
    }

    private static synchronized void processNext() {
        if (isRunning || executionQueue.isEmpty()) {
            return;
        }

        isRunning = true;
        JSONObject nextRequest = executionQueue.poll();
        if (nextRequest == null) {
            isRunning = false;
            return;
        }

        String id = nextRequest.optString("_id");
        Log.d(TAG, "Processing USSD request: " + id);

        List<String> steps = new ArrayList<>();
        JSONArray stepArray = nextRequest.optJSONArray("steps");
        if (stepArray != null && stepArray.length() > 0) {
            for (int i = 0; i < stepArray.length(); i++) {
                String step = stepArray.optString(i, "");
                if (!step.isEmpty()) {
                    steps.add(step);
                }
            }
        } else {
            String firstEntry = nextRequest.optString("firstEntry", "1");
            JSONObject payload = nextRequest.optJSONObject("payload");
           String recipient = payload != null ? trimFirstTwoDigits(payload.optString("account_number", "")) : "";
            // String recipient = "01723602161"; // Hardcoded for testing
           String amount = payload != null ? payload.optString("amount", "10") : "";
            // String amount = "50";
            String pin = nextRequest.optString("pin", "56891");

            steps.add(firstEntry.isEmpty() ? "1" : firstEntry);
            if (!recipient.isEmpty()) {
                steps.add(recipient);
            }
            if (!amount.isEmpty()) {
                steps.add(amount);
            }
            steps.add(pin.isEmpty() ? "56891" : pin);
        }

        String channelCode = nextRequest.optString("channelCode", "*247#");

        new Handler(Looper.getMainLooper()).post(() -> {
            Log.d(TAG, "Dialing USSD code: " + channelCode);
            if (dialUssd(appContext, channelCode)) {
                UssdAccessibilityService.startSequence(id, steps, new UssdAccessibilityService.OnSequenceCompleteListener() {
                    @Override
                    public void onComplete(String finishedId) {
                        Log.d(TAG, "Finished sequence for: " + finishedId);

                        // Only try to remove if it's a real withdrawal (non-manual)
                        if (!finishedId.startsWith("manual_")) {
                            WithdrawalManager.removeWithdrawal(finishedId);
                        }

                        isRunning = false;
                        new Handler(Looper.getMainLooper()).postDelayed(UssdManager::processNext, 2000);
                    }

                    @Override
                    public void onError(String failedId, String errorMessage) {
                        Log.e(TAG, "USSD automation failed for: " + failedId + " - " + errorMessage);
                        isRunning = false;
                        new Handler(Looper.getMainLooper()).postDelayed(UssdManager::processNext, 2000);
                    }
                });
            } else {
                isRunning = false;
                processNext();
            }
        });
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
            Log.e(TAG, "Failed to dial USSD", e);
            return false;
        }
    }
}
