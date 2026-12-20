package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;

import java.util.List;
import java.util.Optional;

/**
 * Abstraction over the CRS loyalty backend, matching the real API contract.
 *
 * Implementations:
 *   - CrsLoyaltyMockGateway : in-memory seeded data (default).
 *   - CrsLoyaltyQaClient     : calls the LoyaltyEnvSelector base URL (localhost:9091 in local mode) when app.loyalty.gateway=qa.
 *
 * API contract (enforced by the tool layer + LoyaltyTokenSession):
 *   getPlayerInfo  — callerId + propertyCodes required; playerTokenId optional.
 *                    On the first call playerTokenId is empty; the returned token
 *                    is kept in session and passed on later calls.
 *   getOfferInfo   — callerId + playerTokenId + propertyCodes required; may be
 *                    called only AFTER getPlayerInfo (token comes from session).
 */
public interface LoyaltyGateway {

    Optional<PlayerInfo> getPlayerInfo(String callerId, String propertyCodes, String playerTokenId);

    /**
     * Search players by name/email/date of birth when the accountId is unknown.
     * Returns a list of lightweight matches (each has an accountId, no token).
     * At least one of firstName/lastName/email/dateOfBirth should be provided.
     */
    List<PlayerSummary> searchPlayers(String firstName, String lastName, String email,
                                      String dateOfBirth, String propertyCodes);

    List<OfferDetail> getOfferInfo(String callerId, String playerTokenId, String propertyCodes);

    /** Deterministic eligibility check — NEVER decided by the model. */
    EligibilityResult checkEligibility(String callerId, String playerTokenId, String propertyCodes, String offerCode);

    /**
     * Check room availability for a selected offer (demo/availability.json).
     * Requires a valid session playerTokenId. arrivalDate/departureDate are ISO yyyy-MM-dd.
     */
    AvailabilityResult checkAvailability(String callerId, String playerTokenId, String propertyCode,
                                         String offerCode, String arrivalDate, String departureDate,
                                         int numberOfAdults, int numberOfChildren);

    /**
     * Public-rate availability — no loyalty session. Called without offerCode and
     * playerTokenId. Use as a fallback when a loyalty availability check returns no
     * rooms or an expired session.
     */
    AvailabilityResult checkPublicAvailability(String propertyCode, String arrivalDate, String departureDate,
                                               int numberOfAdults, int numberOfChildren);

    /**
     * Rate plans attached to each of the player's offers (mbs/availableOffers.json).
     * hotel_id = propertyCode, player_token_id = playerTokenId.
     */
    OfferRatePlansResult getOfferRatePlans(String playerTokenId, String propertyCode);

    /**
     * Tax breakdown, deposit policy, and cancellation details for a selected room
     * (POST demo/taxAndPolicyDetails.json). Call after checkAvailability when
     * the user picks a specific room and rate plan.
     *
     * nightlyRates + ratePlanCode come from the chosen RatePlanSummary returned by
     * checkAvailability. playerTokenId is optional — pass empty/null for public rates.
     */
    /**
     * @param offerCode the rate plan's offerCode — null/empty for alternative rooms;
     *                  used as accessCode in the taxAndPolicyDetails request body.
     */
    TaxAndPolicyResult getTaxAndPolicyDetails(String propertyCode, String arrivalDate,
                                              String departureDate, int numberOfAdults,
                                              List<TaxNightlyRate> nightlyRates,
                                              String ratePlanCode, String roomCode,
                                              String playerTokenId, String offerCode);

    /**
     * Complete a room reservation (POST /demo/newReservation.json).
     * agentID is hardcoded to "LOYALTY_AI_AGENT" by the implementation.
     * Call only after getTaxAndPolicyDetails has returned a successful result and
     * the user has confirmed. guestInfo and billingDetails must be fully populated.
     */
    NewReservationResult createReservation(
            String propertyCode, String offerCode,
            String arrivalDate, String departureDate,
            int numberOfAdults, int numberOfChildren,
            String policyCode, String roomCode, String ratePlanCode,
            List<TaxNightlyRate> nightlyRates, double taxAmount,
            List<TaxBreakdownItem> taxBreakdown,
            ReservationGuestInfo guestInfo, ReservationBillingDetails billingDetails,
            String primaryEmail, String playerTokenId);

    /**
     * Search reservations by confirmation code, guest name/email, or date ranges
     * (GET /demo/reservations.json).
     *
     * The API requires at least one search param.
     * Date params are ISO yyyy-MM-dd strings; the impl passes them as query params.
     *   arrivalStartDateRange / arrivalEndDateRange  — check-in date range
     *   departureStartDateRange / departureEndDateRange — check-out date range
     */
    ReservationLookupResult lookupReservations(String propertyCodes,
                                               String confirmationCode,
                                               String firstName,
                                               String lastName,
                                               String email,
                                               String arrivalStartDate,
                                               String arrivalEndDate,
                                               String departureStartDate,
                                               String departureEndDate);

    /**
     * Full reservation detail for a single booking
     * (GET /demo/reservations/{roomResId}.json).
     * roomResId is the reservationId value returned by lookupReservations.
     */
    ReservationDetailResult getReservationDetail(String roomResId, String propertyCodes);
}
