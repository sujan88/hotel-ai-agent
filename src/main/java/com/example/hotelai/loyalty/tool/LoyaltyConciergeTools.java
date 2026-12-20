package com.example.hotelai.loyalty.tool;

import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.example.hotelai.loyalty.service.BookingSessionStore;
import com.example.hotelai.loyalty.service.BookingConfirmationService;
import com.example.hotelai.loyalty.service.LoyaltyEnvSelector;
import com.example.hotelai.loyalty.service.LoyaltyGateway;
import com.example.hotelai.loyalty.service.LoyaltyTokenSession;
import com.example.hotelai.payment.PaymentMethod;
import com.example.hotelai.payment.PaymentMethodStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * AI tool surface for the Loyalty Concierge — enforces the CRS API contract.
 *
 * callerId is a server-scoped conversation reference. Property selection comes from
 * request context, never model arguments. Property/player entitlements must be enforced
 * by the hosting application. The playerTokenId is managed in
 * {@link LoyaltyTokenSession}, implementing these rules:
 *
 *   1. getPlayerInfo (findPlayer): callerId + propertyCodes required, playerTokenId
 *      optional. First call has no token; the returned token is stored in session.
 *      Later calls reuse the stored token.
 *   2. getOfferInfo (listOffers): requires callerId + playerTokenId + propertyCodes,
 *      and may run only AFTER getPlayerInfo. If no token is in session yet, this
 *      layer calls getPlayerInfo first to establish it (self-heal), so the ordering
 *      rule can never be violated.
 *
 * SECURITY: identity comes from the request, not the model — never from the LLM.
 */
@Component
public class LoyaltyConciergeTools {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyConciergeTools.class);

    private final LoyaltyGateway      gateway;
    private final LoyaltyTokenSession session;
    private final LoyaltyEnvSelector  envSelector;
    private final BookingSessionStore bookingStore;
    private final BookingConfirmationService confirmations;
    private final PaymentMethodStore paymentMethods;

    public LoyaltyConciergeTools(LoyaltyGateway gateway,
                                 LoyaltyTokenSession session,
                                 LoyaltyEnvSelector envSelector,
                                 BookingSessionStore bookingStore, BookingConfirmationService confirmations,
                                 PaymentMethodStore paymentMethods) {
        this.paymentMethods = paymentMethods;
        this.gateway     = gateway;
        this.session     = session;
        this.envSelector = envSelector;
        this.bookingStore = bookingStore;
        this.confirmations = confirmations;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "searchPlayers",
            description = "Find a LOYALTY PLAYER ACCOUNT (profile/tier/offers) by name, email, or date of birth " +
                    "when the account id is unknown. Use ONLY when the user wants loyalty account info for a person " +
                    "and the accountId is not yet known. Examples: 'find loyalty member Ava Reynolds', " +
                    "'look up player John Smith'. " +
                    "DO NOT use this to search for reservations or bookings — use lookupReservations for that. " +
                    "Returns matching loyalty profiles with accountId (no session token). Provide at least one " +
                    "of firstName/lastName/email/dateOfBirth.")
    public List<PlayerSummary> searchPlayers(
            @ToolParam(description = "First name (optional)") String firstName,
            @ToolParam(description = "Last name (optional)") String lastName,
            @ToolParam(description = "Email (optional)") String email,
            @ToolParam(description = "Date of birth YYYY-MM-DD (optional)") String dateOfBirth,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        List<PlayerSummary> matches = gateway.searchPlayers(firstName, lastName, email, dateOfBirth, props);
        // Remember the candidate accountIds so a confirmed single match resolves even
        // if the model doesn't echo the accountId back into findPlayer.
        session.putSearchResults(callerId, matches.stream().map(PlayerSummary::accountId).toList());
        return matches;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "getPlayerProfile",
            description = "Load a player's FULL loyalty profile BY ACCOUNT ID (known, or the accountId selected " +
                    "from a searchPlayers result) and establish the session token. Do NOT use this to look up a " +
                    "player by name — use searchPlayers for name/email/DOB lookups. Pass accountId; leave null only " +
                    "if the request already carries a known account id. Call before any offer/availability tool.")
    public PlayerInfo findPlayer(
            @ToolParam(description = "Loyalty account id if known/selected; null to reuse a player already loaded in this conversation") String accountId,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");

        // Resolve which accountId to look up.
        // Rule: an explicitly passed accountId (user just selected a player) ALWAYS wins
        // and replaces the old session state so the new player's profile is stored.
        // Fall back to cached session only when accountId is null/blank (same player, no change).
        String acct;
        boolean switchingPlayer = accountId != null && !accountId.isBlank()
                && !accountId.equals(session.getAccountId(callerId));

        if (switchingPlayer) {
            // Caller is looking up a different player — clear ALL old state for this callerId
            // so the previous player's token, email, and profile don't bleed through.
            session.clearAll(callerId);
            bookingStore.clear(callerId);
            acct = accountId;
        } else if (accountId != null && !accountId.isBlank()) {
            // Same player explicitly re-confirmed — use the passed id directly.
            acct = accountId;
        } else if (session.getAccountId(callerId) != null) {
            // No accountId passed — reuse existing session (same player, ongoing conversation).
            acct = session.getAccountId(callerId);
        } else if (session.getSingleSearchAccountId(callerId) != null) {
            acct = session.getSingleSearchAccountId(callerId);
        } else {
            return null; // A server-scoped conversation reference is not a player accountId.
        }

        // Reuse the session token only when NOT switching players (already cleared above).
        String token = session.getToken(callerId);
        PlayerInfo info = gateway.getPlayerInfo(acct, props, token).orElse(null);
        if (info != null) {
            // Always overwrite — keyed by callerId so one callerId = one active profile.
            session.put(callerId, info.accountId(), info.playerTokenId());
            session.putPlayerInfo(callerId, info);
            if (info.email() != null && !info.email().isBlank()) {
                session.putEmail(callerId, info.email());
                BookingSessionStore.BookingSession bs = bookingStore.get(callerId);
                if (bs != null) bs.primaryEmail = info.email();
            }
        }
        return info;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "listOffers",
            description = "STEP 2 — list the player's offers with status. Uses the session playerTokenId " +
                    "(established by findPlayer) plus callerId and propertyCodes from the request.")
    public List<OfferDetail> listOffers(ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        String token = requireToken(callerId, props);
        return gateway.getOfferInfo(resolveAccountId(callerId), token, props);
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "checkEligibility",
            description = "Deterministically check whether the player can redeem an offer. " +
                    "Returns eligibility + reason code.")
    public EligibilityResult checkEligibility(
            @ToolParam(description = "Offer code, e.g. DEMO1AXX") String offerCode,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        String token = requireToken(callerId, props);
        return gateway.checkEligibility(resolveAccountId(callerId), token, props, offerCode);
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "getOfferRatePlans",
            description = "Get the rate plans attached to the player's offers for the property — which rate plan(s), " +
                    "pricing and details each offer code maps to. Use when the user asks about offers' rate plans " +
                    "or which rate plans an offer is tied to. Uses the session playerTokenId.")
    public OfferRatePlansResult getOfferRatePlans(ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        String token = requireToken(callerId, props);
        OfferRatePlansResult result = gateway.getOfferRatePlans(token, props);

        // Refresh the token and retry once on a sign-in/session timeout.
        String msg = result.message() == null ? "" : result.message().toLowerCase();
        if (!result.success() && (msg.contains("time out") || msg.contains("timeout") || msg.contains("expired"))) {
            log.info("Offer rate-plans: session timed out — refreshing token and retrying once.");
            session.clear(callerId);
            token = requireToken(callerId, props);
            result = gateway.getOfferRatePlans(token, props);
        }
        return result;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "checkAvailability",
            description = "Check room availability for a chosen offer and date range. Call only after the user " +
                    "has selected an offer code and given arrival date + number of nights (compute departureDate = " +
                    "arrival + nights) and guest counts. Uses the session playerTokenId.")
    public AvailabilityResult checkAvailability(
            @ToolParam(description = "Offer code the user selected, e.g. DEMO1AXX") String offerCode,
            @ToolParam(description = "Arrival date YYYY-MM-DD") String arrivalDate,
            @ToolParam(description = "Departure date YYYY-MM-DD (arrival + nights)") String departureDate,
            @ToolParam(description = "Number of adults") Integer numberOfAdults,
            @ToolParam(description = "Number of children") Integer numberOfChildren,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        int adults = numberOfAdults == null ? 1 : numberOfAdults;   // default 1 adult
        int children = numberOfChildren == null ? 0 : numberOfChildren;
        String arr = defaultArrival(arrivalDate);                   // default tomorrow
        String dep = defaultDeparture(arr, departureDate);          // default 1 night

        String token = requireToken(callerId, props);
        String acct = resolveAccountId(callerId);
        AvailabilityResult result = gateway.checkAvailability(
                acct, token, props, offerCode, arr, dep, adults, children);

        // Auto-refresh on expired loyalty session (status_code 1010), then retry once.
        if (!result.success() && result.message() != null
                && result.message().toLowerCase().contains("expired")) {
            log.info("Loyalty session expired — refreshing token and retrying availability once.");
            session.clear(callerId);
            token = requireToken(callerId, props);
            result = gateway.checkAvailability(
                    resolveAccountId(callerId), token, props, offerCode, arr, dep, adults, children);
        }

        // Anchor the booking session with these search params.
        // Use result.propertyCode() — the single property the API resolved to.
        if (result.success()) {
            bookingStore.startOrRefresh(callerId, result.propertyCode(), offerCode,
                    arr, dep, adults, children);
        }

        // Cache nightly rates server-side so getTaxAndPolicyDetails never relies on the LLM
        // to re-supply them. Rates are already resolved: discountedNightlyRate ?? nightlyRate.
        cacheAvailabilityRates(callerId, result);

        return result;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "getTaxAndPolicyDetails",
            description = "Get tax breakdown, deposit requirements, and cancellation policy for a selected room. " +
                    "Call AFTER checkAvailability when the user picks a specific room and rate plan. " +
                    "roomCode: the SHORT CODE from AvailableRoomSummary.roomCode (e.g. 'CTK', 'STD-KNG') — " +
                    "NEVER the room display name (e.g. 'Casino Tower King'). " +
                    "ratePlanCode: the SHORT CODE from RatePlanSummary.ratePlanCode (e.g. 'BAR', 'LOYALTY') — " +
                    "NEVER the rate plan display name (e.g. 'Best Available Rate'). " +
                    "The user selects rooms by name; you must resolve that name to the roomCode from the " +
                    "availability result before calling this tool. " +
                    "offerCode: pass RatePlanSummary.offerCode if it is set (offer-matched rooms from matchedRooms). " +
                    "Pass null if the user selected an alternative room (rate plan has no offerCode). " +
                    "playerTokenId is pulled from session automatically — do not ask the user for it. " +
                    "The user may change their room selection multiple times; call this tool every time they pick a new room.")
    public TaxAndPolicyResult getTaxAndPolicyDetails(
            @ToolParam(description = "Room code the user selected, e.g. CTK or STD-KNG") String roomCode,
            @ToolParam(description = "Rate plan code the user selected, e.g. BAR or LOYALTY") String ratePlanCode,
            @ToolParam(description = "Arrival date YYYY-MM-DD") String arrivalDate,
            @ToolParam(description = "Departure date YYYY-MM-DD") String departureDate,
            @ToolParam(description = "Number of adults") Integer numberOfAdults,
            @ToolParam(description = "The offerCode from RatePlanSummary if the selected rate plan is offer-matched; null for public/alternative rates")
                    String offerCode,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String props    = ctx(toolContext, "propertyCodes");
        String callerId = ctx(toolContext, "callerId");
        String token    = session.getToken(callerId);   // may be blank for public-rate flows
        int adults = numberOfAdults == null ? 1 : numberOfAdults;
        // LLM tool-calls sometimes send the literal string "null"; treat as absent
        if ("null".equalsIgnoreCase(offerCode)) {
            offerCode = null;
        }
        // Nightly rates are looked up from the server-side cache (populated by checkAvailability)
        // so the LLM never re-supplies them — avoids the LLM using raw nightlyRate instead of
        // the resolved discountedNightlyRate ?? nightlyRate value.
        List<TaxNightlyRate> nightlyRates = bookingStore.getCachedNightlyRates(callerId, roomCode, ratePlanCode);
        log.info("getTaxAndPolicyDetails room={} ratePlan={} offerCode={} props={} nights={}",
                roomCode, ratePlanCode, offerCode, props, nightlyRates != null ? nightlyRates.size() : 0);

        BookingSessionStore.BookingSession quoted = bookingStore.get(callerId);
        if (quoted == null || nightlyRates == null || nightlyRates.isEmpty()
                || !java.util.Objects.equals(quoted.arrivalDate, arrivalDate)
                || !java.util.Objects.equals(quoted.departureDate, departureDate)
                || quoted.numberOfAdults != adults) {
            throw new IllegalArgumentException("Run availability for these dates, guests, room and rate before retrieving policies");
        }
        offerCode = quoted.offerCache.get(roomCode + ":" + ratePlanCode); // The model cannot substitute another offer.
        String quoteRevision = quoted.revision;
        TaxAndPolicyResult result = gateway.getTaxAndPolicyDetails(
                quoted.propertyCode, arrivalDate, departureDate, adults, nightlyRates, ratePlanCode, roomCode, token, offerCode);

        // Update the booking session with the selected room, rate plan, offerCode, and tax/policy result.
        if (result.success()) {
            synchronized (bookingStore) {
                if (bookingStore.get(callerId) != quoted || !java.util.Objects.equals(quoted.revision, quoteRevision))
                    throw new IllegalStateException("Availability changed while retrieving policies; retry selection");
                BookingSessionStore.BookingSession bs =
                        bookingStore.selectRoom(callerId, roomCode, ratePlanCode, offerCode, nightlyRates, result);
                // Carry the email from LoyaltyTokenSession into the booking session if not already set.
                if (bs.primaryEmail == null) {
                    bs.primaryEmail = session.getEmail(callerId);
                }
            }
        }
        return result;
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "checkPublicAvailability",
            description = "Check PUBLIC room availability (standard rates, NO loyalty offer or session). " +
                    "Use it when the user asks for public, standard or non-loyalty rates or availability, " +
                    "or when a loyalty checkAvailability returned no rooms or an expired session AND the " +
                    "user agreed to see public rates. Arrival date and departure date (arrival + nights) " +
                    "are required: ask the user if either is missing, never guess. " +
                    "Does not use the playerTokenId or an offer code.")
    public AvailabilityResult checkPublicAvailability(
            @ToolParam(description = "Arrival date YYYY-MM-DD") String arrivalDate,
            @ToolParam(description = "Departure date YYYY-MM-DD") String departureDate,
            @ToolParam(description = "Number of adults") Integer numberOfAdults,
            @ToolParam(description = "Number of children") Integer numberOfChildren,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        int adults = numberOfAdults == null ? 1 : numberOfAdults;   // default 1 adult
        int children = numberOfChildren == null ? 0 : numberOfChildren;
        String problem = validateStay(arrivalDate, departureDate, adults, children, java.time.LocalDate.now());
        if (problem != null) {
            return new AvailabilityResult(false, "INPUT_REQUIRED: " + problem, props,
                    null, arrivalDate, departureDate, false, List.of(), List.of());
        }
        AvailabilityResult result = gateway.checkPublicAvailability(props, arrivalDate, departureDate, adults, children);
        // A failed search must not replace the quote the user is already working with.
        if (result.success()) {
            bookingStore.startOrRefresh(callerId, result.propertyCode(), null, arrivalDate, departureDate, adults, children);
            cacheAvailabilityRates(callerId, result);
        }
        return result;
    }

    static final int MAX_NIGHTS = 30;
    static final int MAX_GUESTS = 10;

    /** Returns a message for the model to relay when the stay cannot be searched, or null when it is valid. */
    public static String validateStay(String arrival, String departure, int adults, int children, java.time.LocalDate today) {
        if (arrival == null || arrival.isBlank() || departure == null || departure.isBlank()) {
            return "Ask the user for the arrival date and the number of nights (or departure date).";
        }
        java.time.LocalDate arr, dep;
        try {
            arr = java.time.LocalDate.parse(arrival.trim());
            dep = java.time.LocalDate.parse(departure.trim());
        } catch (java.time.format.DateTimeParseException e) {
            return "Dates must be YYYY-MM-DD. Ask the user to restate the dates.";
        }
        if (arr.isBefore(today)) return "The arrival date is in the past. Ask the user for a future date.";
        if (!dep.isAfter(arr)) return "The departure date must be after the arrival date. Ask the user to confirm the dates.";
        if (java.time.temporal.ChronoUnit.DAYS.between(arr, dep) > MAX_NIGHTS) {
            return "Stays are limited to " + MAX_NIGHTS + " nights per search. Ask the user for a shorter stay.";
        }
        if (adults < 1 || adults > MAX_GUESTS || children < 0 || children > MAX_GUESTS) {
            return "Guest counts must be 1 to " + MAX_GUESTS + " adults and 0 to " + MAX_GUESTS + " children. Ask the user to confirm.";
        }
        return null;
    }
    @ToolRisk(ToolRiskLevel.WRITE)
    @Tool(name = "prepareReservation", description = "Prepare a booking draft for review after availability and tax/policy selection. " +
            "Auto-fills guest fields from the player profile. Does not create a reservation. " +
            "The payment method comes from the card the user added with the page's Add payment method button; " +
            "never ask for card details in chat. " +
            "The user must click the application's Confirm booking button; a chat yes does not authorize execution.")
    public BookingConfirmationService.Prepared prepareReservation(
            @ToolParam(description = "Guest info; missing fields are filled from the stored profile") ReservationGuestInfo guestInfo,
            @ToolParam(description = "Guest email, or null to use the stored profile") String primaryEmail,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");

        BookingSessionStore.BookingSession bs = bookingStore.get(callerId);
        if (bs == null) {
            return new BookingConfirmationService.Prepared(false,
                    "BOOKING_FLOW_INCOMPLETE: No availability search has been run for this caller. " +
                    "Guide the user: ask which offer and dates they want, then call checkAvailability, " +
                    "then getTaxAndPolicyDetails, then confirm with the user before preparing a booking.", null);
        }
        if (!bs.hasRoomSelection()) {
            return new BookingConfirmationService.Prepared(false,
                    "BOOKING_FLOW_INCOMPLETE: Availability was checked but no room/rate has been selected yet. " +
                    "Ask the user to choose a room from the availability results, then call getTaxAndPolicyDetails " +
                    "for that room before preparing a booking.", null);
        }

        // Resolve email: @ToolParam > session email > booking session email
        String email = primaryEmail;
        if (email == null || email.isBlank()) {
            email = session.getEmail(callerId);
        }
        if (email == null || email.isBlank()) {
            email = bs.primaryEmail;
        }
        if (email == null || email.isBlank()) {
            return new BookingConfirmationService.Prepared(false,
                    "Email address is required for the reservation. Please provide the guest's email.", null);
        }

        // Merge LLM-provided guestInfo with the stored player profile.
        // Any blank field in guestInfo is filled from the profile so the user
        // only has to supply fields that weren't on file.
        ReservationGuestInfo resolved = mergeGuestInfo(guestInfo, session.getPlayerInfo(callerId));

        // Validate required guest fields after merge. Return a descriptive error so the
        // LLM knows exactly which fields to collect from the user before retrying.
        java.util.List<String> missing = new java.util.ArrayList<>();
        if (isBlank(resolved.firstName()))    missing.add("firstName");
        if (isBlank(resolved.lastName()))     missing.add("lastName");
        if (isBlank(resolved.country()))      missing.add("country (2-letter ISO code, e.g. US)");
        if (isBlank(resolved.state()))        missing.add("state (2-letter code, e.g. NV)");
        if (isBlank(resolved.addressLine1())) missing.add("addressLine1");
        if (!missing.isEmpty()) {
            return new BookingConfirmationService.Prepared(false,
                    "The following required guest fields are missing and could not be found in the player profile. " +
                    "Please collect them from the user and retry: " + String.join(", ", missing), null);
        }

        // Payment comes from the page's payment form, never from the model or the chat.
        PaymentMethod payment = paymentMethods.get(callerId).orElse(null);
        if (payment == null) {
            return new BookingConfirmationService.Prepared(false,
                    "PAYMENT_METHOD_REQUIRED: No payment method has been added yet. Tell the user to click the "
                    + "Add payment method button below the chat and then say they are done. "
                    + "Do not ask for card details in chat.", null);
        }
        ReservationBillingDetails billing = new ReservationBillingDetails(
                payment.last4(), payment.token(), payment.expMonth(), payment.expYear());
        return confirmations.prepare(callerId, ctx(toolContext, "env"), resolved, billing, email);
    }

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "lookupReservations",
            description = "Search for reservations by confirmation code, guest name/email, or date ranges. " +
                    "Use when the caller asks 'look up my reservation', 'find my booking', 'check my booking', " +
                    "'what reservations do I have', 'find bookings checking in next week', " +
                    "'show reservations arriving in July', 'what bookings check out in August'. " +
                    "Supports: confirmationCode, firstName+lastName, email, " +
                    "check-in date range (arrivalStartDate/arrivalEndDate), " +
                    "check-out date range (departureStartDate/departureEndDate). " +
                    "At least one search param must be provided. All dates are yyyy-MM-dd. " +
                    "Does NOT require a loyalty session token.")
    public ReservationLookupResult lookupReservations(
            @ToolParam(description = "Confirmation code (e.g. 'ABC12345') — use if the caller provides it") String confirmationCode,
            @ToolParam(description = "Guest first name — use for name-based searches") String firstName,
            @ToolParam(description = "Guest last name — use for name-based searches") String lastName,
            @ToolParam(description = "Guest email — optional additional filter") String email,
            @ToolParam(description = "Check-in date range start yyyy-MM-dd — use when user asks about arrivals from a date") String arrivalStartDate,
            @ToolParam(description = "Check-in date range end yyyy-MM-dd — use together with arrivalStartDate for a range; for a single day set both to the same date") String arrivalEndDate,
            @ToolParam(description = "Check-out date range start yyyy-MM-dd — use when user asks about departures from a date") String departureStartDate,
            @ToolParam(description = "Check-out date range end yyyy-MM-dd — use together with departureStartDate for a range; for a single day set both to the same date") String departureEndDate,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String props = ctx(toolContext, "propertyCodes");
        log.info("lookupReservations tool confCode={} name={}/{} email={} arrival={}/{} departure={}/{} props={}",
                confirmationCode, firstName, lastName, email,
                arrivalStartDate, arrivalEndDate, departureStartDate, departureEndDate, props);
        return gateway.lookupReservations(props, confirmationCode, firstName, lastName, email,
                arrivalStartDate, arrivalEndDate, departureStartDate, departureEndDate);
    }

    // full reservation detail via /demo/reservations/{roomResId}.json
    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getReservationDetail",
            description = "Fetch full details for a single reservation. Call this when the user selects " +
                    "a specific reservation from a prior lookupReservations list — e.g. 'show me #1', " +
                    "'open that booking', 'tell me more about reservation 47488', 'get details for the first one'. " +
                    "IMPORTANT: each item in the lookupReservations array has its own reservationId — use " +
                    "the reservationId of the item the user picked (by index or name), NOT the confirmationCode. " +
                    "Returns room type, rate plan, offer, guest info, address, tier, and loyalty points. " +
                    "Does NOT require a loyalty session token.")
    public ReservationDetailResult getReservationDetail(
            @ToolParam(description = "The reservationId field from the selected ReservationSummary item " +
                    "(e.g. '47488'). Each lookup result has its own reservationId — pick the one for the " +
                    "item the user chose (by number or name). This is the roomResId passed to the API. " +
                    "Do NOT use the confirmationCode here.") String roomResId,
            ToolContext toolContext) {
        applyEnv(toolContext);
        String props = ctx(toolContext, "propertyCodes");
        log.info("getReservationDetail tool roomResId={} props={}", roomResId, props);
        return gateway.getReservationDetail(roomResId, props);
    }

    /**
     * Merges LLM-provided guest info with the stored player profile.
     * Non-blank fields in {@code provided} take precedence; blank fields fall back to
     * the corresponding address field in {@code profile}.
     */
    private static ReservationGuestInfo mergeGuestInfo(ReservationGuestInfo provided, PlayerInfo profile) {
        if (profile == null) return provided != null ? provided : new ReservationGuestInfo("", "", "", "", "", "", "", "");
        String firstName    = notBlank(provided, ReservationGuestInfo::firstName)    ? provided.firstName()    : profile.firstName();
        String lastName     = notBlank(provided, ReservationGuestInfo::lastName)     ? provided.lastName()     : profile.lastName();
        String country      = notBlank(provided, ReservationGuestInfo::country)      ? provided.country()      : profile.country();
        String state        = notBlank(provided, ReservationGuestInfo::state)        ? provided.state()        : profile.state();
        String zipCode      = notBlank(provided, ReservationGuestInfo::zipCode)      ? provided.zipCode()      : profile.zipCode();
        String phoneNumber  = notBlank(provided, ReservationGuestInfo::phoneNumber)  ? provided.phoneNumber()  : profile.phoneNumber();
        String addressLine1 = notBlank(provided, ReservationGuestInfo::addressLine1) ? provided.addressLine1() : profile.addressLine1();
        String addressLine2 = notBlank(provided, ReservationGuestInfo::addressLine2) ? provided.addressLine2() : profile.addressLine2();
        return new ReservationGuestInfo(firstName, lastName, country, state, zipCode, phoneNumber, addressLine1, addressLine2);
    }

    private static boolean notBlank(ReservationGuestInfo g, java.util.function.Function<ReservationGuestInfo, String> fn) {
        if (g == null) return false;
        String v = fn.apply(g);
        return v != null && !v.isBlank();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * Returns the session playerTokenId, establishing it via getPlayerInfo if it
     * isn't set yet. This enforces "getOfferInfo only after getPlayerInfo".
     */
    private String requireToken(String callerId, String props) {
        String token = session.getToken(callerId);
        if (token == null || token.isBlank()) {
            PlayerInfo info = gateway.getPlayerInfo(resolveAccountId(callerId), props, null).orElse(null);
            if (info != null) {
                session.put(callerId, info.accountId(), info.playerTokenId());
                token = info.playerTokenId();
            }
        }
        return token;
    }

    /**
     * The accountId resolved for this conversation: the one from getPlayerInfo, else
     * the single match from the last search, else the caller label as a last resort.
     */
    private String resolveAccountId(String callerId) {
        String acct = session.getAccountId(callerId);
        if (acct != null && !acct.isBlank()) {
            return acct;
        }
        String single = session.getSingleSearchAccountId(callerId);
        return single != null ? single : callerId;
    }

    /**
     * Re-apply the loyalty API env on the current (tool execution) thread.
     * The ThreadLocal set in the controller does NOT propagate across Reactor
     * worker threads — reading env from ToolContext is the reliable path.
     */
    private void applyEnv(ToolContext toolContext) {
        String env = ctx(toolContext, "env");
        if (env != null) envSelector.set(env);
    }

    private String ctx(ToolContext toolContext, String key) {
        Object v = toolContext.getContext().get(key);
        return v == null ? null : v.toString();
    }

    /**
     * Converts all rooms in an AvailabilityResult into TaxNightlyRate entries and
     * stores them in the booking session cache keyed by "roomCode:ratePlanCode".
     * NightlyRateSummary.rate already holds the resolved value
     * (discountedNightlyRate ?? nightlyRate) from CrsLoyaltyQaClient.parseRooms().
     */
    private void cacheAvailabilityRates(String callerId, AvailabilityResult result) {
        if (result == null || !result.success()) return;
        java.util.stream.Stream.concat(
                result.matchedRooms()      != null ? result.matchedRooms().stream()      : java.util.stream.Stream.empty(),
                result.alternativeRooms()  != null ? result.alternativeRooms().stream()  : java.util.stream.Stream.empty()
        ).forEach(room -> room.ratePlans().forEach(rp -> {
            List<TaxNightlyRate> taxRates = rp.nightlyRates().stream()
                    .map(nr -> new TaxNightlyRate(nr.date(), nr.rate(), nr.isComplimentary()))
                    .toList();
            bookingStore.cacheNightlyRates(callerId, room.roomCode(), rp.ratePlanCode(), taxRates);
            bookingStore.cacheRateMetadata(callerId, room.roomCode(), rp.ratePlanCode(), rp.currency(), rp.offerCode());
        }));
    }

    /** Default arrival = tomorrow (today + 1) when not supplied. */
    private String defaultArrival(String arrivalDate) {
        return (arrivalDate != null && !arrivalDate.isBlank())
                ? arrivalDate : java.time.LocalDate.now().plusDays(1).toString();
    }

    /** Default departure = arrival + 1 night when not supplied. */
    private String defaultDeparture(String arrival, String departureDate) {
        if (departureDate != null && !departureDate.isBlank()) {
            return departureDate;
        }
        try {
            return java.time.LocalDate.parse(arrival).plusDays(1).toString();
        } catch (Exception e) {
            return java.time.LocalDate.now().plusDays(2).toString();
        }
    }
}
