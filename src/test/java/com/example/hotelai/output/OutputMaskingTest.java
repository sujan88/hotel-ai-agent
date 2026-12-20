package com.example.hotelai.output;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutputMaskingTest {

    // 4111 1111 1111 1111 is the standard Visa test number; 378282246310005 is an Amex test number.
    private static final String VISA = "4111 1111 1111 1111";

    @Test
    void masksCardNumbersInEveryCommonFormat() {
        assertEquals("Card [card number removed] ok", OutputMasker.mask("Card " + VISA + " ok").text());
        assertEquals("[card number removed]", OutputMasker.mask("4111-1111-1111-1111").text());
        assertEquals("[card number removed]", OutputMasker.mask("4111111111111111").text());
        assertEquals("[card number removed]", OutputMasker.mask("3782 822463 10005").text());
        assertEquals(2, OutputMasker.mask(VISA + " and 5500 0000 0000 0004").cards());
    }

    @Test
    void leavesNumbersThatAreNotCardsAlone() {
        // 16 digits that fail the Luhn check
        assertEquals("4111 1111 1111 1112", OutputMasker.mask("4111 1111 1111 1112").text());
        // an ISO date range must not look like a card, even when written without " to "
        String dates = "Stay 2026-12-05 2026-12-08 total 1234.50";
        assertEquals(dates, OutputMasker.mask(dates).text());
        String shortIds = "Account 1111, order 48213, last four 1111, phone 702-555-0100";
        assertEquals(shortIds, OutputMasker.mask(shortIds).text());
        assertFalse(OutputMasker.mask("Account 1111").changed());
    }

    @Test
    void masksSocialSecurityNumbers() {
        OutputMasker.Result r = OutputMasker.mask("SSN 123-45-6789 on file");
        assertEquals("SSN [SSN removed] on file", r.text());
        assertEquals(1, r.ssns());
    }

    @Test
    void doesNotTouchEmails() {
        String text = "Send to guest@example.com";
        assertEquals(text, OutputMasker.mask(text).text());
    }

    @Test
    void streamingMaskerCatchesACardSplitAtEveryPossiblePosition() {
        String text = "Your card on file is " + VISA + ", expiring soon. Thank you for staying with us at the resort.";
        String expected = OutputMasker.mask(text).text();
        for (int cut = 1; cut < text.length(); cut++) {
            StreamingMasker masker = new StreamingMasker();
            String out = masker.push(text.substring(0, cut)) + masker.push(text.substring(cut)) + masker.finish();
            assertEquals(expected, out, "split at " + cut);
            assertFalse(out.contains("4111"), "split at " + cut);
            assertEquals(1, masker.cardsMasked(), "split at " + cut);
        }
    }

    @Test
    void streamingMaskerCatchesACardSplitIntoSmallPieces() {
        String text = "Card: " + VISA + " is the one.";
        StreamingMasker masker = new StreamingMasker();
        StringBuilder out = new StringBuilder();
        for (String piece : chunks(text, 3)) {
            out.append(masker.push(piece));
        }
        out.append(masker.finish());
        assertEquals("Card: [card number removed] is the one.", out.toString());
    }

    @Test
    void streamingMaskerSendsTextOnProgressivelyAndReleasesEverythingAtTheEnd() {
        String text = "x".repeat(300);
        StreamingMasker masker = new StreamingMasker();
        StringBuilder out = new StringBuilder();
        int sentBeforeEnd = 0;
        for (String piece : chunks(text, 5)) {
            out.append(masker.push(piece));
        }
        sentBeforeEnd = out.length();
        out.append(masker.finish());
        assertEquals(text, out.toString());
        assertTrue(sentBeforeEnd >= 300 - StreamingMasker.HOLD, "only the last " + StreamingMasker.HOLD + " characters are held");
        assertTrue(sentBeforeEnd < 300, "the tail is held until the end");
    }

    @Test
    void amountCheckComparesNumbersNotText() {
        String tools = "{\"nightlyRate\":129.0,\"total\":1234.5,\"arrival\":\"2026-12-05\"}";
        AmountCheck.Findings ok = AmountCheck.check("Rate $129.00, total $1,234.50 arriving 2026-12-05.", tools);
        assertFalse(ok.any());

        AmountCheck.Findings bad = AmountCheck.check("Rate $99.00 arriving 2026-12-09.", tools);
        assertEquals(1, bad.unsupportedAmounts());
        assertEquals(1, bad.unsupportedDates());
    }

    @Test
    void amountCheckAcceptsFiguresTheUserGaveAndIgnoresRepliesWithNoFigures() {
        assertFalse(AmountCheck.check("Under $200 you have two options.", "user said under 200").any());
        assertFalse(AmountCheck.check("Happy to help with your stay.", "").any());
        assertFalse(AmountCheck.check(null, null).any());
    }

    private static List<String> chunks(String text, int size) {
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < text.length(); i += size) {
            pieces.add(text.substring(i, Math.min(text.length(), i + size)));
        }
        return pieces;
    }
}
