package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-caller booking session tracking the search → tax/policy → reservation flow.
 *
 * A new session and revision are created whenever availability is searched again. This ensures stale tax/policy data never silently carry into a
 * reservation after the user changes room or dates.
 *
 * Lifetime: process-wide singleton — one session per callerId, held in memory.
 */
@Component
public class BookingSessionStore {

    /** Mutable booking context. NOT a record — state changes across the flow. */
    public static class BookingSession {

        // ── Availability search params ─────────────────────────────────────────
        public String revision = java.util.UUID.randomUUID().toString();
        public String propertyCode;
        public String offerCode;
        public String arrivalDate;
        public String departureDate;
        public int    numberOfAdults;
        public int    numberOfChildren;

        // ── Room / rate selection (set by getTaxAndPolicyDetails) ─────────────
        public String             selectedRoomCode;
        public String             selectedRatePlanCode;
        public List<TaxNightlyRate> selectedNightlyRates;
        /**
         * The offerCode of the SELECTED rate plan — null when the user chose an
         * alternative (non-offer) room. Drives accessCode in both taxAndPolicy and
         * reservation requests.
         */
        public String             selectedOfferCode;
        public String selectedCurrency;
        public Map<String, String> currencyCache = new java.util.HashMap<>();
        public Map<String, String> offerCache = new java.util.HashMap<>();

        // ── Last tax/policy result (set by getTaxAndPolicyDetails) ────────────
        public TaxAndPolicyResult lastTaxAndPolicy;

        // ── Nightly rates cache (populated by checkAvailability; keyed roomCode:ratePlanCode) ──
        // Values are already resolved: discountedNightlyRate ?? nightlyRate (see CrsLoyaltyQaClient.parseRooms).
        // getTaxAndPolicyDetails reads from here so the LLM never re-supplies the rates.
        public Map<String, List<TaxNightlyRate>> nightlyRatesCache = new java.util.HashMap<>();

        // ── Guest email (from player profile; survives room re-selection) ─────
        public String primaryEmail;

        /** True when a room has been selected AND tax/policy has been retrieved. */
        public boolean hasRoomSelection() {
            return selectedRoomCode != null && selectedRatePlanCode != null
                    && selectedNightlyRates != null && lastTaxAndPolicy != null;
        }

        /** Total room cost (sum of nightly rates, taxes excluded). */
        public double roomTotal() {
            if (selectedNightlyRates == null) return 0;
            return selectedNightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum();
        }
    }

    private final Map<String, BookingSession> sessions = new ConcurrentHashMap<>();

    /** Returns the current session for a caller, or null if none exists. */
    public synchronized BookingSession get(String callerId) {
        return callerId == null ? null : sessions.get(callerId);
    }

    /**
     * Called at the start of checkAvailability.
     *
     * Every new quote replaces the session and invalidates prior selections/drafts.
     */
    public synchronized BookingSession startOrRefresh(String callerId,
                                         String propertyCode, String offerCode,
                                         String arrivalDate, String departureDate,
                                         int numberOfAdults, int numberOfChildren) {
        BookingSession existing = sessions.get(callerId);
        BookingSession s = new BookingSession();
        // Preserve email across session resets so the user isn't asked again.
        if (existing != null && existing.primaryEmail != null) {
            s.primaryEmail = existing.primaryEmail;
        }
        s.propertyCode     = propertyCode;
        s.offerCode        = offerCode;
        s.arrivalDate      = arrivalDate;
        s.departureDate    = departureDate;
        s.numberOfAdults   = numberOfAdults;
        s.numberOfChildren = numberOfChildren;
        sessions.put(callerId, s);
        return s;
    }

    /**
     * Called from getTaxAndPolicyDetails after a successful result.
     * Stores the selected room, rate plan, nightly rates, and the tax/policy result
     * so booking preparation can assemble the POST body without re-asking.
     */
    /**
     * @param offerCode the rate plan's offerCode — null/empty when the user chose an
     *                  alternative (non-offer) room. Stored as selectedOfferCode and
     *                  used as accessCode in both taxAndPolicy and reservation requests.
     */
    public synchronized BookingSession selectRoom(String callerId,
                                      String roomCode, String ratePlanCode,
                                      String offerCode,
                                      List<TaxNightlyRate> nightlyRates,
                                      TaxAndPolicyResult taxAndPolicy) {
        BookingSession s = sessions.computeIfAbsent(callerId, k -> new BookingSession());
        s.revision = java.util.UUID.randomUUID().toString();
        s.selectedCurrency = s.currencyCache.get(roomCode + ":" + ratePlanCode);
        s.selectedRoomCode      = roomCode;
        s.selectedRatePlanCode  = ratePlanCode;
        s.selectedOfferCode     = (offerCode != null && !offerCode.isBlank()) ? offerCode : null;
        s.selectedNightlyRates  = nightlyRates;
        s.lastTaxAndPolicy      = taxAndPolicy;
        return s;
    }

    /**
     * Stores nightly rates for a room+ratePlan combination.
     * Called after checkAvailability / checkPublicAvailability so getTaxAndPolicyDetails
     * can retrieve the correct (already-resolved discounted) rates without relying on the LLM.
     */
    public synchronized void cacheNightlyRates(String callerId, String roomCode, String ratePlanCode,
                                   List<TaxNightlyRate> rates) {
        BookingSession s = sessions.get(callerId);
        if (s != null && roomCode != null && ratePlanCode != null && rates != null) {
            s.nightlyRatesCache.put(roomCode + ":" + ratePlanCode, rates);
        }
    }

    public synchronized void cacheRateMetadata(String callerId, String room, String rate, String currency, String offer) {
        var s = sessions.get(callerId);
        if (s != null) {
            s.currencyCache.put(room + ":" + rate, currency);
            s.offerCache.put(room + ":" + rate, offer == null || offer.isBlank() ? null : offer);
        }
    }

    /** Returns the cached nightly rates for a room+ratePlan, or null if not found. */
    public synchronized List<TaxNightlyRate> getCachedNightlyRates(String callerId, String roomCode, String ratePlanCode) {
        BookingSession s = sessions.get(callerId);
        if (s == null || roomCode == null || ratePlanCode == null) return null;
        return s.nightlyRatesCache.get(roomCode + ":" + ratePlanCode);
    }

    /** Removes the session for a caller (call on new player or explicit reset). */
    public synchronized void clear(String callerId) {
        if (callerId != null) sessions.remove(callerId);
    }

}
