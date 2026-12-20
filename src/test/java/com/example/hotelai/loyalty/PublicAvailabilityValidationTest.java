package com.example.hotelai.loyalty;

import com.example.hotelai.loyalty.tool.LoyaltyConciergeTools;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Input rules for checkPublicAvailability: missing or bad input is bounced back to the user, not searched. */
class PublicAvailabilityValidationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 10);

    private static String validate(String arr, String dep, int adults, int children) {
        return LoyaltyConciergeTools.validateStay(arr, dep, adults, children, TODAY);
    }

    @Test
    void validStayPasses() {
        assertNull(validate("2026-05-15", "2026-05-17", 2, 1));
        assertNull(validate("2026-05-10", "2026-05-11", 1, 0));   // arriving today is fine
    }

    @Test
    void missingDatesAskTheUserInsteadOfGuessing() {
        assertTrue(validate(null, "2026-05-17", 1, 0).contains("Ask the user"));
        assertTrue(validate("2026-05-15", " ", 1, 0).contains("Ask the user"));
    }

    @Test
    void rejectsBadFormatPastDatesAndBackwardsRanges() {
        assertTrue(validate("15/05/2026", "2026-05-17", 1, 0).contains("YYYY-MM-DD"));
        assertTrue(validate("2026-05-01", "2026-05-03", 1, 0).contains("past"));
        assertTrue(validate("2026-05-15", "2026-05-15", 1, 0).contains("after the arrival"));
        assertTrue(validate("2026-05-15", "2026-05-14", 1, 0).contains("after the arrival"));
    }

    @Test
    void rejectsVeryLongStaysAndImplausibleGuestCounts() {
        assertTrue(validate("2026-05-15", "2026-07-15", 1, 0).contains("nights"));
        assertNull(validate("2026-05-15", "2026-06-14", 1, 0));   // exactly 30 nights
        assertTrue(validate("2026-05-15", "2026-05-17", 0, 0).contains("Guest counts"));
        assertTrue(validate("2026-05-15", "2026-05-17", 2, 11).contains("Guest counts"));
    }
}
