package com.example.hotelai.mcp;
import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.example.hotelai.loyalty.service.LoyaltyEnvSelector;
import com.example.hotelai.loyalty.service.LoyaltyGateway;
import com.example.hotelai.loyalty.service.LoyaltyTokenSession;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import com.example.hotelai.playerdata.repository.PlayerDataCompRepository;
import com.example.hotelai.playerdata.repository.PlayerDataPlayerRepository;
import com.example.hotelai.playerdata.repository.PlayerDataRoomResRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * MCP-facing tool surface for the CRS Loyalty AI Agent.
 *
 * Unlike LoyaltyConciergeTools / PlayerPreferenceTools (which pull caller identity
 * and environment from the HTTP request via ToolContext), these tools accept env
 * and dbEnv as explicit parameters so any MCP client — Cowork, Claude Desktop,
 * another AI agent — can specify the target environment directly.
 *
 * Scope: READ-ONLY. Booking mutations are intentionally excluded;
 * those require authenticated HTTP sessions, not MCP.
 *
 * Environments:
 *   env   → LOCAL  (Loyalty API / CRS)
 *   dbEnv → LOCAL  (PlayerData MySQL)
 */
@Component
public class McpLoyaltyTools {

    private static final Logger log = LoggerFactory.getLogger(McpLoyaltyTools.class);
    private static final String MCP_CALLER = "mcp-agent";
    private static final int    MAX_MONTHS = 12;

    private final LoyaltyGateway             gateway;
    private final LoyaltyTokenSession        session;
    private final LoyaltyEnvSelector         envSelector;
    private final PlayerDataDbEnvSelector     dbEnvSelector;
    private final PlayerDataPlayerRepository  playerRepo;
    private final PlayerDataRoomResRepository roomResRepo;
    private final PlayerDataCompRepository    compRepo;

    public McpLoyaltyTools(LoyaltyGateway gateway,
                           LoyaltyTokenSession session,
                           LoyaltyEnvSelector envSelector,
                           PlayerDataDbEnvSelector dbEnvSelector,
                           PlayerDataPlayerRepository playerRepo,
                           PlayerDataRoomResRepository roomResRepo,
                           PlayerDataCompRepository compRepo) {
        this.gateway       = gateway;
        this.session       = session;
        this.envSelector   = envSelector;
        this.dbEnvSelector = dbEnvSelector;
        this.playerRepo    = playerRepo;
        this.roomResRepo   = roomResRepo;
        this.compRepo      = compRepo;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void applyEnv(String env) {
        envSelector.set(env != null ? env : "LOCAL");
    }

    private void applyDbEnv(String dbEnv) {
        dbEnvSelector.set(dbEnv != null ? dbEnv : PlayerDataDbEnvSelector.LOCAL);
    }

    private int capMonths(int months) {
        return Math.min(Math.max(months, 1), MAX_MONTHS);
    }

    // ── Loyalty API tools ─────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_searchPlayers",
            description = "Search for a loyalty player by name, email, or date of birth. " +
                    "Returns a list of matching profiles each with an accountId. " +
                    "Provide at least one of firstName / lastName / email / dateOfBirth.")
    public List<PlayerSummary> searchPlayers(
            @ToolParam(description = "env: LOCAL") String env,
            @ToolParam(description = "Property codes comma-separated e.g. DEMO1,DEMO2") String propertyCodes,
            @ToolParam(description = "First name (optional)") String firstName,
            @ToolParam(description = "Last name (optional)") String lastName,
            @ToolParam(description = "Email (optional)") String email,
            @ToolParam(description = "Date of birth YYYY-MM-DD (optional)") String dateOfBirth) {
        applyEnv(env);
        log.info("[MCP] searchPlayers env={} props={}", env, propertyCodes);
        List<PlayerSummary> results = gateway.searchPlayers(firstName, lastName, email, dateOfBirth, propertyCodes);
        session.putSearchResults(MCP_CALLER, results.stream().map(PlayerSummary::accountId).toList());
        return results;
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_getPlayerProfile",
            description = "Load a player's full loyalty profile by accountId and establish a session token. " +
                    "Always call this before mcp_listOffers or mcp_checkAvailability.")
    public PlayerInfo getPlayerProfile(
            @ToolParam(description = "env: LOCAL") String env,
            @ToolParam(description = "Property codes comma-separated e.g. DEMO1,DEMO2") String propertyCodes,
            @ToolParam(description = "Player loyalty account ID") String accountId) {
        applyEnv(env);
        log.info("[MCP] getPlayerProfile env={} accountId={}", env, accountId);
        String token = session.getToken(MCP_CALLER);
        PlayerInfo info = gateway.getPlayerInfo(accountId, propertyCodes, token).orElse(null);
        if (info != null) {
            session.put(MCP_CALLER, info.accountId(), info.playerTokenId());
        }
        return info;
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_listOffers",
            description = "List a player's available loyalty offers. " +
                    "Requires mcp_getPlayerProfile to have been called first to establish the session token.")
    public List<OfferDetail> listOffers(
            @ToolParam(description = "env: LOCAL") String env,
            @ToolParam(description = "Property codes comma-separated e.g. DEMO1,DEMO2") String propertyCodes) {
        applyEnv(env);
        log.info("[MCP] listOffers env={}", env);
        String token = session.getToken(MCP_CALLER);
        String acct  = session.getAccountId(MCP_CALLER);
        return gateway.getOfferInfo(acct != null ? acct : MCP_CALLER, token, propertyCodes);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_checkAvailability",
            description = "Check room availability for a loyalty offer at a property. " +
                    "Requires mcp_getPlayerProfile to have been called first.")
    public AvailabilityResult checkAvailability(
            @ToolParam(description = "env: LOCAL") String env,
            @ToolParam(description = "Property code e.g. DEMO1") String propertyCode,
            @ToolParam(description = "Offer code e.g. DEMO1AXX") String offerCode,
            @ToolParam(description = "Arrival date YYYY-MM-DD") String arrivalDate,
            @ToolParam(description = "Departure date YYYY-MM-DD") String departureDate,
            @ToolParam(description = "Number of adults") int adults,
            @ToolParam(description = "Number of children") int children) {
        applyEnv(env);
        log.info("[MCP] checkAvailability env={} property={} offer={}", env, propertyCode, offerCode);
        String token = session.getToken(MCP_CALLER);
        String acct  = session.getAccountId(MCP_CALLER);
        return gateway.checkAvailability(acct != null ? acct : MCP_CALLER, token,
                propertyCode, offerCode, arrivalDate, departureDate, adults, children);
    }

    // ── PlayerData DB tools ────────────────────────────────────────────────────

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_getPlayerPreferences",
            description = "Get a player's room and dining preference summary from the PlayerData database.")
    public PlayerPreferenceSummary getPlayerPreferences(
            @ToolParam(description = "dbEnv: LOCAL") String dbEnv,
            @ToolParam(description = "Guest account ID (guestAccountId)") String accountId) {
        applyDbEnv(dbEnv);
        log.info("[MCP] getPlayerPreferences dbEnv={} accountId={}", dbEnv, accountId);
        return playerRepo.getPreferenceSummary(accountId).orElse(null);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_getRecentReservations",
            description = "Get a player's recent room reservations from the PlayerData database.")
    public List<RoomResSummary> getRecentReservations(
            @ToolParam(description = "dbEnv: LOCAL") String dbEnv,
            @ToolParam(description = "Guest account ID (guestAccountId)") String accountId,
            @ToolParam(description = "Months back to search (1-12, default 6)") int monthsBack,
            @ToolParam(description = "Max results (1-50, default 10)") int limit) {
        applyDbEnv(dbEnv);
        log.info("[MCP] getRecentReservations dbEnv={} accountId={}", dbEnv, accountId);
        LocalDate since = LocalDate.now().minusMonths(capMonths(monthsBack));
        return roomResRepo.listRoomRes(accountId, since, Math.min(limit, 50), null);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_buildPlayerFullAnalysis",
            description = "Build a comprehensive player intelligence report covering stay history, " +
                    "night profile, addon affinity, property breakdown, and explicit preferences. " +
                    "Single call replaces multiple individual queries.")
    public PlayerFullAnalysis buildPlayerFullAnalysis(
            @ToolParam(description = "dbEnv: LOCAL") String dbEnv,
            @ToolParam(description = "Guest account ID (guestAccountId)") String accountId,
            @ToolParam(description = "Months back to analyse (1-12, default 12)") int monthsBack) {
        applyDbEnv(dbEnv);
        int months = capMonths(monthsBack);
        LocalDate since = LocalDate.now().minusMonths(months);
        log.info("[MCP] buildPlayerFullAnalysis dbEnv={} accountId={} months={}", dbEnv, accountId, months);

        PlayerStayProfile           stayProfile  = roomResRepo.getPlayerStayProfile(accountId, since);
        StayNightProfile            nightProfile = roomResRepo.getNightProfile(accountId, since);
        List<AddonFrequency>        topAddons    = roomResRepo.getAddonFrequency(accountId, since);
        List<PropertyStayBreakdown> breakdown    = roomResRepo.getStayBreakdownByProperty(accountId, since);
        PlayerPreferenceSummary     prefs        = playerRepo.getPreferenceSummary(accountId).orElse(null);

        return new PlayerFullAnalysis(accountId, months, stayProfile, nightProfile, topAddons, breakdown, prefs);
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "mcp_checkCompEligibility",
            description = "Check whether a player is eligible for complimentary nights at a property " +
                    "for specific dates. Returns eligibility status with remaining nights per window.")
    public CompEligibilityCheck checkCompEligibility(
            @ToolParam(description = "dbEnv: LOCAL") String dbEnv,
            @ToolParam(description = "Player loyalty account ID") String accountId,
            @ToolParam(description = "Segment ID from player profile") long segmentId,
            @ToolParam(description = "Property code e.g. DEMO1 or numeric propertyId") String propertyId,
            @ToolParam(description = "Proposed check-in date YYYY-MM-DD") String arrivalDate,
            @ToolParam(description = "Proposed check-out date YYYY-MM-DD") String departureDate) {
        applyDbEnv(dbEnv);
        log.info("[MCP] checkCompEligibility dbEnv={} accountId={} property={}", dbEnv, accountId, propertyId);
        return compRepo.checkPlayerCompEligibility(accountId, segmentId, propertyId,
                LocalDate.parse(arrivalDate), LocalDate.parse(departureDate));
    }
}
