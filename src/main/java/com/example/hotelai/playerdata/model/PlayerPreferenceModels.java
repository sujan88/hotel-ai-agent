package com.example.hotelai.playerdata.model;

import java.util.List;

/**
 * Domain records for player preference data from the PlayerData MySQL database (hotel_demo).
 *
 * Real schema (confirmed from HBM mappings in playerdata_java11):
 *
 *   reservation          – reservationId, propertyId, confirmationCode, guestAccountId,
 *                          reservationDateTime, loyaltySolutionCode
 *
 *   roomres              – roomResId, reservationId, propertyId, firstName, lastName,
 *                          email, isCancelled, smokingPreference, specialRequests
 *
 *   guest_reservation_pref – id, reservation_id, roomres_id, question_id,
 *                             option_ids, option_text, guest_option_label,
 *                             guest_option_text, pre_question_option_label,
 *                             pre_question_option_text, created_dt, lastupdated_dt
 *
 *   guest_pref_question  – question_id, property_id, question_text, question_category,
 *                          code, questionLabel, selection_type, order_index,
 *                          is_deleted, isDisplayOnBookingUI
 *
 *   guest_info           – guestInfoId, roomResId, firstName, lastName,
 *                          emailAddress, loyaltyNumber, tRNumber, clientTierAG
 *
 * Lookup path by accountId:
 *   reservation.guestAccountId = accountId
 *     → guest_reservation_pref.reservation_id = reservation.reservationId
 *       → guest_pref_question.question_id = guest_reservation_pref.question_id
 *
 * Alternative for Example players (tRNumber = Total Rewards number):
 *   guest_info.tRNumber = accountId (or guest_info.loyaltyNumber)
 *     → roomres.roomResId = guest_info.roomResId
 *       → reservation.reservationId = roomres.reservationId
 */
public  class PlayerPreferenceModels {

    private PlayerPreferenceModels() {}

    /**
     * A single preference answer recorded during a reservation.
     *
     * Maps to one row in guest_reservation_pref joined with guest_pref_question.
     *
     * Example:
     *   category     = "BED_TYPE"
     *   questionCode = "BED_PREF"
     *   questionText = "What bed type do you prefer?"
     *   answerLabel  = "King"
     *   answerText   = "King Non-Smoking"
     */
    public record GuestPrefAnswer(
            String category,       // guest_pref_question.question_category
            String questionCode,   // guest_pref_question.code
            String questionText,   // guest_pref_question.question_text
            String answerLabel,    // guest_reservation_pref.guest_option_label
            String answerText      // guest_reservation_pref.guest_option_text or option_text
    ) {}

    /**
     * Aggregated preference profile for a player, built from their recent reservations.
     *
     * Preferences are de-duplicated by (category, questionCode) — most recent answer wins.
     * maskedName = "John D." — never raw PII to the LLM.
     */
    public record PlayerPreferenceSummary(
            String accountId,
            String maskedName,
            String propertyId,           // most recent property
            int reservationsScanned,     // how many reservations were included
            List<GuestPrefAnswer> preferences
    ) {}

    /**
     * Lightweight result from a name/email search — no preferences loaded.
     * Used to resolve an accountId before fetching the full profile.
     */
    public record PlayerSearchResult(
            String accountId,
            String maskedName,
            String maskedEmail,
            String propertyId
    ) {}

    /**
     * A reservation summary — returned when querying recent stays by accountId.
     */
    public record ReservationSummary(
            String reservationId,
            String confirmationCode,
            String propertyId,
            String reservationDateTime,
            boolean cancelled,
            String smokingPreference,
            String specialRequests
    ) {}

    /**
     * A single roomres row returned when querying by guestAccountId.
     *
     * Columns confirmed from roomRes.hbm.xml:
     *   roomResId, reservationId, propertyId, confirmationCode,
     *   firstName, lastName, email, resStatus, isCancelled,
     *   arrivalDate, departureDate, created, total, tax,
     *   smokingPreference, specialRequests,
     *   loyaltyOfferOrTierCode, loyaltyOfferCode
     */
    public record RoomResSummary(
            String roomResId,
            String reservationId,
            String propertyId,
            String confirmationCode,
            String maskedName,           // "John D." — PII masked
            String resStatus,            // e.g. "ACTIVE", "CANCELLED"
            boolean cancelled,
            String arrivalDate,
            String departureDate,
            String created,              // roomres.created — booking creation timestamp
            double total,
            String smokingPreference,
            String specialRequests,
            String loyaltyOfferCode
    ) {}

    /**
     * Aggregate stats over a set of roomres rows.
     * propertyId is null when the query was not filtered by property.
     */
    public record RoomResStats(
            String accountId,
            long count,
            String since,               // ISO date the window starts from
            String propertyId,          // null = all properties
            long cancelledCount,
            double totalRevenue,
            String note                 // null = normal; non-null = informational message (e.g. date range was capped)
    ) {}

    /**
     * Guest info linked to a room reservation (from guest_info table).
     * tRNumber = Total Rewards / Example loyalty number.
     */
    public record GuestInfo(
            String roomResId,
            String firstName,
            String lastName,
            String maskedEmail,
            String loyaltyNumber,
            String trNumber,          // tRNumber — Example Total Rewards
            String clientTierAg       // Example tier code
    ) {}

    // ── Addon / dayres models ─────────────────────────────────────────────────

    /**
     * A single addon booking from addonres.
     *
     * isDayLevel: 0 = stay-level (linked via roomResId), 1 = day-level (linked via dayResId).
     * isUpSellRes: 1 = this addon was generated as an upsell.
     * addOnSource: channel that created it (IBE, CALL_CENTER, STAFF, etc.)
     */
    public record AddonBooking(
            String addOnResId,
            String addonName,         // addonres.name
            int isDayLevel,           // 0=stay-level, 1=day-level
            int quantity,
            double total,             // addonres.total (incl. tax)
            int isUpSellRes,          // 1 if created as upsell
            String addOnSource,       // originating channel
            String effectiveDate,     // addonres.effectiveDate
            String roomResId          // parent roomres
    ) {}

    /**
     * Frequency and spend aggregated per addon name across a time window.
     * Used for "what addons does this player tend to book?" analysis.
     */
    public record AddonFrequency(
            String addonName,
            long timesBooked,         // number of addonres rows with this name
            double totalSpend,        // SUM(addonres.total)
            double avgSpend,          // AVG(addonres.total)
            long upsellCount,         // SUM(addonres.isUpSellRes)
            String levelType          // "day-level", "stay-level", or "mixed"
    ) {}

    /**
     * Aggregate night-level stay profile built from dayres rows for a player.
     *
     * Columns confirmed from dayRes.hbm.xml:
     *   dayResId, roomResId, date (serverDate), dayOfStay, total,
     *   isComplimentary, lmsRateCode (= loyaltyProviderRateCode)
     */
    public record StayNightProfile(
            String accountId,
            long totalNights,             // total dayres rows (non-cancelled stays)
            long complimentaryNights,     // nights where isComplimentary=1
            double avgNightlyRate,        // AVG(dayres.total)
            double compNightPct,          // complimentaryNights / totalNights * 100
            String earliestNight,         // MIN(dayres.date)
            String latestNight            // MAX(dayres.date)
    ) {}

    // ── control_segment + comp_restrictions_rules ────────────────────

    /**
     * One row from control_segment.
     *
     * controlSegmentId is the numeric segmentId returned by the getPlayerInfo loyalty API.
     * controlSegmentName is the VARCHAR string stored in controlsegment_compnight.controlSegment —
     * the two tables are joined via NAME (string), not by the numeric ID.
     */
    public record ControlSegment(
            long controlSegmentId,       // control_segment.controlSegmentId
            String controlSegmentName,   // string used in controlsegment_compnight.controlSegment
            String propertyId
    ) {}

    /**
     * One row from comp_restrictions_rules.
     *
     * segmentId → control_segment.controlSegmentId (numeric FK).
     * All max/min fields are nullable — null means "no restriction for that dimension".
     *
     * Dimensions:
     *   maxNightMonth    — max comp nights within a calendar month
     *   maxNightWeek     — max comp nights within a calendar week
     *   maxNightPerStay  — max comp nights per single reservation
     *   maxRoomsDay      — max rooms comp'd on any single date
     *   minLeadTime      — booking must be placed ≥ N days before arrival
     *   maxLeadTime      — booking must be placed ≤ N days before arrival
     *   gapNights        — minimum days required between consecutive comp bookings
     *   countNoShow      — whether no-show reservations count against the limits
     */
    public record CompRestrictionRule(
            long compResRuleId,
            long segmentId,              // FK → control_segment.controlSegmentId
            String segmentName,          // resolved from control_segment
            String propertyId,
            Integer minLeadTime,
            Integer maxLeadTime,
            Integer maxNightMonth,
            Integer maxNightWeek,
            Integer maxNightPerStay,
            Integer maxRoomsDay,
            Integer gapNights,
            boolean countNoShow
    ) {}

    /**
     * Computed comp-night eligibility result for a player on a specific stay.
     *
     * Built by combining the player's comp_restrictions_rules with their
     * historical controlsegment_compnight usage. The availability API runs
     * exactly this check before returning comp-rate results.
     *
     * Fields ending in "Used" = nights already committed in the history table.
     * Fields ending in "Allowed" = the limit from comp_restrictions_rules (null = unlimited).
     * Fields ending in "Remaining" = allowed − used (null = unlimited).
     *
     * leadTimeOk = true if today falls within [arrival − maxLeadTime, arrival − minLeadTime].
     * gapOk      = true if no comp nights exist within gapNights days of the requested arrival.
     * eligible   = true only when ALL applicable dimension checks pass.
     */
    public record CompEligibilityCheck(
            String accountId,
            String segmentName,
            String propertyId,
            String arrivalDate,
            String departureDate,
            // Monthly window
            Integer maxNightMonth,
            long usedThisMonth,
            Integer remainingThisMonth,
            // Weekly window
            Integer maxNightWeek,
            long usedThisWeek,
            Integer remainingThisWeek,
            // Per-stay window
            Integer maxNightPerStay,
            long usedThisStay,
            Integer remainingThisStay,
            // Lead time
            Integer minLeadTime,
            Integer maxLeadTime,
            boolean leadTimeOk,
            // Gap nights
            Integer gapNights,
            String lastCompNightDate,    // most recent committed comp night for this player
            boolean gapOk,
            // Overall verdict
            boolean eligible,
            String ineligibilityReason   // null when eligible
    ) {}

    // ── controlsegment_compnight ──────────────────────────────────────────────

    /**
     * One row from controlsegment_compnight.
     *
     * comp_night is the calendar date of the complimentary night.
     * controlSegment is the loyalty control-segment code (e.g. "FREE_PLAY").
     * isCompRestrictionRuleAllowed: false = this comp night was blocked by a restriction rule.
     * status: e.g. "PENDING", "APPLIED", "CANCELLED".
     *
     * Only populated for properties where loyalty_program_setting.enableCompRestrictions = 1.
     */
    public record CompNightRecord(
            long compNightId,
            long roomResId,
            String controlSegment,
            String accountId,
            String propertyId,         // controlsegment_compnight.property_id
            String status,
            String compNight,          // date field — "YYYY-MM-DD"
            boolean isCancelled,
            boolean isCompRestrictionRuleAllowed,
            String createdOn,
            String lastUpdatedOn
    ) {}

    /**
     * Aggregated comp-night stats for a player in a date window.
     * Use alongside the raw CompNightRecord list for summary-level questions.
     */
    public record CompNightSummary(
            String accountId,
            String windowStart,
            String windowEnd,
            long totalCompNights,
            long activeCompNights,      // isCancelled = 0
            long cancelledCompNights,
            long restrictionBlocked,    // isCompRestrictionRuleAllowed = 0
            List<String> propertyIds,
            List<String> controlSegments
    ) {}

    // ── loyalty_program_setting (comp-restriction fields only) ────────────────

    /**
     * Comp-restriction configuration for a property from loyalty_program_setting.
     *
     * enableCompRestrictions = 1 means controlsegment_compnight rows exist for this property.
     * baseSegment is the root control-segment code configured for the property.
     * showCompAvailabilityOnCalendar controls IBE calendar display of comp nights.
     */
    public record PropertyCompSetting(
            String propertyId,
            boolean enableCompRestrictions,
            String baseSegment,
            boolean showCompAvailabilityOnCalendar,
            boolean allowPointRedemption
    ) {}

    // ── roomres_loyalty_offer ─────────────────────────────────────────────────

    /**
     * One row from roomres_loyalty_offer — a loyalty offer applied to a specific roomres.
     *
     * Note: the FK column is spelled "roomresId" (lowercase 's') in the actual schema.
     * offerStatus: AVAILABLE, REDEEMED, VOIDED, EXPIRED, etc.
     * redeemedStatusCode: typically 'Y' (success), 'N' (failure), 'P' (pending).
     */
    public record LoyaltyOfferRedemption(
            long id,
            long roomResId,            // roomres_loyalty_offer.roomresId
            String accountId,
            String offerId,
            String ratePlanId,
            String offerStatus,
            String redeemedOn,         // datetime → string
            String redeemedStatusCode, // 'Y'/'N'/'P'
            String redeemStartDate,
            String redeemEndDate,
            Integer pointsRedeemed,
            Double redeemableCash,
            String voidOn,
            String voidStatusCode
    ) {}

    // ── roomres_extension ─────────────────────────────────────────────────────

    /**
     * Extension columns for a room reservation (one-to-one with roomres).
     *
     * offerName / offerDescription — the loyalty offer name applied at booking time.
     * singleUseCouponCode — promo/coupon applied.
     * isBrgBooking — true if this was booked through a Brand Reward Group flow.
     * dayUseOnly — true if no overnight stay (day-use booking).
     */
    public record RoomResExtensionDetail(
            long roomResId,
            String offerName,
            String offerDescription,
            String frequentGuestNumber,
            String singleUseCouponCode,
            double totalCouponDiscountApplied,
            boolean isBrgBooking,
            boolean dayUseOnly
    ) {}

    // ── roomResBookingHistory ─────────────────────────────────────────────────

    /**
     * Audit record for property-transfer or confirmation-code changes on a roomres.
     *
     * Created whenever a reservation is moved to a different property or its
     * confirmationCode is changed (e.g. after a modify/transfer operation).
     */
    public record BookingHistoryRecord(
            long historyId,
            long roomResId,
            String oldPropertyId,
            String newPropertyId,
            String confirmationCode,
            String oldConfirmationCode,
            String status,
            String updatedBy,
            String updatedDateTime
    ) {}

    /**
     * Per-property stay + night + addon breakdown for a player.
     *
     * Built by grouping roomres, dayres, and addonres by propertyId.
     * propertyName is resolved from the property table (LEFT JOIN); falls back
     * to propertyId if the join returns null.
     *
     * NOTE: if property.propertyName does not exist in your schema, adjust the
     * column reference in PlayerDataPlayerRepository.getStayBreakdownByProperty().
     */
    public record PropertyStayBreakdown(
            String propertyId,
            String propertyName,           // property.propertyName; may equal propertyId if not found
            long stayCount,                // total roomres rows (active + cancelled)
            long cancelledCount,
            double totalRevenue,           // SUM of non-cancelled roomres.total
            double avgStayTotal,           // AVG roomres.total
            double avgNights,              // AVG DATEDIFF(departureDate, arrivalDate)
            long totalNights,              // COUNT dayres rows (non-cancelled stays)
            long complimentaryNights,      // SUM dayres.isComplimentary
            double compNightPct,           // complimentaryNights / totalNights * 100
            double avgNightlyRate,         // AVG dayres.total
            long addonBookings,            // COUNT addonres rows
            double addonSpend              // SUM addonres.total
    ) {}

    /**
     * Per-property, per-addon breakdown — how many times a player booked each addon
     * at each property.
     *
     * Used for "which property does this player spend the most on spa/dining?"
     */
    public record PropertyAddonFrequency(
            String propertyId,
            String propertyName,
            String addonName,
            long timesBooked,
            double totalSpend,
            long upsellCount
    ) {}

    // ── Property lookup ──────────────────────────────────────────────────────

    /**
     * Minimal property record used to resolve a short propertyCode (e.g. "DEMO1")
     * to the numeric propertyId used in all other PlayerData tables.
     *
     * property.propertyCode is the human-readable short identifier that appears in
     * the loyalty API responses and in the Hotel-AI-Lab UI "Property codes" field.
     * All database tools require the numeric propertyId, so this lookup must be done
     * before calling any comp restriction or availability tool.
     */
    public record PropertyInfo(
            String propertyId,    // numeric PK — use this in all database tools
            String propertyCode,  // short code e.g. "DEMO1"
            String propertyName   // display name e.g. "Oricas Casino Resort"
    ) {}

    // ── CompNightFullReport ───────────────────────────────────────────────────

    /**
     * Combined comp-night report: historical usage + restriction-rule limits +
     * current-period (month/week) remaining allowance — all in one response.
     *
     * Designed to answer "summarise comp nights for player X, segmentId 4" in a
     * single tool call.  The availability API enforces exactly these same limits
     * via CompRestrictionUtil; this record mirrors that logic for observability.
     *
     * countNoShow is stored in comp_restrictions_rules but not enforced by the
     * availability engine (confirmed from CompRestrictionUtil source scan).
     */
    public record CompNightFullReport(
            String accountId,
            String propertyId,
            String segmentName,              // resolved from control_segment
            long segmentId,

            // ── Historical summary (last N months) ────────────────────────
            int monthsBack,
            long totalCompNights,            // all rows in window
            long committedNights,            // status=COMMITTED, not cancelled, not changed
            long cancelledNights,
            long blockedNights,              // isCompRestrictionRuleAllowed=0
            String earliestCompNight,        // oldest comp_night in window
            String latestCompNight,          // most recent comp_night (for gap-check context)

            // ── Restriction rule limits ───────────────────────────────────
            Integer maxNightMonth,           // null = unlimited
            Integer maxNightWeek,
            Integer maxNightPerStay,
            Integer maxRoomsDay,             // max simultaneous comp rooms per day
            Integer gapNights,               // required gap between comp stays
            Integer minLeadTime,             // earliest booking window (days before arrival)
            Integer maxLeadTime,             // latest booking window
            boolean countNoShow,             // stored but not yet enforced — informational

            // ── Current-period usage & remaining ─────────────────────────
            long usedThisMonth,
            Integer remainingThisMonth,      // null if maxNightMonth is null
            String currentMonthWindow,       // e.g. "2026-06-01 → 2026-06-30"

            long usedThisWeek,
            Integer remainingThisWeek,       // null if maxNightWeek is null
            String currentWeekWindow,        // e.g. "2026-06-15 → 2026-06-21 (week starts SUNDAY)"
            String weekStartDay              // "SUNDAY" or "MONDAY" etc — from portal_config.calendarStartDay
    ) {}

    /**
     * Comprehensive player intelligence snapshot — aggregates all available data
     * for a guest in one response so the LLM can generate segments, insights,
     * and personalized recommendations without multiple round-trips.
     *
     * Triggered by questions like:
     *   "Tell me about this player", "Explain this guest",
     *   "What type of player is this?", "What are this player's preferences?",
     *   "Give me a full profile of this guest", "Who is this player?"
     *
     * The LLM synthesizes the raw data into:
     *   - Human-friendly travel segments (Luxury Traveler, Experience Seeker,
     *     Frequent Visitor, Premium Room Buyer, Business Traveler)
     *   - Behavioral insights (preferred room categories, booking habits, spend trends)
     *   - Personalized recommendations (next best room upgrade, addon, offer, package)
     */
    public record PlayerFullAnalysis(
            String accountId,
            int analysisMonths,                         // lookback window used
            PlayerStayProfile stayProfile,              // core stats + automated persona
            StayNightProfile nightProfile,              // night-level: total nights, comp%, avg rate
            List<AddonFrequency> topAddons,             // full ranked addon list
            List<PropertyStayBreakdown> propertyBreakdown, // per-property visit + spend data
            PlayerPreferenceSummary preferences         // explicit room/dining preferences (may be null)
    ) {}

    /**
     * Full player persona — combines roomres aggregates, dayres night-level data,
     * and addonres spend/frequency into a single profile.
     *
     * personaLabel is a computed classification:
     *   HIGH_VALUE_UPSELL_TARGET, ADDON_ENTHUSIAST, LOYALTY_COMPED_GUEST,
     *   EXTENDED_STAY_GUEST, BUDGET_TRAVELER, OCCASIONAL_GUEST
     */
    public record PlayerStayProfile(
            String accountId,
            int monthsWindow,             // the lookback period used
            long stayCount,               // total roomres (active + cancelled)
            long cancelledCount,
            double avgStayTotal,          // avg roomres.total per stay
            double avgNights,             // avg length of stay in nights
            double avgLeadDays,           // avg booking-to-arrival lead time in days
            double totalRevenue,          // sum of all roomres.total (non-cancelled)
            long totalNights,             // from dayres
            long complimentaryNights,     // from dayres
            double avgNightlyRate,        // from dayres
            long addonBookings,           // total addonres rows
            double addonSpend,            // total spend on addons
            double addonSpendRatio,       // addonSpend / totalRevenue * 100
            long upsellCount,             // addons that were isUpSellRes=1
            double upsellRate,            // upsellCount / addonBookings * 100
            List<AddonFrequency> topAddons, // top 5 most-booked addons
            String personaLabel,          // computed classification
            String personaRationale       // one-sentence explanation of the label
    ) {}
}
