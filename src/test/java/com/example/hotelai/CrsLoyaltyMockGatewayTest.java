package com.example.hotelai;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.example.hotelai.loyalty.service.CrsLoyaltyMockGateway;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the DETERMINISTIC eligibility/reserve rules — the part the LLM must
 * never decide. No Spring context, no API key needed.
 */
class CrsLoyaltyMockGatewayTest {

    private final CrsLoyaltyMockGateway gw = new CrsLoyaltyMockGateway();

    @Test
    void platinumCanRedeemFreeNight() {
        EligibilityResult r = gw.checkEligibility("1001", "PT-AVA-001", null, "OFF-FREENIGHT");
        assertTrue(r.eligible());
        assertEquals("ELIGIBLE", r.reasonCode());
    }

    @Test
    void goldRejectedForPlatinumOnlyOffer() {
        EligibilityResult r = gw.checkEligibility("1002", "PT-MARCO-002", null, "OFF-FREENIGHT");
        assertFalse(r.eligible());
        assertEquals("WRONG_TIER", r.reasonCode());
    }

    @Test
    void silverRejectedForInsufficientPoints() {
        EligibilityResult r = gw.checkEligibility("1003", "PT-PRIYA-003", null, "OFF-SPA");
        assertFalse(r.eligible());
        assertEquals("INSUFFICIENT_POINTS", r.reasonCode()); // 4200 < 5000
    }


}
