package com.example.hotelai.output;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes payment card numbers and US social security numbers from model output.
 *
 * Card numbers must look like a card (13 to 19 digits, contiguous or grouped 4-4-4-4 / 4-6-5) AND pass
 * the Luhn check, so order numbers and ISO date ranges such as 2026-12-05 2026-12-08 are left alone.
 * Emails and phone numbers are deliberately not touched: the concierge legitimately shows a guest's
 * email when it prepares a booking.
 */
public final class OutputMasker {

    public static final String CARD_PLACEHOLDER = "[card number removed]";
    public static final String SSN_PLACEHOLDER = "[SSN removed]";

    private static final Pattern CARD = Pattern.compile(
            "(?<!\\d)(?:\\d{13,19}"
                    + "|\\d{4}(?:[ -]\\d{4}){2,3}(?:[ -]\\d{1,3})?"
                    + "|\\d{4}[ -]\\d{6}[ -]\\d{5})(?!\\d)");
    private static final Pattern SSN = Pattern.compile("(?<!\\d)\\d{3}-\\d{2}-\\d{4}(?!\\d)");

    public record Result(String text, int cards, int ssns) {
        public boolean changed() {
            return cards > 0 || ssns > 0;
        }
    }

    private OutputMasker() {
    }

    public static Result mask(String text) {
        if (text == null || text.isEmpty()) {
            return new Result(text, 0, 0);
        }
        int cards = 0;
        Matcher card = CARD.matcher(text);
        StringBuilder out = new StringBuilder();
        while (card.find()) {
            String digits = card.group().replaceAll("[^0-9]", "");
            boolean isCard = digits.length() >= 13 && digits.length() <= 19 && luhn(digits);
            card.appendReplacement(out, Matcher.quoteReplacement(isCard ? CARD_PLACEHOLDER : card.group()));
            if (isCard) {
                cards++;
            }
        }
        card.appendTail(out);

        int ssns = 0;
        Matcher ssn = SSN.matcher(out);
        StringBuilder out2 = new StringBuilder();
        while (ssn.find()) {
            ssn.appendReplacement(out2, Matcher.quoteReplacement(SSN_PLACEHOLDER));
            ssns++;
        }
        ssn.appendTail(out2);
        return new Result(out2.toString(), cards, ssns);
    }

    static boolean luhn(String digits) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }
}
