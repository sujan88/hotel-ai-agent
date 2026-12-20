package com.example.hotelai.playerdata.tool;
import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.AddonBooking;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.AddonFrequency;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.StayNightProfile;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.PlayerStayProfile;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.PropertyStayBreakdown;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.PropertyAddonFrequency;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.CompNightRecord;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.CompNightSummary;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.PropertyCompSetting;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.LoyaltyOfferRedemption;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.RoomResExtensionDetail;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.BookingHistoryRecord;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.PlayerFullAnalysis;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import com.example.hotelai.playerdata.repository.PlayerDataPlayerRepository;
import com.example.hotelai.playerdata.repository.PlayerDataRoomResRepository;
import com.example.hotelai.playerdata.repository.PlayerDataCompRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Spring AI tools that expose PlayerData MySQL player-preference data to the LLM.
 *
 * All reads are SELECT-only against hotel_demo.
 * PII (name, email) is masked before being returned to the LLM.
 *
 * Wire into a ChatClient via .defaultTools(playerPreferenceTools).
 */
@Component
public class PlayerPreferenceTools {

    private static final Logger log = LoggerFactory.getLogger(PlayerPreferenceTools.class);

    private final PlayerDataPlayerRepository playerRepo;
    private final PlayerDataRoomResRepository roomResRepo;
    private final PlayerDataCompRepository compRepo;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public PlayerPreferenceTools(PlayerDataPlayerRepository playerRepo,
                                 PlayerDataRoomResRepository roomResRepo,
                                 PlayerDataCompRepository compRepo,
                                 PlayerDataDbEnvSelector dbEnvSelector) {
        this.playerRepo = playerRepo;
        this.roomResRepo = roomResRepo;
        this.compRepo = compRepo;
        this.dbEnvSelector = dbEnvSelector;
    }

    /** Maximum number of months back any date-range query will look. */
    private static final int MAX_MONTHS_BACK = 12;

    /**
     * Cap monthsBack to MAX_MONTHS_BACK. Logs a warning if clamped.
     * Returns the capped value; callers can compare to original to detect capping.
     */
    private static int capMonths(int requested, String toolName) {
        if (requested > MAX_MONTHS_BACK) {
            log.warn("{}: monthsBack={} exceeds max {}; clamping", toolName, requested, MAX_MONTHS_BACK);
            return MAX_MONTHS_BACK;
        }
        return Math.max(1, requested);
    }

    /**
     * Re-apply the PlayerData DB env on the current (tool execution) thread.
     * ThreadLocal set in the controller does NOT propagate to Reactor worker threads.
     */
    private void applyDbEnv(ToolContext tc) {
        if (tc == null) return;
        Object v = tc.getContext().get("dbEnv");
        if (v != null) dbEnvSelector.set(v.toString());
    }

    // ── Property code resolution ─────────────────────────────────────────────
    // IMPORTANT: The UI "Property codes" field contains SHORT CODES like "DEMO1".
    // ALL database tools below require the NUMERIC propertyId (e.g. "33").
    // Always call resolvePropertyId first when you have a property code.

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "resolvePropertyId",
            description = "REQUIRED FIRST STEP: Resolve a short property code (like 'DEMO1', 'DEMO3') " +
                    "to the numeric propertyId used in ALL other database tools. " +
                    "The session context 'Property codes' field contains these short codes — they are NOT " +
                    "numeric propertyIds. Calling comp restriction, eligibility, or comp night tools " +
                    "with a property code instead of a numeric propertyId will return wrong results. " +
                    "Examples: 'DEMO1' → '33', 'DEMO3' → '20'. " +
                    "Always call this before: checkPlayerCompEligibility, getPlayerCompNightFullReport, " +
                    "getCompRestrictionRule, listPropertyCompRules, checkPropertyCompRestrictions, " +
                    "or any tool that accepts a propertyId parameter.")
    public Optional<PropertyInfo> resolvePropertyId(
            @ToolParam(description = "Short property code from the UI, e.g. 'DEMO1'") String propertyCode,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("resolvePropertyId propertyCode={}", propertyCode);
        return compRepo.getPropertyByCode(propertyCode);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "listProperties",
            description = "List all active properties with their numeric propertyId and short propertyCode. " +
                    "Use when the user asks 'what properties are available?', " +
                    "'what is the propertyId for DEMO1?', or to populate a property list.")
    public List<PropertyInfo> listProperties(ToolContext toolContext) {
        applyDbEnv(toolContext);
        log.info("listProperties");
        return compRepo.listProperties();
    }

    // ── Full preference profile ───────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerPreferences",
            description = "Load the full preference profile for a player from the PlayerData database " +
                    "using their guestAccountId (stored on reservation.guestAccountId). " +
                    "Returns room, bed, dining, and other preferences aggregated from recent reservations. " +
                    "Always call this before making personalised recommendations.")
    public PlayerPreferenceSummary getPlayerPreferences(
            @ToolParam(description = "Guest account ID (reservation.guestAccountId)") String accountId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getPlayerPreferences accountId={}", accountId);
        return playerRepo.getPreferenceSummary(accountId)
                .orElseGet(() -> {
                    log.warn("getPlayerPreferences: no record for accountId={}", accountId);
                    return null;
                });
    }

    // ── Example Total Rewards lookup ──────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerPreferencesByTrNumber",
            description = "Load the preference profile for a Example player using their " +
                    "Total Rewards number (tRNumber in guest_info). Use this when you have a TR number " +
                    "rather than a guestAccountId.")
    public PlayerPreferenceSummary getPlayerPreferencesByTrNumber(
            @ToolParam(description = "Example Total Rewards number") String trNumber,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getPlayerPreferencesByTrNumber trNumber={}", trNumber);
        return playerRepo.getPreferenceSummaryByTrNumber(trNumber)
                .orElseGet(() -> {
                    log.warn("getPlayerPreferencesByTrNumber: no record for trNumber={}", trNumber);
                    return null;
                });
    }

    // ── Category filter ───────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerPreferencesByCategory",
            description = "Return only preferences matching a specific category for a player. " +
                    "Common categories: BED_TYPE, ROOM, DINING, SMOKING, PILLOW, AMENITY. " +
                    "Category match is case-insensitive. Returns empty list when none found.")
    public List<GuestPrefAnswer> getPlayerPreferencesByCategory(
            @ToolParam(description = "Guest account ID") String accountId,
            @ToolParam(description = "Category to filter by, e.g. BED_TYPE, DINING, ROOM") String category,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getPlayerPreferencesByCategory accountId={} category={}", accountId, category);
        return playerRepo.getPreferencesByCategory(accountId, category);
    }

    // ── Recent reservations ───────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerRecentReservations",
            description = "Return the most recent reservations for a player — confirmation codes, " +
                    "property, date, smoking preference, and special requests. " +
                    "No preferences loaded; use getPlayerPreferences for that. " +
                    "Limit defaults to 5.")
    public List<ReservationSummary> getPlayerRecentReservations(
            @ToolParam(description = "Guest account ID") String accountId,
            @ToolParam(description = "Max reservations to return (1–20, default 5)") Integer limit,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int n = (limit == null || limit < 1 || limit > 20) ? 5 : limit;
        log.info("getPlayerRecentReservations accountId={} limit={}", accountId, n);
        return roomResRepo.getRecentReservations(accountId, n);
    }

    // ── Search ────────────────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "searchPlayersByName",
            description = "Search PlayerData for a player by first name, last name, or email " +
                    "when the accountId is unknown. Returns up to 20 lightweight matches with " +
                    "masked names and emails. Provide at least one search field. " +
                    "Follow up with getPlayerPreferences once the accountId is confirmed.")
    public List<PlayerSearchResult> searchPlayersByName(
            @ToolParam(description = "First name partial match (optional)") String firstName,
            @ToolParam(description = "Last name partial match (optional)") String lastName,
            @ToolParam(description = "Email exact match (optional)") String email,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("searchPlayersByName firstName={} lastName={} email=***", firstName, lastName);
        return playerRepo.searchPlayers(firstName, lastName, email);
    }

    // ── RoomRes count and list ────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getRoomResCount",
            description = "Count how many room reservations (roomRes rows) a player has made " +
                    "over the last N months, optionally filtered to one property. " +
                    "Use this to answer questions like: " +
                    "'how many reservations does account 1111 have over the last 12 months', " +
                    "'how many bookings at DEMO2 for player X since January'. " +
                    "Also returns cancelled count and total revenue for the window. " +
                    "Pass propertyId (e.g. 'DEMO2') to restrict to one property; omit for all properties.")
    public RoomResStats getRoomResCount(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            @ToolParam(description = "Property ID to filter by (e.g. 'DEMO2'). Omit or pass null for all properties.") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        boolean wasCapped = monthsBack > MAX_MONTHS_BACK;
        int months = capMonths(monthsBack, "getRoomResCount");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getRoomResCount accountId={} monthsBack={} since={} propertyId={}", accountId, months, since, propertyId);
        RoomResStats stats = roomResRepo.countRoomRes(accountId, since, propertyId);
        if (wasCapped && stats != null) {
            // rebuild with note so the LLM can inform the user
            stats = new RoomResStats(stats.accountId(), stats.count(), stats.since(),
                    stats.propertyId(), stats.cancelledCount(), stats.totalRevenue(),
                    "Data is limited to the last 12 months (max). You requested " + monthsBack + " months.");
        }
        return stats;
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getRoomResList",
            description = "List room reservations for a player over the last N months, " +
                    "most recent first. Returns confirmation code, property, arrival/departure dates, " +
                    "total, status, and smoking preference. Optionally filtered to one property. " +
                    "Use for detail questions like 'show me the bookings for account 1111 at DEMO2'. " +
                    "Defaults to 50 rows max.")
    public List<RoomResSummary> getRoomResList(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            @ToolParam(description = "Max rows to return (1–200, default 50)") Integer limit,
            @ToolParam(description = "Property ID to filter by (e.g. 'DEMO2'). Omit or pass null for all properties.") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getRoomResList");
        LocalDate since = LocalDate.now().minusMonths(months);
        int cap = (limit == null || limit < 1) ? 50 : limit;
        log.info("getRoomResList accountId={} monthsBack={} since={} limit={} propertyId={}", accountId, months, since, cap, propertyId);
        return roomResRepo.listRoomRes(accountId, since, cap, propertyId);
    }

    // ── Preference categories available for a property ────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPreferenceCategoriesForProperty",
            description = "Return the list of preference question categories configured for a property. " +
                    "Use this to know which categories are valid before calling getPlayerPreferencesByCategory.")
    public List<String> getPreferenceCategoriesForProperty(
            @ToolParam(description = "Property ID (e.g. 'DEMO1', '65')") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getPreferenceCategoriesForProperty propertyId={}", propertyId);
        return playerRepo.getPreferenceCategoriesForProperty(propertyId);
    }

    // ── Addon history ─────────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerAddonHistory",
            description = "Return the raw list of addon bookings (addonres rows) a player has made " +
                    "over the last N months. Shows each addon name, whether it was stay-level or day-level, " +
                    "quantity, total cost, and whether it was an upsell. " +
                    "Use for questions like: 'what addons has account 1111 ever booked?', " +
                    "'has this player booked the spa before?', 'show me their addon history'.")
    public List<AddonBooking> getPlayerAddonHistory(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerAddonHistory");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerAddonHistory accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getAddonHistory(accountId, since);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerAddonAffinity",
            description = "Return a ranked list of addons this player tends to book, with frequency and spend. " +
                    "Groups all addonres rows by addon name across the last N months and ranks by times booked. " +
                    "Use for questions like: 'what kinds of addons does this player prefer?', " +
                    "'which addon should I recommend to account 1111?', " +
                    "'what does this player usually add to their stay?'. " +
                    "Returns up to 20 addons ranked by booking frequency.")
    public List<AddonFrequency> getPlayerAddonAffinity(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerAddonAffinity");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerAddonAffinity accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getAddonFrequency(accountId, since);
    }

    // ── Night-level analysis ──────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerNightProfile",
            description = "Return night-level stay statistics for a player from dayres data. " +
                    "Shows total nights stayed, how many were complimentary (comped), " +
                    "average nightly rate, and the date range of stays. " +
                    "Use for questions like: 'how many comped nights does account 1111 have?', " +
                    "'what is the average nightly rate for this player?', " +
                    "'is this a high-comp guest?'.")
    public StayNightProfile getPlayerNightProfile(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerNightProfile");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerNightProfile accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getNightProfile(accountId, since);
    }

    // ── Full player persona ───────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerStayProfile",
            description = "Build a comprehensive player profile / persona from their full stay and addon history. " +
                    "Combines roomres (stay count, avg spend, length of stay, lead time), " +
                    "dayres (night count, complimentary nights, avg nightly rate), " +
                    "and addonres (addon bookings, addon spend ratio, upsell rate, top addons). " +
                    "Assigns a personaLabel: HIGH_VALUE_UPSELL_TARGET, ADDON_ENTHUSIAST, " +
                    "LOYALTY_COMPED_GUEST, UPSELL_RECEPTIVE, EXTENDED_STAY_GUEST, " +
                    "BUDGET_TRAVELER, LOYAL_REPEAT_GUEST, or OCCASIONAL_GUEST. " +
                    "Use for questions like: 'what kind of guest is account 1111?', " +
                    "'should I upsell this player?', 'give me a full profile of this guest', " +
                    "'is this player an addon enthusiast?'.")
    public PlayerStayProfile getPlayerStayProfile(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerStayProfile");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerStayProfile accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getPlayerStayProfile(accountId, since);
    }

    // ── Comp night analysis ───────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerCompNights",
            description = "Return individual complimentary night records for a player within a date range. " +
                    "Queries controlsegment_compnight by accountId and comp_night date. " +
                    "Only returns data for properties that have enableCompRestrictions=1 in loyalty_program_setting. " +
                    "Each record shows: comp date, control segment, status, property, whether it was cancelled, " +
                    "and whether it was blocked by a restriction rule. " +
                    "Use for questions like: " +
                    "'how many comp nights does account 1111 have between March 24 and March 26?', " +
                    "'show comp nights for this player in the last 2 weeks', " +
                    "'did this player use any comp nights this month?', " +
                    "'which comp nights were blocked by restriction rules?'.")
    public List<CompNightRecord> getPlayerCompNights(
            @ToolParam(description = "Guest account ID (controlsegment_compnight.accountId)") String accountId,
            @ToolParam(description = "Start date inclusive — ISO format YYYY-MM-DD, e.g. 2026-03-01") String startDate,
            @ToolParam(description = "End date inclusive — ISO format YYYY-MM-DD, e.g. 2026-03-31") String endDate,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        LocalDate start = LocalDate.parse(startDate);
        LocalDate end   = LocalDate.parse(endDate);
        log.info("getPlayerCompNights accountId={} {} → {}", accountId, start, end);
        return compRepo.getCompNightsByAccountId(accountId, start, end);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerCompNightSummary",
            description = "Return aggregate comp-night statistics for a player over the last N months. " +
                    "Shows total, active, cancelled, and restriction-blocked comp nights, " +
                    "plus which properties and control segments are involved. " +
                    "Use for questions like: " +
                    "'how many comp nights has this player used in the last 6 months?', " +
                    "'summarise this player's complimentary night history', " +
                    "'is this a high-comp guest?'.")
    public CompNightSummary getPlayerCompNightSummary(
            @ToolParam(description = "Guest account ID") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerCompNightSummary");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerCompNightSummary accountId={} monthsBack={}", accountId, months);
        return compRepo.getCompNightSummary(accountId, since);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getCompNightsByRoomRes",
            description = "Return all comp-night records for a specific roomResId. " +
                    "Use when you already know the roomResId and want to see its comp nights. " +
                    "Equivalent to: SELECT * FROM controlsegment_compnight WHERE roomResId=?")
    public List<CompNightRecord> getCompNightsByRoomRes(
            @ToolParam(description = "roomResId from roomres table") long roomResId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getCompNightsByRoomRes roomResId={}", roomResId);
        return compRepo.getCompNightsByRoomResId(roomResId);
    }

    // ── Property comp-restriction setting ─────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "checkPropertyCompRestrictions",
            description = "Check whether a property has comp restrictions enabled in loyalty_program_setting. " +
                    "enableCompRestrictions=true means the property tracks comp nights in controlsegment_compnight. " +
                    "Also returns: baseSegment (control-segment code), showCompAvailabilityOnCalendar, allowPointRedemption. " +
                    "Use before querying comp nights — if restrictions are disabled, no comp night data will exist. " +
                    "Use for questions like: " +
                    "'is DEMO1 set up for comp restrictions?', " +
                    "'does this property track comp nights?', " +
                    "'what is the base control segment for property 65?'.")
    public PropertyCompSetting checkPropertyCompRestrictions(
            @ToolParam(description = "Property ID — use the numeric propertyId (e.g. '65'), not the code") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("checkPropertyCompRestrictions propertyId={}", propertyId);
        return compRepo.getPropertyCompSetting(propertyId).orElse(null);
    }

    // ── Loyalty offer redemptions ─────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerLoyaltyOfferRedemptions",
            description = "Return loyalty offer redemption history for a player from roomres_loyalty_offer. " +
                    "Shows which offers have been applied to reservations, their redemption status, " +
                    "transaction IDs, date ranges, points redeemed, and cash value. " +
                    "offerStatus values: AVAILABLE, REDEEMED, VOIDED, EXPIRED. " +
                    "redeemedStatusCode: Y=success, N=failure, P=pending. " +
                    "Use for questions like: " +
                    "'what loyalty offers has this player redeemed?', " +
                    "'has account 1111 used offer DEMO1AXX?', " +
                    "'how many points has this player redeemed?', " +
                    "'show voided offers for this player'.")
    public List<LoyaltyOfferRedemption> getPlayerLoyaltyOfferRedemptions(
            @ToolParam(description = "Guest account ID (roomres_loyalty_offer.accountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerLoyaltyOfferRedemptions");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerLoyaltyOfferRedemptions accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getLoyaltyOfferRedemptions(accountId, since);
    }

    // ── RoomRes extension and history ─────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getRoomResExtension",
            description = "Return extension details for a specific roomResId from roomres_extension. " +
                    "Shows the offer name and description applied at booking time, frequent guest number, " +
                    "coupon code and discount applied, and whether it was a BRG or day-use booking. " +
                    "Use for questions like: " +
                    "'what offer was applied to reservation 4787?', " +
                    "'was this reservation a BRG booking?', " +
                    "'what coupon was used on this roomRes?'.")
    public RoomResExtensionDetail getRoomResExtension(
            @ToolParam(description = "roomResId from the roomres table") long roomResId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getRoomResExtension roomResId={}", roomResId);
        return roomResRepo.getRoomResExtension(roomResId).orElse(null);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getBookingHistory",
            description = "Return the property-transfer and modification audit trail for a roomResId " +
                    "from roomResBookingHistory. Each record shows old/new propertyId, " +
                    "old/new confirmationCode, status, who made the change, and when. " +
                    "Use for questions like: " +
                    "'was reservation 4787 ever moved to a different property?', " +
                    "'show the history of changes for this reservation', " +
                    "'why does this booking have a different confirmation code?'.")
    public List<BookingHistoryRecord> getBookingHistory(
            @ToolParam(description = "roomResId from the roomres table") long roomResId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getBookingHistory roomResId={}", roomResId);
        return roomResRepo.getBookingHistory(roomResId);
    }

    // ── Per-property breakdown ────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerStayBreakdownByProperty",
            description = "Break down a player's stay history by property — one row per property visited. " +
                    "Each row shows: property ID and name, number of stays, cancellations, total revenue, " +
                    "average stay value, average length of stay, total nights (from dayres), " +
                    "complimentary nights and percentage, average nightly rate, and total addon spend. " +
                    "Use for questions like: " +
                    "'which property does this player visit most?', " +
                    "'where does account 1111 spend the most money?', " +
                    "'break down this player's history by property', " +
                    "'how many stays does this player have at each casino?', " +
                    "'compare this player's behaviour across properties'.")
    public List<PropertyStayBreakdown> getPlayerStayBreakdownByProperty(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerStayBreakdownByProperty");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerStayBreakdownByProperty accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getStayBreakdownByProperty(accountId, since);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerAddonAffinityByProperty",
            description = "Show which addons a player books at each property — grouped by property then addon name. " +
                    "Useful for cross-property comparison: e.g. does this guest prefer spa at DEMO1 or DEMO2? " +
                    "Use for questions like: " +
                    "'what addons does this player book at each property?', " +
                    "'which property does account 1111 spend the most on dining addons?', " +
                    "'show addon preferences broken down by property'.")
    public List<PropertyAddonFrequency> getPlayerAddonAffinityByProperty(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerAddonAffinityByProperty");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("getPlayerAddonAffinityByProperty accountId={} monthsBack={}", accountId, months);
        return roomResRepo.getAddonFrequencyByProperty(accountId, since);
    }

    // ── Upsell targeting ──────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "findAddonBuyers",
            description = "Find a list of player accountIds who have previously booked a specific addon " +
                    "over the last N months. Use for targeted upsell campaigns: " +
                    "'which players have booked the spa before?', " +
                    "'find me guests who have ordered breakfast in the last 6 months', " +
                    "'who bought the airport transfer addon?'. " +
                    "Addon name match is partial and case-insensitive. Returns up to 100 accountIds.")
    public List<String> findAddonBuyers(
            @ToolParam(description = "Partial addon name to search for, e.g. 'spa', 'breakfast', 'transfer'") String addonName,
            @ToolParam(description = "How many months back to look (max 12). Values above 12 are capped to 12.") int monthsBack,
            @ToolParam(description = "Max results to return (1–100, default 50)") Integer limit,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "findAddonBuyers");
        LocalDate since = LocalDate.now().minusMonths(months);
        int cap = (limit == null || limit < 1) ? 50 : limit;
        log.info("findAddonBuyers addonName={} monthsBack={} limit={}", addonName, months, cap);
        return roomResRepo.findAddonBuyers(addonName, since, cap);
    }

    // ── Comp night full report ────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getPlayerCompNightFullReport",
            description = "Get a combined comp-night report: historical usage summary PLUS " +
                    "the segment's restriction-rule limits PLUS used/remaining for a target week and month. " +
                    "Use this whenever the user provides a segmentId, e.g.: " +
                    "'summarise comp nights for this player, their segmentId is 4', " +
                    "'how many comp nights does player 1111 have left this month?', " +
                    "'how many more comp nights can this player book for next week?', " +
                    "'show comp usage and limits for segment 4 at DEMO1'. " +
                    "IMPORTANT — targetDate controls which week/month window is checked: " +
                    "  • 'this week'  → pass today's date as targetDate " +
                    "  • 'next week'  → pass any date in next week, e.g. next Monday " +
                    "  • 'last week'  → pass any date from last week " +
                    "  • 'next month' → pass any date in next month " +
                    "Accepts property code (e.g. 'DEMO1') OR numeric propertyId — resolves automatically. " +
                    "Note: countNoShow is stored in the rule but not enforced by the availability engine.")
    public CompNightFullReport getPlayerCompNightFullReport(
            @ToolParam(description = "Player loyalty account ID") String accountId,
            @ToolParam(description = "Segment ID from getPlayerInfo API response") long segmentId,
            @ToolParam(description = "Property code (e.g. 'DEMO1') or numeric propertyId — both accepted") String propertyId,
            @ToolParam(description = "How many months back for the history summary (max 12). Values above 12 are capped to 12.") int monthsBack,
            @ToolParam(description = "Reference date for week/month windows (YYYY-MM-DD). " +
                    "Use today for 'this week/month', next Monday for 'next week', etc. " +
                    "Leave null to default to today.") String targetDate,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "getPlayerCompNightFullReport");
        LocalDate target = (targetDate != null && !targetDate.isBlank())
                ? LocalDate.parse(targetDate) : null;
        log.info("getPlayerCompNightFullReport accountId={} segmentId={} propertyId={} monthsBack={} targetDate={}",
                accountId, segmentId, propertyId, months, target);
        return compRepo.getPlayerCompNightFullReport(accountId, segmentId, propertyId, months, target);
    }

    // ── Comp restriction rules ────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "getCompRestrictionRule",
            description = "Return the comp night restriction rule for a player's segment at a property. " +
                    "Use when asked: 'what are the comp limits for segment 4 at property 20?', " +
                    "'how many comp nights can this player book per month?', " +
                    "'what are the comp rules for this segment?'. " +
                    "segmentId comes from the getPlayerInfo API response. " +
                    "Returns all limits: maxNightMonth, maxNightWeek, maxNightPerStay, " +
                    "minLeadTime, maxLeadTime, gapNights.")
    public Optional<CompRestrictionRule> getCompRestrictionRule(
            @ToolParam(description = "Segment ID from getPlayerInfo API response") long segmentId,
            @ToolParam(description = "Property code (e.g. 'DEMO1') or numeric propertyId — both accepted") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("getCompRestrictionRule segmentId={} propertyId={}", segmentId, propertyId);
        return compRepo.getCompRestrictionRule(segmentId, propertyId);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "listPropertyCompRules",
            description = "List all active comp night restriction rules configured for a property, " +
                    "one row per player segment. Use when asked: " +
                    "'what comp rules does property 20 have?', " +
                    "'show me all segment comp limits for this property', " +
                    "'which segments get how many comp nights at DEMO1?'. " +
                    "Useful for a property-level overview of the entire comp restriction matrix.")
    public List<CompRestrictionRule> listPropertyCompRules(
            @ToolParam(description = "Property code (e.g. 'DEMO1') or numeric propertyId — both accepted") String propertyId,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("listPropertyCompRules propertyId={}", propertyId);
        return compRepo.listCompRestrictionRulesForProperty(propertyId);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "checkPlayerCompEligibility",
            description = "Check whether a player can book comp nights for a proposed stay. " +
                    "Use when asked: 'can player 1111 book comp for 2026-07-10 to 2026-07-12?', " +
                    "'is this player eligible for comp nights this week?', " +
                    "'why is the player not getting comp nights?', " +
                    "'how many comp nights does this player have left this month?'. " +
                    "Loads the comp_restrictions_rules for the player's segmentId, " +
                    "counts actual used nights in controlsegment_compnight (month / week / stay windows), " +
                    "checks lead-time and gap constraints, " +
                    "and returns a full eligibility breakdown with remaining nights per window " +
                    "and the exact ineligibility reason if the player cannot book. " +
                    "segmentId comes from the getPlayerInfo loyalty API response.")
    public CompEligibilityCheck checkPlayerCompEligibility(
            @ToolParam(description = "Player loyalty account ID") String accountId,
            @ToolParam(description = "Segment ID from getPlayerInfo API response") long segmentId,
            @ToolParam(description = "Property code (e.g. 'DEMO1') or numeric propertyId — both accepted") String propertyId,
            @ToolParam(description = "Proposed check-in date (YYYY-MM-DD). For 'next week' use next Monday.") String arrivalDate,
            @ToolParam(description = "Proposed check-out date (YYYY-MM-DD). For 'next week' use next Sunday.") String departureDate,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("checkPlayerCompEligibility accountId={} segmentId={} propertyId={} {} → {}",
                accountId, segmentId, propertyId, arrivalDate, departureDate);
        return compRepo.checkPlayerCompEligibility(
                accountId, segmentId, propertyId,
                LocalDate.parse(arrivalDate), LocalDate.parse(departureDate));
    }

    // ── Player Intelligence — full aggregated snapshot ────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "buildPlayerFullAnalysis",
            description = "Build a comprehensive player intelligence snapshot — one call that aggregates " +
                    "stay history, night profile, addon affinity, property breakdown, and explicit preferences. " +
                    "Use this whenever the user asks: 'Tell me about this player', 'Explain this guest', " +
                    "'What type of player is this?', 'What are this player's preferences?', " +
                    "'Give me a full profile of this guest', 'Who is this player?', " +
                    "'What kind of guest is this?', 'Player intelligence for account X'. " +
                    "Returns all data needed to assign travel segments (Luxury Traveler, Experience Seeker, " +
                    "Frequent Visitor, Premium Room Buyer, Business Traveler), identify behavioral patterns " +
                    "(preferred rooms, booking habits, spend trends, upsell acceptance, common addons), " +
                    "and generate personalized recommendations for next best room upgrades, offers, " +
                    "packages, and add-ons. The LLM synthesizes raw data into segments, key insights, " +
                    "and recommendations — do NOT hardcode segment logic in Java.")
    public PlayerFullAnalysis buildPlayerFullAnalysis(
            @ToolParam(description = "Guest account ID (roomres.guestAccountId)") String accountId,
            @ToolParam(description = "How many months back to analyze (max 12, default 12). Values above 12 are capped to 12.") int monthsBack,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        int months = capMonths(monthsBack, "buildPlayerFullAnalysis");
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("buildPlayerFullAnalysis accountId={} monthsBack={}", accountId, months);

        PlayerStayProfile stayProfile            = roomResRepo.getPlayerStayProfile(accountId, since);
        StayNightProfile  nightProfile           = roomResRepo.getNightProfile(accountId, since);
        List<AddonFrequency> topAddons           = roomResRepo.getAddonFrequency(accountId, since);
        List<PropertyStayBreakdown> breakdown    = roomResRepo.getStayBreakdownByProperty(accountId, since);
        PlayerPreferenceSummary preferences      = playerRepo.getPreferenceSummary(accountId).orElse(null);

        return new PlayerFullAnalysis(accountId, months, stayProfile, nightProfile,
                topAddons, breakdown, preferences);
    }
}
