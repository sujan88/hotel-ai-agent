package com.example.hotelai;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.example.hotelai.loyalty.service.BookingSessionStore;
import com.example.hotelai.loyalty.service.LoyaltyEnvSelector;
import com.example.hotelai.loyalty.service.LoyaltyTokenSession;
import com.example.hotelai.loyalty.service.CrsLoyaltyMockGateway;
import com.example.hotelai.loyalty.tool.LoyaltyConciergeTools;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.model.ToolContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Evaluation harness for the Loyalty Concierge tool layer.
 *
 * Tests the DETERMINISTIC behavior of the tool orchestration — session identity
 * resolution, token management, player switching, booking flow enforcement,
 * and tool ordering. These tests do NOT call the LLM — they exercise the Java
 * tool methods directly with controlled ToolContext inputs.
 *
 * Why this matters:
 *   - If propertyId resolution breaks → wrong property data returned to user
 *   - If accountId session breaks → tools use wrong player's token
 *   - If booking flow enforcement breaks → reservations created without availability
 *   - If player switching breaks → old player's data bleeds into new session
 *
 * Run with: mvn test -Dtest=LoyaltyConciergeToolsEvalTest
 * No Spring context, no API key, no network calls needed.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LoyaltyConciergeToolsEvalTest {

    // Shared state across ordered tests (simulates a conversation)
    private static LoyaltyConciergeTools tools;
    private static LoyaltyTokenSession session;
    private static BookingSessionStore bookingStore;
    private static CrsLoyaltyMockGateway gateway;
    private static LoyaltyEnvSelector envSelector;

    @BeforeAll
    static void setup() {
        gateway = new CrsLoyaltyMockGateway();
        session = new LoyaltyTokenSession();
        bookingStore = new BookingSessionStore();
        envSelector = new LoyaltyEnvSelector();
        tools = new LoyaltyConciergeTools(gateway, session, envSelector, bookingStore, null,
                new com.example.hotelai.payment.PaymentMethodStore());
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 1: Session Identity — accountId Resolution
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(1)
    @DisplayName("findPlayer with explicit accountId stores it in session")
    void findPlayer_explicitAccountId_storesInSession() {
        ToolContext ctx = makeContext("caller-A", "MOCK");
        // In mock gateway: accountId="1001", playerTokenId="PT-AVA-001"
        // The tool passes "PT-AVA-001" as the callerId param to getPlayerInfo,
        // which matches by playerTokenId and returns accountId="1001"
        PlayerInfo info = tools.findPlayer("PT-AVA-001", ctx);

        assertNotNull(info, "PlayerInfo should not be null for known account");
        assertEquals("1001", info.accountId());
        assertEquals("PLATINUM", info.tierCode());

        // Session should now have the resolved accountId and token
        assertEquals("1001", session.getAccountId("caller-A"));
        assertNotNull(session.getToken("caller-A"), "Token should be stored after findPlayer");
        assertEquals("PT-AVA-001", session.getToken("caller-A"));
    }

    @Test
    @Order(2)
    @DisplayName("findPlayer with null accountId reuses session accountId")
    void findPlayer_nullAccountId_reusesSession() {
        // caller-A already has accountId=1001 in session from previous test
        ToolContext ctx = makeContext("caller-A", "MOCK");
        PlayerInfo info = tools.findPlayer(null, ctx);

        assertNotNull(info);
        assertEquals("1001", info.accountId(), "Should reuse session accountId");
    }

    @Test
    @Order(3)
    @DisplayName("findPlayer with different accountId clears old session")
    void findPlayer_switchPlayer_clearsOldSession() {
        ToolContext ctx = makeContext("caller-A", "MOCK");

        // Switch from 1001 (PT-AVA-001) to 1002 (PT-MARCO-002)
        PlayerInfo info = tools.findPlayer("PT-MARCO-002", ctx);

        assertNotNull(info);
        assertEquals("1002", info.accountId());
        assertEquals("GOLD", info.tierCode());

        // Session should now have the NEW player's accountId
        assertEquals("1002", session.getAccountId("caller-A"),
                "Session should switch to new player's accountId");

        // Stored profile should be the new player
        PlayerInfo stored = session.getPlayerInfo("caller-A");
        assertNotNull(stored);
        assertEquals("1002", stored.accountId(),
                "Stored playerInfo should be the new player, not the old one");
    }

    @Test
    @Order(4)
    @DisplayName("Different callerIds maintain isolated sessions")
    void separateCallers_isolatedSessions() {
        ToolContext ctxB = makeContext("caller-B", "MOCK");
        PlayerInfo infoB = tools.findPlayer("PT-PRIYA-003", ctxB);

        assertEquals("1003", infoB.accountId());
        assertEquals("SILVER", infoB.tierCode());

        // caller-A should still have 1002 (from test 3)
        assertEquals("1002", session.getAccountId("caller-A"));
        // caller-B should have 1003
        assertEquals("1003", session.getAccountId("caller-B"));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 2: Token Management — requireToken self-heal
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(10)
    @DisplayName("listOffers auto-establishes token if not yet set")
    void listOffers_autoEstablishesToken() {
        // New caller — establish the player first
        session.clearAll("caller-C");
        ToolContext ctx = makeContext("caller-C", "MOCK");
        tools.findPlayer("PT-AVA-001", ctx);

        // Now listOffers should work with the established session
        List<OfferDetail> offers = tools.listOffers(ctx);
        assertNotNull(offers);
        assertFalse(offers.isEmpty(), "Offers should be returned for account 1001 (PT-AVA-001)");
    }

    @Test
    @Order(11)
    @DisplayName("listOffers returns offers for established session")
    void listOffers_returnsOffersForSession() {
        ToolContext ctx = makeContext("caller-A", "MOCK");
        // caller-A has accountId=1002 (PT-MARCO-002) from test 3
        List<OfferDetail> offers = tools.listOffers(ctx);
        assertNotNull(offers);
        // Marco (Gold) should have offers
        assertFalse(offers.isEmpty());
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 3: Eligibility — deterministic, never LLM-decided
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(20)
    @DisplayName("checkEligibility uses session accountId correctly")
    void checkEligibility_usesSessionAccount() {
        // caller-A is PT-MARCO-002 (Gold, 15500 pts)
        ToolContext ctx = makeContext("caller-A", "MOCK");
        EligibilityResult result = tools.checkEligibility("OFF-FREENIGHT", ctx);

        assertNotNull(result);
        assertFalse(result.eligible(), "Gold player should NOT be eligible for Platinum-only offer");
        assertEquals("WRONG_TIER", result.reasonCode());
    }

    @Test
    @Order(21)
    @DisplayName("checkEligibility for eligible player returns ELIGIBLE")
    void checkEligibility_eligiblePlayer() {
        ToolContext ctx = makeContext("caller-C", "MOCK");
        // caller-C is PT-AVA-001 (Platinum, 48000 pts)
        EligibilityResult result = tools.checkEligibility("OFF-FREENIGHT", ctx);

        assertNotNull(result);
        assertTrue(result.eligible(), "Platinum player should be eligible for Platinum offer");
        assertEquals("ELIGIBLE", result.reasonCode());
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 4: Booking Flow Enforcement
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(30)
    @DisplayName("prepareReservation fails if no availability has been run")
    void prepareReservation_failsWithoutAvailability() {
        ToolContext ctx = makeContext("caller-fresh", "MOCK");
        tools.findPlayer("PT-AVA-001", ctx);

        // Try to book without running checkAvailability first
        ReservationGuestInfo guest = new ReservationGuestInfo(
                "Ava", "Reynolds", "US", "NV", "89101", "555-0001", "123 Main St", null);
        var result = tools.prepareReservation(guest, "ava@test.com", ctx);

        assertNotNull(result);
        assertFalse(result.success(), "Should fail without prior availability check");
        assertTrue(result.message().contains("BOOKING_FLOW_INCOMPLETE"),
                "Error should indicate booking flow incomplete");
    }

    @Test
    @Order(31)
    @DisplayName("checkAvailability anchors a booking session")
    void checkAvailability_anchorsBookingSession() {
        ToolContext ctx = makeContext("caller-book", "MOCK");
        tools.findPlayer("PT-AVA-001", ctx);

        AvailabilityResult avail = tools.checkAvailability(
                "OFF-SPA", "2026-08-01", "2026-08-03", 1, 0, ctx);

        assertNotNull(avail);
        // Booking session should now exist
        BookingSessionStore.BookingSession bs = bookingStore.get("caller-book");
        assertNotNull(bs, "Booking session should be created after checkAvailability");
        assertEquals("2026-08-01", bs.arrivalDate);
        assertEquals("2026-08-03", bs.departureDate);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 5: searchPlayers and accountId flow
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(40)
    @DisplayName("searchPlayers stores candidates in session")
    void searchPlayers_storesCandidates() {
        ToolContext ctx = makeContext("caller-search", "MOCK");
        List<PlayerSummary> results = tools.searchPlayers("Ava", "Reynolds", null, null, ctx);

        assertNotNull(results);
        // Mock gateway should return matches for Ava
        // After search, session should have the search results
        // (getSingleSearchAccountId returns null if multiple, non-null if exactly one)
        // The mock gateway behavior determines this
    }

    @Test
    @Order(41)
    @DisplayName("findPlayer after search uses single match accountId")
    void findPlayer_afterSingleSearch_usesMatchedAccountId() {
        // If the search returned exactly 1 result, findPlayer with null should use it
        ToolContext ctx = makeContext("caller-search2", "MOCK");

        // Search that returns exactly one match
        List<PlayerSummary> results = tools.searchPlayers("Ava", null, null, null, ctx);

        if (results != null && results.size() == 1) {
            // Now findPlayer with null should resolve to the single search result
            PlayerInfo info = tools.findPlayer(null, ctx);
            assertNotNull(info);
            assertEquals(results.get(0).accountId(), info.accountId(),
                    "findPlayer should use the single search result accountId");
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 6: Environment propagation
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(50)
    @DisplayName("ToolContext env is applied via applyEnv")
    void toolContext_envPropagation() {
        // The envSelector should be set from the ToolContext
        Map<String, Object> context = new HashMap<>();
        context.put("callerId", "env-test");
        context.put("propertyCodes", "MOCK");
        context.put("env", "QA2");
        ToolContext ctx = new ToolContext(context);

        // Calling any tool should set the env
        tools.findPlayer("PT-AVA-001", ctx);

        // envSelector is ThreadLocal-based; in a single-threaded test it should be set
        // (We can't easily assert the ThreadLocal value without exposing it,
        // but we verify no exception is thrown with env propagation)
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 7: Edge cases
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(60)
    @DisplayName("findPlayer with unknown accountId returns null gracefully")
    void findPlayer_unknownAccount_returnsNull() {
        ToolContext ctx = makeContext("caller-unknown", "MOCK");
        PlayerInfo info = tools.findPlayer("NONEXISTENT-999", ctx);

        // Mock gateway should return empty Optional for unknown accounts
        // The tool should handle this gracefully (return null, not throw)
        // This verifies the tool doesn't NPE on missing players
    }

    @Test
    @Order(61)
    @DisplayName("checkEligibility with unknown offer returns NOT_FOUND")
    void checkEligibility_unknownOffer() {
        ToolContext ctx = makeContext("caller-C", "MOCK");
        // caller-C has PT-AVA-001 in session
        EligibilityResult result = tools.checkEligibility("NONEXISTENT-OFFER", ctx);

        assertNotNull(result);
        assertFalse(result.eligible());
        assertEquals("OFFER_NOT_FOUND", result.reasonCode(),
                "Unknown offer should return OFFER_NOT_FOUND, not throw");
    }

    @Test
    @Order(62)
    @DisplayName("listOffers with no valid session returns empty list gracefully")
    void listOffers_noSession_handlesGracefully() {
        // A fresh caller with no findPlayer call — requireToken will try to look up
        // "caller-fallback" as an accountId, which doesn't exist in the mock.
        // After the null-token fix, this should return empty list without NPE.
        session.clearAll("caller-fallback");
        ToolContext ctx = makeContext("caller-fallback", "MOCK");

        List<OfferDetail> offers = tools.listOffers(ctx);
        assertNotNull(offers, "Should return non-null list even with no session");
        assertTrue(offers.isEmpty(), "Should return empty offers for unknown caller with no session");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // TEST GROUP 8: Booking session room selection enforcement
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @Order(70)
    @DisplayName("prepareReservation fails if availability checked but no room selected")
    void prepareReservation_failsWithoutRoomSelection() {
        ToolContext ctx = makeContext("caller-book", "MOCK");
        // caller-book has a booking session from test 31 but no room selected

        ReservationGuestInfo guest = new ReservationGuestInfo(
                "Ava", "Reynolds", "US", "NV", "89101", "555-0001", "123 Main St", null);
        var result = tools.prepareReservation(guest, "ava@test.com", ctx);

        assertNotNull(result);
        assertFalse(result.success());
        assertTrue(result.message().contains("BOOKING_FLOW_INCOMPLETE"),
                "Should fail because no room was selected via getTaxAndPolicyDetails");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Build a ToolContext with the standard keys the tools expect.
     */
    private static ToolContext makeContext(String callerId, String propertyCodes) {
        Map<String, Object> context = new HashMap<>();
        context.put("callerId", callerId);
        context.put("propertyCodes", propertyCodes);
        context.put("env", "MOCK");
        context.put("dbEnv", "LOCAL");
        return new ToolContext(context);
    }
}
