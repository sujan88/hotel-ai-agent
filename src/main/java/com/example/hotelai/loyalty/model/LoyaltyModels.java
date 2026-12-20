package com.example.hotelai.loyalty.model;

import java.util.List;

/**
 * Lab-local records mirroring the real CRS loyalty JSON returned by the CRS loyalty API
 * and the DTOs in
 * a CRS loyalty REST API
 *
 * Field mapping notes are inline so this maps cleanly to the real service.
 */
public final class LoyaltyModels {

    private LoyaltyModels() {
    }

    /**
     * Flattened view of getPlayerInfo -> data[0] + loyaltyProfile.
     * accountId is the lookup key; playerTokenId is returned by the API and used
     * for all downstream calls (getOfferInfo, etc.).
     * displayName is masked for prompt safety (no raw PII into the LLM).
     */
    public record PlayerInfo(
            String accountId,
            String playerTokenId,
            String displayName,
            String tierCode,         // loyaltyProfile.tierCode, e.g. "Platinum"
            long pointsBalance,      // loyaltyProfile.pointsBalance
            String homePropertyCode,
            String previousTier,     // loyaltyProfile.previousTier
            String segment,          // propertyLoyaltyInfo[0].segment
            String host,             // propertyLoyaltyInfo[0].host
            String email,            // data[0].email — pre-populates reservation primaryEmail
            // Address fields — pre-populate ReservationGuestInfo so user is only asked for missing fields
            String firstName,        // data[0].firstName
            String lastName,         // data[0].lastName
            String addressLine1,     // data[0].address.addressLine1
            String addressLine2,     // data[0].address.addressLine2
            String country,          // data[0].address.country (2-letter ISO, e.g. "US")
            String state,            // data[0].address.state (2-letter, e.g. "NV")
            String zipCode,          // data[0].address.zip
            String phoneNumber) {    // data[0].businessPhone → cellPhone fallback
    }

    /**
     * Lightweight profile returned when searching getPlayerInfo by name/email/DOB
     * (data[] array, NO playerTokenId). Used to let the user pick the right player;
     * the full profile + token then come from getPlayerInfo by accountId.
     */
    public record PlayerSummary(
            String accountId,
            String displayName,   // masked for the selection list
            String dateOfBirth,
            String city,
            String state,
            String tierCode) {
    }

    /**
     * Mirrors getOfferInfo -> data.offerDetails[].offers[].
     * offerStatus is the raw API value ("Active" | "Inactive" | "Redeemed").
     * pointsCost / eligibleTier are mock-only conveniences (the QA API does not
     * return them); the QA gateway sets pointsCost=0 and eligibleTier="ALL".
     */
    public record OfferDetail(
            String offerCode,
            String offerName,
            String offerDescription,
            String startDate,        // stayStartDate (YYYY-MM-DD)
            String endDate,          // stayEndDate (YYYY-MM-DD)
            String offerStatus,
            String propertyCode,
            int pointsCost,
            String eligibleTier) {
    }

    /**
     * Result of the DETERMINISTIC eligibility rule — decided by code, never the LLM.
     * reasonCode: ELIGIBLE | NOT_ACTIVE | ALREADY_REDEEMED | WRONG_TIER |
     *             INSUFFICIENT_POINTS | OFFER_NOT_FOUND | UNKNOWN_PLAYER
     */
    public record EligibilityResult(
            String offerCode,
            boolean eligible,
            String reasonCode,
            int requiredPoints,
            long availablePoints) {
    }

    // ── Availability response — structured models ─────────────────────────────
    // demo/availability.json response shape.
    // See docs/availability-response-structure.md for the full field reference.

    /**
     * One night's pricing and inventory for a rate plan.
     * Maps to: nightlyRates[] (all fields are flat — no dailyAvailability wrapper).
     */
    public record NightlyRateSummary(
            String date,              // nightlyRates[].effectiveDate
            double rate,              // nightlyRates[].nightlyRate
            int availableRooms,       // nightlyRates[].availableRooms
            boolean isAvailable,      // nightlyRates[].isAvailable
            boolean isOpen,           // nightlyRates[].isOpen
            boolean isComplimentary) {// nightlyRates[].isComplimentary
    }

    /**
     * One rate plan available for a room, including offer identification,
     * stay-level pricing, inventory, and per-night detail.
     * Maps to: availableRooms[].availableRatePlans[].
     *
     * Key field: offerCode — if this equals the requested offerCode, this rate plan
     * represents the loyalty offer. If it's absent or different, it is an alternative
     * (public / other loyalty) rate.
     */
    public record RatePlanSummary(
            String ratePlanCode,        // availableRatePlans[].code
            String ratePlanName,        // availableRatePlans[].name
            String offerCode,           // availableRatePlans[].offerCode  (null for public rates)
            String offerName,           // availableRatePlans[].offerName
            double totalPrice,          // availableRatePlans[].totalStayPrice.totalStayPriceByCurrency.USD
            double avgNightlyRate,      // availableRatePlans[].averageNightlyRate (flat)
            String currency,            // always "USD" (primary currency key in API)
            int minAvailableRooms,      // availableRatePlans[].minAvailableRooms (flat)
            boolean allNightsAvailable, // true if every night in nightlyRates is isAvailable=true
            boolean anyNightComplimentary, // true if any night has isComplimentary=true
            List<NightlyRateSummary> nightlyRates) {
    }

    /**
     * One room type returned by the availability API, with its rate plan(s).
     * Maps to: availableRooms[].
     */
    public record AvailableRoomSummary(
            String roomCode,      // availableRooms[].code
            String roomName,      // availableRooms[].name
            String roomType,      // not present at room level; empty string
            int maxOccupancy,     // availableRooms[].maxTotalOccupancy
            List<RatePlanSummary> ratePlans) {
    }

    /**
     * Structured result of a demo/availability.json call.
     *
     * offerMatched = true  → the requested offerCode appears in at least one room's
     *                        availableRatePlans; matchedRooms lists those rooms/plans.
     * offerMatched = false → the offer was not found; alternativeRooms lists whatever
     *                        public or other loyalty rates were returned instead.
     *
     * Both lists may be populated simultaneously when the offer exists in some rooms
     * but not others.
     */
    public record AvailabilityResult(
            boolean success,
            String message,
            String propertyCode,
            String requestedOfferCode,                // the offerCode passed to the API
            String arrivalDate,
            String departureDate,
            boolean offerMatched,                     // requested offerCode found in response
            List<AvailableRoomSummary> matchedRooms,  // rooms carrying the requested offerCode
            List<AvailableRoomSummary> alternativeRooms) { // other rooms/rates in the response
    }

    /**
     * Rate plans attached to each of a player's offers (mbs/availableOffers.json).
     * detailsJson carries the raw `data` node (offer→rate-plan shape not yet typed —
     * map it once a successful sample is captured).
     */
    public record OfferRatePlansResult(
            boolean success,
            String message,
            String propertyCode,
            String detailsJson) {
    }

    /** Convenience wrapper. */
    public record OfferList(String playerTokenId, List<OfferDetail> offers) {
    }

    // ── Tax & Policy types (demo/taxAndPolicyDetails.json) ──────────────

    /** Per-night rate entry sent in the taxAndPolicyDetails POST body. */
    public record TaxNightlyRate(
            String effectiveDate,    // YYYY-MM-DD
            double nightlyRate,
            boolean isComplimentary) {
    }

    /** One entry in the dateRatePlanPairs array of the taxAndPolicyDetails request. */
    public record TaxDateRatePlanPair(
            String date,             // YYYY-MM-DD
            String rateCode) {
    }

    /** One line item in the tax breakdown returned by taxAndPolicyDetails. */
    public record TaxBreakdownItem(
            String name,
            String code,
            String amount,            // formatted double, e.g. "12.50"
            boolean isOptionalTax,
            boolean isPayAtHotel) {
    }

    // ── Reservation types (POST /demo/newpolyaiReservation.json) ───────────

    /**
     * Guest information for a new reservation.
     * Populated from getPlayerInfo address fields; if unavailable, collected from user.
     */
    public record ReservationGuestInfo(
            String firstName,
            String lastName,
            String country,          // 2-letter ISO, e.g. "US"
            String state,            // 2-letter state/province, e.g. "NV"
            String zipCode,
            String phoneNumber,      // E.164 format preferred, e.g. "+14155552671"
            String addressLine1,
            String addressLine2) {   // may be blank
    }

    /**
     * Credit card details collected from the user at reservation time.
     * cardNumber is last 4 digits only (never the full number).
     */
    public record ReservationBillingDetails(
            String cardNumber,       // last 4 digits, e.g. "4444"
            String creditCardToken,  // tokenized card number from payment processor
            String cardExpMonth,     // e.g. "12"
            String cardExpYear) {    // e.g. "2025"
    }

    /** Result of a POST to /newReservation.json. */
    public record NewReservationResult(
            boolean success,
            String message,
            String confirmationCode,
            String masterConfirmationCode,
            Long reservationId,
            String status,
            String propertyCode,
            String propertyName,
            String roomTypeName,
            String arrivalDate,
            String departureDate,
            String checkInTime,
            String checkOutTime,
            int numberOfAdults,
            int numberOfChildren,
            String firstName,
            String lastName,
            String primaryEmail,
            double totalAmount,
            double depositDue,
            String policyDescription,
            /** True only when the failure proves CRS did not create a booking (rejected or never reached). */
            boolean definitelyNotBooked) {
        /** Constructor for results where the not-booked flag does not apply. */
        public NewReservationResult(boolean success, String message, String confirmationCode,
                String masterConfirmationCode, Long reservationId, String status, String propertyCode,
                String propertyName, String roomTypeName, String arrivalDate, String departureDate,
                String checkInTime, String checkOutTime, int numberOfAdults, int numberOfChildren,
                String firstName, String lastName, String primaryEmail, double totalAmount,
                double depositDue, String policyDescription) {
            this(success, message, confirmationCode, masterConfirmationCode, reservationId, status,
                    propertyCode, propertyName, roomTypeName, arrivalDate, departureDate, checkInTime,
                    checkOutTime, numberOfAdults, numberOfChildren, firstName, lastName, primaryEmail,
                    totalAmount, depositDue, policyDescription, false);
        }
        /** Failure with an unknown outcome (timeouts, 5xx, empty answers). Blocks further bookings. */
        public static NewReservationResult failure(String message) {
            return new NewReservationResult(false, message,
                    null, null, null, null, null, null, null, null, null,
                    null, null, 0, 0, null, null, null, 0, 0, null, false);
        }
        /** Failure where CRS refused the request or was never reached, so no booking exists. */
        public static NewReservationResult rejected(String message) {
            return new NewReservationResult(false, message,
                    null, null, null, null, null, null, null, null, null,
                    null, null, 0, 0, null, null, null, 0, 0, null, true);
        }
    }

    /**
     * Result of a POST to demo/taxAndPolicyDetails.json.
     * Contains deposit policy, itemised tax breakdown, cancellation terms,
     * and check-in/out times for the selected room and rate plan.
     */
    public record TaxAndPolicyResult(
            boolean success,
            String message,
            String propertyCode,
            String roomCode,
            String arrivalDate,
            String departureDate,
            double depositAmount,         // required deposit (25% typical)
            String depositAmountType,     // "PERCENT" | "AMOUNT" | ""
            List<TaxBreakdownItem> taxBreakdown,
            String policyCode,            // e.g. "FLEX24"
            String cancelDescription,     // human-readable cancellation terms
            String checkInTime,           // e.g. "3:00 PM"
            String checkOutTime,          // e.g. "11:00 AM"
            boolean showTaxBreakdown,
            double totalTax) {            // sum of all tax amounts
    }

    /**
     * One reservation from GET /demo/reservations.json.
     * Matches CCCSearchReservationResponse fields.
     */
    public record ReservationSummary(
            String reservationId,         // roomResId — use this for getReservationDetail
            String confirmationCode,
            String cancellationCode,
            String status,               // e.g. "Confirmed", "Checked out", "Cancelled"
            String propertyCode,
            String propertyName,
            String arrivalDate,          // MM-dd-yy as returned by the API
            String departureDate,
            String firstName,
            String lastName,
            String email,
            String phone,
            String city,
            String state,
            String country,
            String roomOrWingcode,       // room/wing type code booked
            String last4Cc,              // last 4 digits of credit card on file
            String offerCode,
            String tRNumber,             // loyalty account / TR number
            String clientTierDesc,
            String masterConfirmationCode) {
    }

    /**
     * Result of GET /demo/reservations.json — a list search by
     * confirmationCode, guest name, email, or phone.
     */
    public record ReservationLookupResult(
            boolean success,
            String message,
            List<ReservationSummary> reservations) {

        public static ReservationLookupResult failure(String message) {
            return new ReservationLookupResult(false, message, List.of());
        }
    }

    // ── GET /demo/reservations/{roomResId}.json ─────────────────────────

    /** One tax line from settlementDetails.guestResponsibility.taxBreakdown */
    public record ReservationTaxLine(
            String name,
            String code,
            double amount,
            boolean payAtHotel) {}

    /** One night's room charge from roomChargesBreakdown */
    public record ReservationNightlyCharge(
            String date,
            String roomType,
            String ratePlan,
            double amount,
            double feesPerNight,
            double taxPerNight) {}

    /** An add-on booked with the reservation (price > 0 only) */
    public record ReservationAddon(
            String name,
            double price,
            String pricingType,
            String priceBasis) {}

    /**
     * Full detail for a single reservation from
     * GET /demo/reservations/{roomResId}.json.
     * Fields drawn from CCCIndividualBookingResponse (reservationDetails +
     * guestDetails + settlementDetails + roomChargesBreakdown + addons).
     */
    public record ReservationDetail(
            // — Reservation core —
            String roomResId,
            String confirmationCode,
            String cancellationCode,
            String status,
            String propertyCode,
            String propertyName,
            String arrivalDate,
            String departureDate,
            int numberOfAdults,
            int numberOfChildren,
            String roomTypeCode,
            String roomTypeName,
            String roomNumber,
            // — Rate / offer —
            String ratePlanCode,
            String ratePlanName,
            String offerCode,
            String offerName,
            // — Guest —
            String firstName,
            String lastName,
            String primaryEmail,
            String phone,
            String city,
            String state,
            String zipCode,
            String tRNumber,
            String clientTierDesc,
            // — Pricing (settlementDetails.guestResponsibility) —
            double roomTotal,
            double otherServicesTotal,
            double grandTotal,
            List<ReservationTaxLine> taxes,
            List<ReservationNightlyCharge> nightlyCharges,
            // — Policy —
            String cancellationPolicyName,
            String cancellationDeadline,
            // — Add-ons —
            List<ReservationAddon> addons,
            // — Extras —
            String bookingSource,
            String masterConfirmationCode,
            Long loyaltyPointsToRedeem) {
    }

    /**
     * Wrapper returned by the getReservationDetail tool.
     */
    public record ReservationDetailResult(
            boolean success,
            String message,
            ReservationDetail detail) {

        public static ReservationDetailResult failure(String message) {
            return new ReservationDetailResult(false, message, null);
        }
    }
}
