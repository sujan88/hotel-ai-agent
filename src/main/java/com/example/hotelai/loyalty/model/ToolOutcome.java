package com.example.hotelai.loyalty.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Structured envelope for all tool responses returned to the LLM.
 *
 * WHY: Without a consistent wrapper, some tools return null on failure (the LLM
 * sees "null" and hallucinates), some return a domain object with a success flag,
 * and some throw. This makes the LLM's failure-handling unreliable.
 *
 * With ToolOutcome, every tool response has the same shape:
 *   { "success": true/false, "data": {...}, "errorCode": "...", "message": "..." }
 *
 * The LLM can reliably branch on "success" and relay "message" to the user.
 * errorCode gives deterministic routing (e.g. SESSION_EXPIRED → auto-retry,
 * BOOKING_FLOW_INCOMPLETE → guide user through steps).
 *
 * USAGE:
 *   return ToolOutcome.ok(playerInfo);
 *   return ToolOutcome.fail("PLAYER_NOT_FOUND", "No player found for account 1111.");
 *   return ToolOutcome.fail("SESSION_EXPIRED", "Loyalty session expired, retrying...");
 *
 * @param <T> the domain payload type (PlayerInfo, List<OfferDetail>, etc.)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolOutcome<T>(
        boolean success,
        T data,
        String errorCode,
        String message
) {

    // ── Factory methods ──────────────────────────────────────────────────────

    /** Successful outcome with payload. */
    public static <T> ToolOutcome<T> ok(T data) {
        return new ToolOutcome<>(true, data, null, null);
    }

    /** Successful outcome with payload and an informational message. */
    public static <T> ToolOutcome<T> ok(T data, String message) {
        return new ToolOutcome<>(true, data, null, message);
    }

    /** Failure with a machine-readable error code and human-readable message. */
    public static <T> ToolOutcome<T> fail(String errorCode, String message) {
        return new ToolOutcome<>(false, null, errorCode, message);
    }

    /** Failure with just a message (errorCode defaults to UNKNOWN). */
    public static <T> ToolOutcome<T> fail(String message) {
        return new ToolOutcome<>(false, null, "UNKNOWN", message);
    }

    // ── Common error codes (constants for consistency) ────────────────────────

    public static final String PLAYER_NOT_FOUND = "PLAYER_NOT_FOUND";
    public static final String SESSION_EXPIRED = "SESSION_EXPIRED";
    public static final String BOOKING_FLOW_INCOMPLETE = "BOOKING_FLOW_INCOMPLETE";
    public static final String MISSING_FIELDS = "MISSING_FIELDS";
    public static final String GATEWAY_ERROR = "GATEWAY_ERROR";
    public static final String VALIDATION_ERROR = "VALIDATION_ERROR";
    public static final String NOT_ELIGIBLE = "NOT_ELIGIBLE";
}
