package com.example.hotelai.loyalty.intelligence;

import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.example.hotelai.loyalty.service.LoyaltyEnvSelector;
import com.example.hotelai.loyalty.service.LoyaltyGateway;
import com.example.hotelai.loyalty.service.LoyaltyTokenSession;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import com.example.hotelai.playerdata.repository.PlayerDataPlayerRepository;
import com.example.hotelai.playerdata.repository.PlayerDataRoomResRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * AI-powered loyalty intelligence tools — predictive analytics over player behavior.
 *
 * These tools combine data from both the CRS loyalty API (real-time player profile,
 * offers, tier) and the PlayerData database (historical stays, addons, night profiles)
 * to generate actionable intelligence that the LLM synthesizes into recommendations.
 *
 * Unlike the raw data tools in PlayerPreferenceTools, these return COMPOSITE snapshots
 * designed to feed reasoning prompts:
 *   - Offer ranking: which offers best match this player's behavior?
 *   - Churn risk: is this player's engagement declining?
 *   - Next-best-action: what's the single best thing to do for this player right now?
 *
 * All tools are READ-ONLY.
 */
@Component
public class LoyaltyIntelligenceTools {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyIntelligenceTools.class);

    private final LoyaltyGateway gateway;
    private final LoyaltyTokenSession session;
    private final LoyaltyEnvSelector envSelector;
    private final PlayerDataDbEnvSelector dbEnvSelector;
    private final PlayerDataPlayerRepository playerRepo;
    private final PlayerDataRoomResRepository roomResRepo;

    public LoyaltyIntelligenceTools(LoyaltyGateway gateway,
                                    LoyaltyTokenSession session,
                                    LoyaltyEnvSelector envSelector,
                                    PlayerDataDbEnvSelector dbEnvSelector,
                                    PlayerDataPlayerRepository playerRepo,
                                    PlayerDataRoomResRepository roomResRepo) {
        this.gateway = gateway;
        this.session = session;
        this.envSelector = envSelector;
        this.dbEnvSelector = dbEnvSelector;
        this.playerRepo = playerRepo;
        this.roomResRepo = roomResRepo;
    }

    // ── Predictive Offer Ranking ─────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "rankPlayerOffers",
            description = "PREDICTIVE AI: Rank a player's active loyalty offers by predicted redemption " +
                    "likelihood based on their behavioral history. " +
                    "Combines the player's current offers (from CRS) with their stay history, addon " +
                    "affinity, night profile, and property preferences (from PlayerData DB) to produce " +
                    "a ranked list with reasoning for each offer's score. " +
                    "Use when: 'which offer should I recommend?', 'rank my offers', " +
                    "'what's the best offer for this player?', 'personalized offer suggestions', " +
                    "'which offer is most likely to be used?'. " +
                    "The LLM uses the returned data to score offers based on: " +
                    "  - Stay frequency at the offer's property " +
                    "  - Addon match (spa offers → spa buyers, dining offers → dining buyers) " +
                    "  - Timing match (offer dates vs player's typical booking windows) " +
                    "  - Tier/points fit (can they afford it? Is it appropriate for their tier?) " +
                    "  - Recency of engagement (recently active players redeem more) " +
                    "After calling this tool, synthesize the data into a ranked recommendation " +
                    "with a brief explanation per offer.")
    public OfferRankingContext rankPlayerOffers(
            @ToolParam(description = "How many months of history to analyze (1-12, default 6)") Integer monthsBack,
            ToolContext toolContext) {

        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");

        int months = clamp(monthsBack, 6, 1, 12);
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("rankPlayerOffers callerId={} months={}", callerId, months);

        // 1. Get current offers from CRS
        String token = requireToken(callerId, props);
        String acct = resolveAccountId(callerId);
        List<OfferDetail> offers = gateway.getOfferInfo(acct, token, props);

        // 2. Get behavioral profile from PlayerData
        PlayerStayProfile stayProfile = roomResRepo.getPlayerStayProfile(acct, since);
        StayNightProfile nightProfile = roomResRepo.getNightProfile(acct, since);
        List<AddonFrequency> topAddons = roomResRepo.getAddonFrequency(acct, since);
        List<PropertyStayBreakdown> propertyBreakdown = roomResRepo.getStayBreakdownByProperty(acct, since);
        List<LoyaltyOfferRedemption> pastRedemptions = roomResRepo.getLoyaltyOfferRedemptions(acct, since);

        // 3. Get player info for tier/points context
        PlayerInfo playerInfo = session.getPlayerInfo(callerId);

        return new OfferRankingContext(
                acct, months, LocalDate.now().toString(),
                playerInfo, offers, stayProfile, nightProfile,
                topAddons, propertyBreakdown, pastRedemptions
        );
    }

    // ── Churn Risk Assessment ────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "assessChurnRisk",
            description = "PREDICTIVE AI: Assess whether a loyalty player is at risk of churning " +
                    "(disengaging from the program). " +
                    "Compares RECENT behavior (last 3 months) against PRIOR behavior (3-6 months ago) " +
                    "to detect declining engagement signals: " +
                    "  - Booking frequency dropping " +
                    "  - Average spend declining " +
                    "  - Addon engagement falling " +
                    "  - Longer gaps between visits " +
                    "  - Tier downgrade (previousTier higher than current tier) " +
                    "  - Shift from loyalty-rate to public-rate bookings " +
                    "Use when: 'is this player at risk?', 'churn analysis', 'engagement health', " +
                    "'should we worry about this player leaving?', 'retention risk', " +
                    "'is this player still active?', 'are they losing interest?'. " +
                    "After calling this tool, the LLM assigns a risk level (LOW/MEDIUM/HIGH/CRITICAL) " +
                    "and recommends a specific re-engagement action based on the player's preferences.")
    public ChurnRiskContext assessChurnRisk(
            ToolContext toolContext) {

        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");

        String acct = resolveAccountId(callerId);
        log.info("assessChurnRisk callerId={} acct={}", callerId, acct);

        LocalDate now = LocalDate.now();
        LocalDate recentStart = now.minusMonths(3);
        LocalDate priorStart = now.minusMonths(6);

        // Recent window (last 3 months)
        PlayerStayProfile recentProfile = roomResRepo.getPlayerStayProfile(acct, recentStart);
        StayNightProfile recentNights = roomResRepo.getNightProfile(acct, recentStart);
        List<AddonFrequency> recentAddons = roomResRepo.getAddonFrequency(acct, recentStart);

        // Prior window (3-6 months ago) — use 6 months total then subtract recent
        PlayerStayProfile fullProfile = roomResRepo.getPlayerStayProfile(acct, priorStart);
        StayNightProfile fullNights = roomResRepo.getNightProfile(acct, priorStart);
        List<AddonFrequency> fullAddons = roomResRepo.getAddonFrequency(acct, priorStart);

        // Player's current tier info
        PlayerInfo playerInfo = session.getPlayerInfo(callerId);
        if (playerInfo == null) {
            String token = requireToken(callerId, props);
            playerInfo = gateway.getPlayerInfo(acct, props, token).orElse(null);
        }

        // Last activity date
        List<RoomResSummary> lastStay = roomResRepo.listRoomRes(acct, priorStart, 1, null);
        String lastActivityDate = lastStay.isEmpty() ? null : lastStay.get(0).departureDate();
        long daysSinceLastVisit = lastActivityDate != null
                ? java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(lastActivityDate), now)
                : -1;

        return new ChurnRiskContext(
                acct, now.toString(),
                // Recent window
                recentProfile, recentNights, recentAddons,
                // Full 6-month window (for comparison)
                fullProfile, fullNights, fullAddons,
                // Tier context
                playerInfo,
                // Recency
                lastActivityDate, daysSinceLastVisit
        );
    }

    // ── Next-Best-Action Recommendation ──────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "recommendNextBestAction",
            description = "PREDICTIVE AI: Determine the single highest-impact action to take for a " +
                    "loyalty player RIGHT NOW. " +
                    "Aggregates the player's complete state — profile, active offers, stay history, " +
                    "addon affinity, comp eligibility, and engagement health — then the LLM selects " +
                    "the ONE best action from this prioritized list: " +
                    "  1. RETAIN: Send a win-back offer (if churn risk is HIGH) " +
                    "  2. REDEEM: Nudge toward an expiring offer (if offer stayEndDate is within 30 days) " +
                    "  3. UPGRADE: Suggest a room upgrade (if upsell rate > 30%) " +
                    "  4. ADDON: Recommend their favorite addon (if addon enthusiast) " +
                    "  5. COMP: Offer comp nights (if eligible and high-value player) " +
                    "  6. TIER_PUSH: Encourage activity to reach next tier " +
                    "  7. CROSS_SELL: Suggest a new property they haven't tried " +
                    "Use when: 'what should I do for this player?', 'next best action', " +
                    "'how do I engage this player?', 'what would you recommend?', " +
                    "'NBA for this guest', 'best move for this player'. " +
                    "After calling this tool, the LLM picks ONE action with specific details " +
                    "(which offer, which property, which addon, how many comp nights) and explains why.")
    public NextBestActionContext recommendNextBestAction(
            ToolContext toolContext) {

        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");

        String acct = resolveAccountId(callerId);
        log.info("recommendNextBestAction callerId={} acct={}", callerId, acct);

        LocalDate since = LocalDate.now().minusMonths(6);

        // Full behavioral profile
        PlayerStayProfile stayProfile = roomResRepo.getPlayerStayProfile(acct, since);
        StayNightProfile nightProfile = roomResRepo.getNightProfile(acct, since);
        List<AddonFrequency> topAddons = roomResRepo.getAddonFrequency(acct, since);
        List<PropertyStayBreakdown> propertyBreakdown = roomResRepo.getStayBreakdownByProperty(acct, since);
        PlayerPreferenceSummary preferences = playerRepo.getPreferenceSummary(acct).orElse(null);

        // Active offers
        String token = requireToken(callerId, props);
        List<OfferDetail> offers = gateway.getOfferInfo(acct, token, props);

        // Current player info (tier, points, segment)
        PlayerInfo playerInfo = session.getPlayerInfo(callerId);
        if (playerInfo == null) {
            playerInfo = gateway.getPlayerInfo(acct, props, token).orElse(null);
        }

        // Recency signal
        List<RoomResSummary> lastStay = roomResRepo.listRoomRes(acct, since, 1, null);
        String lastActivityDate = lastStay.isEmpty() ? null : lastStay.get(0).departureDate();
        long daysSinceLastVisit = lastActivityDate != null
                ? java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(lastActivityDate), LocalDate.now())
                : -1;

        // Offers expiring soon (within 30 days)
        List<OfferDetail> expiringOffers = offers == null ? List.of() : offers.stream()
                .filter(o -> o.endDate() != null && !o.endDate().isBlank())
                .filter(o -> {
                    try {
                        LocalDate end = LocalDate.parse(o.endDate());
                        return end.isAfter(LocalDate.now()) && end.isBefore(LocalDate.now().plusDays(30));
                    } catch (Exception e) { return false; }
                })
                .toList();

        // Past redemptions (to see what they've already used)
        List<LoyaltyOfferRedemption> pastRedemptions = roomResRepo.getLoyaltyOfferRedemptions(acct, since);

        return new NextBestActionContext(
                acct, LocalDate.now().toString(),
                playerInfo, stayProfile, nightProfile,
                topAddons, propertyBreakdown, preferences,
                offers, expiringOffers, pastRedemptions,
                lastActivityDate, daysSinceLastVisit
        );
    }

    // ── Player Comparison ────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)

    @Tool(name = "comparePlayers",
            description = "COMPARATIVE AI: Compare two loyalty players side-by-side across all dimensions — " +
                    "revenue, stay frequency, addon affinity, comp usage, tier, engagement health, and value. " +
                    "Use when: 'compare player 1001 vs 1002', 'who is the better guest?', " +
                    "'side-by-side comparison of these two players', 'which player should we prioritize?', " +
                    "'compare these accounts', 'how do players X and Y differ?'. " +
                    "Pass two accountIds (or playerTokenIds). The tool fetches full behavioral profiles " +
                    "for BOTH players and returns them in a single bundle for comparison. " +
                    "After calling this tool, the LLM renders a visual side-by-side card and highlights: " +
                    "  - Who generates more revenue (and by how much) " +
                    "  - Who visits more frequently " +
                    "  - Who has higher addon engagement / upsell receptiveness " +
                    "  - Who uses more comp nights (and comp dependency ratio) " +
                    "  - Who is at higher churn risk (recency + frequency trend) " +
                    "  - Which player has higher lifetime value potential " +
                    "  - A clear RECOMMENDATION on which player to prioritize and why")
    public PlayerComparisonContext comparePlayers(
            @ToolParam(description = "First player's accountId or playerTokenId") String playerA,
            @ToolParam(description = "Second player's accountId or playerTokenId") String playerB,
            @ToolParam(description = "Months of history to compare (1-12, default 6)") Integer monthsBack,
            ToolContext toolContext) {

        applyEnv(toolContext);
        String callerId = ctx(toolContext, "callerId");
        String props = ctx(toolContext, "propertyCodes");
        int months = clamp(monthsBack, 6, 1, 12);
        LocalDate since = LocalDate.now().minusMonths(months);

        log.info("comparePlayers A={} B={} months={}", playerA, playerB, months);

        // Fetch full profiles for both players
        PlayerSnapshot snapshotA = buildPlayerSnapshot(playerA, props, since, months);
        PlayerSnapshot snapshotB = buildPlayerSnapshot(playerB, props, since, months);

        return new PlayerComparisonContext(
                LocalDate.now().toString(), months, snapshotA, snapshotB
        );
    }

    /**
     * Builds a complete snapshot for one player — used by comparePlayers.
     */
    private PlayerSnapshot buildPlayerSnapshot(String accountId, String props, LocalDate since, int months) {
        // Resolve player via gateway
        PlayerInfo playerInfo = gateway.getPlayerInfo(accountId, props, null).orElse(null);
        String resolvedAcct = playerInfo != null ? playerInfo.accountId() : accountId;

        // Behavioral data from PlayerData
        PlayerStayProfile stayProfile = roomResRepo.getPlayerStayProfile(resolvedAcct, since);
        StayNightProfile nightProfile = roomResRepo.getNightProfile(resolvedAcct, since);
        List<AddonFrequency> topAddons = roomResRepo.getAddonFrequency(resolvedAcct, since);
        List<PropertyStayBreakdown> propertyBreakdown = roomResRepo.getStayBreakdownByProperty(resolvedAcct, since);
        PlayerPreferenceSummary preferences = playerRepo.getPreferenceSummary(resolvedAcct).orElse(null);

        // Recency
        List<RoomResSummary> lastStay = roomResRepo.listRoomRes(resolvedAcct, since, 1, null);
        String lastActivityDate = lastStay.isEmpty() ? null : lastStay.get(0).departureDate();
        long daysSinceLastVisit = lastActivityDate != null
                ? java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(lastActivityDate), LocalDate.now())
                : -1;

        return new PlayerSnapshot(
                resolvedAcct, playerInfo, stayProfile, nightProfile,
                topAddons, propertyBreakdown, preferences,
                lastActivityDate, daysSinceLastVisit
        );
    }

    // ── Response models ──────────────────────────────────────────────────────

    /**
     * Context bundle for predictive offer ranking.
     * The LLM uses this to score and rank offers by redemption likelihood.
     */
    public record OfferRankingContext(
            String accountId,
            int analysisMonths,
            String analysisDate,
            PlayerInfo playerInfo,
            List<OfferDetail> activeOffers,
            PlayerStayProfile stayProfile,
            StayNightProfile nightProfile,
            List<AddonFrequency> topAddons,
            List<PropertyStayBreakdown> propertyVisits,
            List<LoyaltyOfferRedemption> pastRedemptions
    ) {}

    /**
     * Context bundle for churn risk assessment.
     * Contains RECENT vs PRIOR window data for trend comparison.
     */
    public record ChurnRiskContext(
            String accountId,
            String assessmentDate,
            // Recent window (last 3 months)
            PlayerStayProfile recentProfile,
            StayNightProfile recentNights,
            List<AddonFrequency> recentAddons,
            // Full window (last 6 months — includes recent)
            PlayerStayProfile fullProfile,
            StayNightProfile fullNights,
            List<AddonFrequency> fullAddons,
            // Current state
            PlayerInfo playerInfo,
            String lastActivityDate,
            long daysSinceLastVisit
    ) {}

    /**
     * Context bundle for next-best-action recommendation.
     * The LLM evaluates all dimensions and picks ONE prioritized action.
     */
    public record NextBestActionContext(
            String accountId,
            String assessmentDate,
            PlayerInfo playerInfo,
            PlayerStayProfile stayProfile,
            StayNightProfile nightProfile,
            List<AddonFrequency> topAddons,
            List<PropertyStayBreakdown> propertyVisits,
            PlayerPreferenceSummary preferences,
            List<OfferDetail> activeOffers,
            List<OfferDetail> expiringOffers,
            List<LoyaltyOfferRedemption> pastRedemptions,
            String lastActivityDate,
            long daysSinceLastVisit
    ) {}

    /**
     * Complete snapshot of one player — all dimensions needed for comparison.
     */
    public record PlayerSnapshot(
            String accountId,
            PlayerInfo playerInfo,
            PlayerStayProfile stayProfile,
            StayNightProfile nightProfile,
            List<AddonFrequency> topAddons,
            List<PropertyStayBreakdown> propertyVisits,
            PlayerPreferenceSummary preferences,
            String lastActivityDate,
            long daysSinceLastVisit
    ) {}

    /**
     * Side-by-side comparison context for two players.
     * The LLM renders a visual comparison card and provides a priority recommendation.
     */
    public record PlayerComparisonContext(
            String comparisonDate,
            int analysisMonths,
            PlayerSnapshot playerA,
            PlayerSnapshot playerB
    ) {}

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void applyEnv(ToolContext toolContext) {
        String env = ctx(toolContext, "env");
        if (env != null) envSelector.set(env);
        String dbEnv = ctx(toolContext, "dbEnv");
        if (dbEnv != null) dbEnvSelector.set(dbEnv);
    }

    private String ctx(ToolContext toolContext, String key) {
        Object v = toolContext.getContext().get(key);
        return v == null ? null : v.toString();
    }

    private String requireToken(String callerId, String props) {
        String token = session.getToken(callerId);
        if (token == null || token.isBlank()) {
            String acct = resolveAccountId(callerId);
            PlayerInfo info = gateway.getPlayerInfo(acct, props, null).orElse(null);
            if (info != null) {
                session.put(callerId, info.accountId(), info.playerTokenId());
                token = info.playerTokenId();
            }
        }
        return token;
    }

    private String resolveAccountId(String callerId) {
        String acct = session.getAccountId(callerId);
        if (acct != null && !acct.isBlank()) return acct;
        String single = session.getSingleSearchAccountId(callerId);
        return single != null ? single : callerId;
    }

    private static int clamp(Integer value, int defaultVal, int min, int max) {
        int v = value == null ? defaultVal : value;
        return Math.max(min, Math.min(max, v));
    }
}
