package com.example.paymentpanel;

import java.util.Locale;

/**
 * Maps a final on-screen USSD/transaction message to a terminal status.
 *
 * Rules:
 *   - Failure hints take precedence (a message that contains both must NOT be auto-approved).
 *   - Only clearly successful messages map to APPROVED.
 *   - A non-empty message that is neither a clear success nor a known failure is treated as
 *     a FAILURE (REJECTED). Per product rule: "if any other message appears, send failure."
 *   - Only an EMPTY/absent message (no dialog captured at all) stays PENDING, so the queue
 *     can retry rather than wrongly report a failure.
 */
public final class ResultStatusMapper {

    private ResultStatusMapper() {}

    public static final String APPROVED = "approved";
    public static final String REJECTED = "rejected";
    public static final String PENDING  = "pending"; // uncertain -> explicitly NOT approved

    // Checked first. Conservative: if any of these appear, we reject rather than risk a false approval.
    private static final String[] FAILURE_HINTS = {
            "invalid", "incorrect", "wrong pin", "wrong", "insufficient", "not enough",
            "fail", "failed",  "cancelled", "canceled", "timeout", "timed out",
            "reject", "rejected", "declined", "unable", "error", "not allowed",
            "limit exceeded", "exceeded", "blocked", "expired", "try again", "not ", "no ",
            "duplicate"
    };

    private static final String[] SUCCESS_HINTS = {
            "successful", "success", "approved", "completed", "complete",
            "has been sent", "sent to", "confirmed", "trxid", "txnid"
    };

    /**
     * Empty message -> PENDING (nothing captured; let the queue retry).
     * Clear success -> APPROVED. Everything else (failure hints OR any other
     * non-empty message) -> REJECTED.
     */
    public static String mapStatus(String rawMessage) {
        if (rawMessage == null || rawMessage.trim().isEmpty()) {
            return PENDING;
        }
        String m = rawMessage.toLowerCase(Locale.ROOT);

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
        // Non-empty but unrecognized -> treat as failure, never silently approve.
        return REJECTED;
    }
}
