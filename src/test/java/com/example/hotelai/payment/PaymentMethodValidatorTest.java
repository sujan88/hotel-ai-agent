package com.example.hotelai.payment;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentMethodValidatorTest {

    private static final Clock DEC_2026 = Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);

    private static PaymentMethod method(String token, String last4, String month, String year) {
        return new PaymentMethod(token, last4, month, year);
    }

    private static String rejected(PaymentMethod m, String tokenizer) {
        return assertThrows(IllegalArgumentException.class,
                () -> PaymentMethodValidator.validate(m, tokenizer, DEC_2026)).getMessage();
    }

    @Test
    void acceptsAProviderTokenAndNormalizesTheExpiry() {
        PaymentMethod ok = PaymentMethodValidator.validate(
                method("  tok_ABCDEFGH1234  ", "1111", "1", "2030"), "stripe", DEC_2026);

        assertEquals("tok_ABCDEFGH1234", ok.token());
        assertEquals("01", ok.expMonth());
        assertEquals("2030", ok.expYear());
        assertEquals("1111", ok.last4());
    }

    @Test
    void theCurrentMonthIsStillValidButLastMonthIsNot() {
        PaymentMethodValidator.validate(method("tok_ABCDEFGH1234", "1111", "12", "2026"), "stripe", DEC_2026);
        assertTrue(rejected(method("tok_ABCDEFGH1234", "1111", "11", "2026"), "stripe").contains("unexpired"));
    }

    @Test
    void refusesACardNumberInPlaceOfAToken() {
        for (String pan : new String[]{"4111111111111111", "5500000000000004", "378282246310005"}) {
            String message = rejected(method(pan, "1111", "12", "2030"), "mock");
            assertTrue(message.contains("card number"), message);
        }
    }

    @Test
    void aLongDigitStringThatIsNotACardNumberIsJustAToken() {
        // fails the Luhn check, so it is not treated as a card number
        PaymentMethodValidator.validate(method("4111111111111112", "1111", "12", "2030"), "stripe", DEC_2026);
    }

    @Test
    void mockTokensAreOnlyAcceptedWhenTheMockTokenizerIsOn() {
        PaymentMethodValidator.validate(method("mock_0123456789abcdef", "1111", "12", "2030"), "mock", DEC_2026);

        String message = rejected(method("mock_0123456789abcdef", "1111", "12", "2030"), "stripe");
        assertTrue(message.contains("Mock"), message);
        assertFalse(rejected(method("mock_0123456789abcdef", "1111", "12", "2030"), "none").isBlank());
    }

    @Test
    void refusesMalformedTokens() {
        for (String token : new String[]{null, "", "short", "has space in it", "bad<script>1234", "x".repeat(257)}) {
            assertTrue(rejected(method(token, "1111", "12", "2030"), "mock").contains("token"), String.valueOf(token));
        }
    }

    @Test
    void requiresExactlyFourDigitsForDisplay() {
        for (String last4 : new String[]{null, "", "111", "11111", "11a1", "1 11"}) {
            assertTrue(rejected(method("tok_ABCDEFGH1234", last4, "12", "2030"), "mock").contains("four"), String.valueOf(last4));
        }
    }

    @Test
    void refusesBadExpiryValues() {
        String[][] bad = {{"0", "2030"}, {"13", "2030"}, {"ab", "2030"}, {null, "2030"}, {"12", null}, {"12", "2060"}, {"12", "1999"}};
        for (String[] b : bad) {
            assertTrue(rejected(method("tok_ABCDEFGH1234", "1111", b[0], b[1]), "mock").contains("expir"),
                    b[0] + "/" + b[1]);
        }
    }

    @Test
    void nullInputIsRefused() {
        assertTrue(rejected(null, "mock").contains("required"));
    }

    @Test
    void toStringNeverContainsTheToken() {
        PaymentMethod m = method("tok_SECRETSECRET99", "1111", "12", "2030");
        assertFalse(m.toString().contains("SECRET"), m.toString());
        assertTrue(m.toString().contains("1111"));
    }
}
