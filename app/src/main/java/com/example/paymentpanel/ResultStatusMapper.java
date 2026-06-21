package com.example.paymentpanel;

/**
 * Maps a final on-screen USSD/transaction message to a terminal status.
 *
 * Rules:
 *   - Failure hints take precedence (a message that contains both must NOT be auto-approved).
 *   - Only clearly successful messages map to APPROVED.
 *   - Anything uncertain maps to PENDING (never APPROVED).
 */
public final class ResultStatusMapper {

    private ResultStatusMapper() {}

    public static final String APPROVED = "approved";
    public static final String REJECTED = "rejected";
    public static final String PENDING  = "pending"; // uncertain -> explicitly NOT approved

    // Checked first. Conservative: if any of these appear, we reject rather than risk a false approval.
    private static final String[] FAILURE_HINTS = {
            "invalid", "incorrect", "wrong pin", "wrong", "insufficient", "not enough",
            "fail", "failed", "cancel", "cancelled", "canceled", "timeout", "timed out",
            "reject", "rejected", "declined", "decline", "unable", "error", "not allowed",
            "limit exceeded", "exceeded", "blocked", "expired", "try again"
    };

    private static final String[] SUCCESS_HINTS = {
            "successful", "success", "approved", "completed", "complete",
            "has been sent", "sent to", "confirmed", "trxid", "txnid"
    };

    /** Uncertain -> PENDING (never APPROVED). */
    public static String mapStatus(String rawMessage) {
        if (rawMessage == null || rawMessage.trim().isEmpty()) {
            return PENDING;
        }
        String m = rawMessage.toLowerCase();

        for (String hint : FAILURE_HINTS) {
            if (m.contains(hint)) {
                return REJECTED;
            }
        }
        for (String hint : SUCCESS_HINTS) {
            if (m.contains(hint)) {
                return APPROVED;
            }
        }
        return PENDING;
    }
}
