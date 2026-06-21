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

    // TEST HARNESS: after the last input is entered, force the sequence to complete (so the
    // result/create-withdrawal flow always runs) instead of waiting for a final dialog that
    // some dialers/devices never expose to accessibility. TODO(REMOVE BEFORE RELEASE).
    private static final long FINAL_FORCE_DELAY_MS = 6000L;
    private static boolean forceFinalAfterInputs = false;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable POLL_RUNNABLE = UssdAccessibilityService::pollAutomation;
    private static final Runnable TIMEOUT_RUNNABLE = UssdAccessibilityService::checkTimeout;
    private static final Runnable FORCE_FINAL_RUNNABLE = UssdAccessibilityService::forceFinalResponse;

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

    /** TEST HARNESS toggle: force completion after the last input. */
    public static void setForceFinalAfterInputs(boolean force) {
        forceFinalAfterInputs = force;
    }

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

            if (!hasInputField) {
                // 1) Save the final on-screen message (success or failure - both end up here).
                String message = extractVisibleText(root);
                if (message != null && !message.isEmpty()) {
                    lastFinalMessage = message;
                }
                Notify.event(TAG, "Final USSD message: " + lastFinalMessage);

                // 2) Complete the sequence -> fires onComplete -> calls the create-withdrawal API.
                completeAutomation();

                // 3) Dismiss the dialog by tapping OK/Okay. Best-effort: we already saved the
                //    message and called the API, so we complete even if no button is present.
                if (tapOkButton(root)) {
                    Notify.event(TAG, "Dismissed final message (OK tapped)");
                } else {
                    Notify.log(TAG, "No OK/Okay button found; message already saved & reported");
                }
                return;
            }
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
            if (forceFinalAfterInputs) scheduleForcedFinal();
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
            if (forceFinalAfterInputs) scheduleForcedFinal();
        }

        schedulePolling(POLL_INTERVAL_MS);
    }

    private static void scheduleForcedFinal() {
        MAIN_HANDLER.removeCallbacks(FORCE_FINAL_RUNNABLE);
        MAIN_HANDLER.postDelayed(FORCE_FINAL_RUNNABLE, FINAL_FORCE_DELAY_MS);
    }

    /**
     * TEST HARNESS fallback: all inputs are in but no final dialog was cleanly detected.
     * Capture whatever text is visible (best-effort) and complete so the result flow runs.
     */
    private static void forceFinalResponse() {
        if (phase != Phase.WAITING_FOR_FINAL_RESPONSE) {
            return;
        }
        AccessibilityNodeInfo root = getCurrentRoot();
        if (root != null) {
            String message = extractVisibleText(root);
            if (message != null && !message.isEmpty()) {
                lastFinalMessage = message;
            }
            Notify.event(TAG, "Forcing final result after inputs (no clean dialog detected)");
            completeAutomation();
            tapOkButton(root);
        } else {
            Notify.event(TAG, "Forcing final result after inputs (no active window)");
            completeAutomation();
        }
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
        CharSequence text = node.getText();
        if (text != null && text.length() > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(text);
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
        MAIN_HANDLER.removeCallbacks(FORCE_FINAL_RUNNABLE);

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
        MAIN_HANDLER.removeCallbacks(FORCE_FINAL_RUNNABLE);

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
