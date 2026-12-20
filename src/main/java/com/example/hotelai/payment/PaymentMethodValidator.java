package com.example.hotelai.payment;

import com.example.hotelai.output.OutputMasker;

import java.time.Clock;
import java.time.YearMonth;
import java.util.regex.Pattern;

/**
 * Checks a payment method sent by the browser before it is stored. Throws {@link IllegalArgumentException}
 * with a message that is safe to show to the user.
 *
 * The token must look like a provider token. A value that is a valid card number is refused, so a card
 * number sent by mistake (or on purpose) is never stored or forwarded.
 */
public final class PaymentMethodValidator {

    /** Tokens made by the local mock tokenizer start with this. Only accepted when the mock tokenizer is on. */
    public static final String MOCK_PREFIX = "mock_";

    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_.:-]{8,256}");
    private static final Pattern LAST4 = Pattern.compile("[0-9]{4}");
    private static final int MAX_YEARS_AHEAD = 20;

    private PaymentMethodValidator() {
    }

    /**
     * @param tokenizer the configured tokenizer: "none", "mock", or the name of a real payment provider
     * @return the method with a trimmed token, a two-digit month and a four-digit year
     */
    public static PaymentMethod validate(PaymentMethod input, String tokenizer, Clock clock) {
        if (input == null) {
            throw new IllegalArgumentException("Payment details are required.");
        }
        String token = input.token() == null ? "" : input.token().strip();
        if (!TOKEN.matcher(token).matches()) {
            throw new IllegalArgumentException("The payment token is missing or has an unsupported format.");
        }
        if (OutputMasker.mask(token).cards() > 0) {
            throw new IllegalArgumentException(
                    "That looks like a card number. Send the token from the payment provider, never the card number.");
        }
        if (token.startsWith(MOCK_PREFIX) && !"mock".equals(tokenizer)) {
            throw new IllegalArgumentException("Mock payment tokens are not accepted by this deployment.");
        }
        if (input.last4() == null || !LAST4.matcher(input.last4()).matches()) {
            throw new IllegalArgumentException("Exactly four card digits are required.");
        }

        int month;
        int year;
        try {
            month = Integer.parseInt(input.expMonth().strip());
            year = Integer.parseInt(input.expYear().strip());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("A valid card expiry month and year are required.");
        }
        YearMonth now = YearMonth.now(clock);
        if (month < 1 || month > 12 || year < now.getYear() || year > now.getYear() + MAX_YEARS_AHEAD
                || YearMonth.of(year, month).isBefore(now)) {
            throw new IllegalArgumentException("A valid, unexpired card expiry month and year are required.");
        }
        return new PaymentMethod(token, input.last4(), String.format("%02d", month), String.valueOf(year));
    }
}
