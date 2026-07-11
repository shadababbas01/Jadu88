package com.example.paymentpanel;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

public class UssdAccessibilityService extends AccessibilityService {
    private static final String TAG = "UssdAccessService";
    private static final long PROMPT_TIMEOUT_MS = 25000L;
    private static final long POLL_INTERVAL_MS = 250L;
    private static final long STEP_DELAY_MS = 3500L;

    private enum Phase {
        IDLE,
        WAITING_FOR_PROMPT,
        WAITING_FOR_FINAL_RESPONSE,
        COMPLETED,
        FAILED
    }

    public interface OnSequenceCompleteListener {
        void onComplete(String id, String finalMessage);
        void onError(String id, String errorMessage);
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable POLL_RUNNABLE = UssdAccessibilityService::pollAutomation;
    private static final Runnable TIMEOUT_RUNNABLE = UssdAccessibilityService::checkTimeout;

    private static UssdAccessibilityService serviceInstance;
    private static OnSequenceCompleteListener completionListener;
    private static String currentAutomationId;
    private static List<String> ussdInputs = new ArrayList<>();
    private static int currentStep = 0;
    private static Phase phase = Phase.IDLE;
    private static long stepDeadlineMs = 0L;
    private static int lastHandledWindowId = -1;
    private static long nextPromptReadyAtMs = 0L;
    private static boolean promptSignalSeen = false;
    private static boolean waitingForNextPrompt = false;
    // Raw text of the final response dialog, captured before we dismiss it.
    private static String lastFinalMessage = "";

    public static void startSequence(String id, List<String> inputs, OnSequenceCompleteListener listener) {
        currentAutomationId = id;
        ussdInputs = inputs == null ? new ArrayList<>() : new ArrayList<>(inputs);
        currentStep = 0;
        phase = Phase.WAITING_FOR_PROMPT;
        stepDeadlineMs = System.currentTimeMillis() + PROMPT_TIMEOUT_MS;
        lastHandledWindowId = -1;
        nextPromptReadyAtMs = System.currentTimeMillis() + STEP_DELAY_MS;
        promptSignalSeen = false;
        waitingForNextPrompt = false;
        lastFinalMessage = "";
        completionListener = listener;

        Notify.event(TAG, "USSD automation started (" + ussdInputs.size() + " steps)");
        Log.d(TAG, "Waiting for USSD prompt 1");

        schedulePolling(0L);
        scheduleTimeout();
    }

    /** Stops the active automation without reporting completion or retrying the transaction. */
    public static void cancelSequence() {
        MAIN_HANDLER.post(() -> {
            MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
            MAIN_HANDLER.removeCallbacks(TIMEOUT_RUNNABLE);
            phase = Phase.IDLE;
            completionListener = null;
            currentAutomationId = null;
            ussdInputs.clear();
            currentStep = 0;
            stepDeadlineMs = 0L;
            lastHandledWindowId = -1;
            nextPromptReadyAtMs = 0L;
            promptSignalSeen = false;
            waitingForNextPrompt = false;
            lastFinalMessage = "";
            if (serviceInstance != null) {
                serviceInstance.performGlobalAction(GLOBAL_ACTION_BACK);
            }
            Notify.log(TAG, "USSD automation cancelled");
        });
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (phase == Phase.IDLE || phase == Phase.COMPLETED || phase == Phase.FAILED) {
            return;
        }

        int eventType = event.getEventType();
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if ((currentStep == 0 || waitingForNextPrompt)
                    && System.currentTimeMillis() >= nextPromptReadyAtMs) {
                promptSignalSeen = true;
            }
            schedulePolling(0L);
        }
    }

    @Override
    public void onInterrupt() {
        failAutomation("USSD automation interrupted", currentStep);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        serviceInstance = this;
        Log.d(TAG, "Service Connected");
    }

    private static void schedulePolling(long delayMs) {
        MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
        MAIN_HANDLER.postDelayed(POLL_RUNNABLE, delayMs);
    }

    private static void scheduleTimeout() {
        MAIN_HANDLER.removeCallbacks(TIMEOUT_RUNNABLE);
        MAIN_HANDLER.postDelayed(TIMEOUT_RUNNABLE, PROMPT_TIMEOUT_MS);
    }

    private static void pollAutomation() {
        if (phase == Phase.IDLE || phase == Phase.COMPLETED || phase == Phase.FAILED) {
            return;
        }

        AccessibilityNodeInfo root = getCurrentRoot();
        if (root == null) {
            schedulePolling(POLL_INTERVAL_MS);
            return;
        }

        boolean hasInputField = hasInputField(root);
        long now = System.currentTimeMillis();
        int currentWindowId = root.getWindowId();

        if (phase == Phase.WAITING_FOR_PROMPT) {
            if (now < nextPromptReadyAtMs) {
                schedulePolling(POLL_INTERVAL_MS);
                return;
            }

            boolean isFirstPrompt = currentStep == 0 && lastHandledWindowId == -1;
            boolean isNewDialog = currentWindowId != lastHandledWindowId;
            boolean canConsumePrompt = currentStep == 0 || waitingForNextPrompt;
            if (hasInputField && canConsumePrompt && (isFirstPrompt || isNewDialog || promptSignalSeen)) {
                enterCurrentStep(root);
                return;
            }
        } else if (phase == Phase.WAITING_FOR_FINAL_RESPONSE) {
            if (now < nextPromptReadyAtMs) {
                schedulePolling(POLL_INTERVAL_MS);
                return;
            }

            // All steps (including the PIN) have already been entered, so whatever prompt is
            // showing now is the final result - even if the provider's dialog still shows an
            // input field (e.g. Nagad keeps one open for its "0. Main Menu" prompt after a
            // successful cash-out, instead of closing to a plain OK dialog like bKash does).
            // 1) Save the final on-screen message (success or failure - both end up here).
            String message = extractVisibleText(root);
            if (message != null && !message.isEmpty()) {
                lastFinalMessage = message;
            }
            Notify.event(TAG, "Final USSD response captured");

            // 2) Complete the sequence -> fires onComplete -> calls the create-withdrawal API.
            completeAutomation();

            // 3) Dismiss the dialog. Best-effort: we already saved the message and called the
            //    API, so we complete even if no matching button is present.
            if (hasInputField) {
                // An input field is still present -> tapping Send would submit it and could
                // advance into another menu; Cancel just closes the session cleanly.
                if (tapCancelButton(root)) {
                    Notify.event(TAG, "Dismissed final message (Cancel tapped)");
                } else {
                    Notify.log(TAG, "No Cancel button found; message already saved & reported");
                }
            } else if (tapOkButton(root)) {
                Notify.event(TAG, "Dismissed final message (OK tapped)");
            } else {
                Notify.log(TAG, "No OK/Okay button found; message already saved & reported");
            }
            return;
        }

        schedulePolling(POLL_INTERVAL_MS);
    }

    private static void checkTimeout() {
        if (phase == Phase.IDLE || phase == Phase.COMPLETED || phase == Phase.FAILED) {
            return;
        }

        if (System.currentTimeMillis() > stepDeadlineMs) {
            failAutomation("USSD timeout while waiting for step " + (currentStep + 1), currentStep);
        } else {
            scheduleTimeout();
        }
    }

    private static void enterCurrentStep(AccessibilityNodeInfo root) {
        if (currentStep >= ussdInputs.size()) {
            phase = Phase.WAITING_FOR_FINAL_RESPONSE;
            stepDeadlineMs = System.currentTimeMillis() + PROMPT_TIMEOUT_MS;
            Log.d(TAG, "Waiting for final USSD response");
            scheduleTimeout();
            return;
        }

        AccessibilityNodeInfo inputField = findInputField(root);
        if (inputField == null) {
            schedulePolling(POLL_INTERVAL_MS);
            return;
        }

        String input = ussdInputs.get(currentStep);
        int displayIndex = currentStep + 1;
        // Never toast/log the input VALUE (the last step is the PIN) - only the step index.
        Notify.event(TAG, "Entering USSD input " + displayIndex + "/" + ussdInputs.size());

        clearUssdInputField(inputField);
        typeIntoUssdInputField(inputField, input);

        if (tapSendButton(root)) {
            Log.d(TAG, "Send tapped");
        } else {
            Log.d(TAG, "Send button not found, continuing with prompt wait");
        }

        lastHandledWindowId = root.getWindowId();
        currentStep++;
        long now = System.currentTimeMillis();
        nextPromptReadyAtMs = now + STEP_DELAY_MS;
        promptSignalSeen = false;
        waitingForNextPrompt = currentStep < ussdInputs.size();
        stepDeadlineMs = now + PROMPT_TIMEOUT_MS;
        scheduleTimeout();

        if (currentStep < ussdInputs.size()) {
            phase = Phase.WAITING_FOR_PROMPT;
            Log.d(TAG, "Waiting for USSD prompt " + (currentStep + 1));
        } else {
            phase = Phase.WAITING_FOR_FINAL_RESPONSE;
            Log.d(TAG, "Waiting for final USSD response");
        }

        schedulePolling(POLL_INTERVAL_MS);
    }

    private static AccessibilityNodeInfo getCurrentRoot() {
        if (serviceInstance == null) {
            return null;
        }
        return serviceInstance.getRootInActiveWindow();
    }

    private static boolean hasInputField(AccessibilityNodeInfo node) {
        return findInputField(node) != null;
    }

    /** Collects visible text from a dialog tree so the final result message can be reported. */
    private static String extractVisibleText(AccessibilityNodeInfo node) {
        if (node == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        collectText(node, sb);
        return sb.toString().trim();
    }

    private static void collectText(AccessibilityNodeInfo node, StringBuilder sb) {
        if (node == null) {
            return;
        }
        // Skip clickable nodes (Send/Cancel/OK buttons) - their labels are not part of the
        // provider's result message and can corrupt status detection (e.g. a "Cancel" button
        // label making a genuinely successful message match the "cancel" failure keyword).
        if (!node.isClickable()) {
            CharSequence text = node.getText();
            if (text != null && text.length() > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(text);
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectText(node.getChild(i), sb);
        }
    }

    private static AccessibilityNodeInfo findInputField(AccessibilityNodeInfo node) {
        if (node == null) {
            return null;
        }

        String viewId = node.getViewIdResourceName();
        if (viewId != null && viewId.contains("input_field")) {
            return node;
        }

        CharSequence className = node.getClassName();
        if (className != null && className.toString().contains("EditText")) {
            return node;
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo result = findInputField(node.getChild(i));
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    private static void clearUssdInputField(AccessibilityNodeInfo node) {
        if (node == null) {
            return;
        }

        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    private static void typeIntoUssdInputField(AccessibilityNodeInfo node, String text) {
        if (node == null) {
            return;
        }

        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    private static boolean tapSendButton(AccessibilityNodeInfo root) {
        return clickButtonByTexts(root, new String[]{"Send", "OK", "Answer", "ঠিক আছে", "পাঠান"});
    }

    private static boolean tapOkButton(AccessibilityNodeInfo root) {
        return clickButtonByTexts(root, new String[]{
                "OK", "Ok", "Okay", "OKAY", "Dismiss", "Close", "Done",
                "ঠিক আছে", "বন্ধ করুন"
        });
    }

    private static boolean tapCancelButton(AccessibilityNodeInfo root) {
        return clickButtonByTexts(root, new String[]{"Cancel", "CANCEL", "বাতিল"});
    }

    private static boolean clickButtonByTexts(AccessibilityNodeInfo root, String[] texts) {
        if (root == null) {
            return false;
        }

        for (String text : texts) {
            List<AccessibilityNodeInfo> buttons = root.findAccessibilityNodeInfosByText(text);
            for (AccessibilityNodeInfo button : buttons) {
                if (button != null && button.isClickable()) {
                    button.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    return true;
                }
            }
        }
        return false;
    }

    private static void completeAutomation() {
        phase = Phase.COMPLETED;
        waitingForNextPrompt = false;
        promptSignalSeen = false;
        MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
        MAIN_HANDLER.removeCallbacks(TIMEOUT_RUNNABLE);

        if (completionListener != null) {
            OnSequenceCompleteListener listener = completionListener;
            String id = currentAutomationId;
            String finalMessage = lastFinalMessage;
            completionListener = null;
            currentAutomationId = null;
            listener.onComplete(id, finalMessage);
        }

        Notify.event(TAG, "USSD automation completed");
    }

    private static void failAutomation(String message, int failedStepIndex) {
        if (phase == Phase.FAILED || phase == Phase.COMPLETED) {
            return;
        }

        phase = Phase.FAILED;
        waitingForNextPrompt = false;
        promptSignalSeen = false;
        MAIN_HANDLER.removeCallbacks(POLL_RUNNABLE);
        MAIN_HANDLER.removeCallbacks(TIMEOUT_RUNNABLE);

        String errorMessage = message + " (failedStepIndex=" + failedStepIndex + ")";
        Log.e(TAG, errorMessage);

        if (completionListener != null) {
            OnSequenceCompleteListener listener = completionListener;
            String id = currentAutomationId;
            completionListener = null;
            currentAutomationId = null;
            listener.onError(id, errorMessage);
        }
    }
}
