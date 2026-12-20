package com.example.hotelai.output;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Looks for dollar amounts and ISO dates (2026-12-05) in a reply that appear nowhere in the text the
 * model was given: the tool results of this turn and the user's own message.
 *
 * It only reports. A reply is already on its way to the user by the time it is complete, and a total the
 * model added up itself is not in any tool result, so this will sometimes flag a correct answer.
 * Amounts are compared as numbers, so $129.00 matches 129 or 129.0 in a tool result.
 */
public final class AmountCheck {

    private static final Pattern REPLY_AMOUNT = Pattern.compile("\\$\\s?(\\d[\\d,]*(?:\\.\\d+)?)");
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");
    private static final Pattern ISO_DATE = Pattern.compile("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)");

    public record Findings(int unsupportedAmounts, int unsupportedDates) {
        public boolean any() {
            return unsupportedAmounts > 0 || unsupportedDates > 0;
        }
    }

    private AmountCheck() {
    }

    public static Findings check(String reply, String knownText) {
        if (reply == null || reply.isBlank()) {
            return new Findings(0, 0);
        }
        String known = knownText == null ? "" : knownText;

        Set<String> knownNumbers = new HashSet<>();
        Matcher numbers = NUMBER.matcher(known);
        while (numbers.find()) {
            String key = normalize(numbers.group());
            if (key != null) {
                knownNumbers.add(key);
            }
        }

        int amounts = 0;
        Matcher found = REPLY_AMOUNT.matcher(reply);
        while (found.find()) {
            String key = normalize(found.group(1));
            if (key != null && !knownNumbers.contains(key)) {
                amounts++;
            }
        }

        int dates = 0;
        Matcher isoDates = ISO_DATE.matcher(reply);
        while (isoDates.find()) {
            if (!known.contains(isoDates.group())) {
                dates++;
            }
        }
        return new Findings(amounts, dates);
    }

    private static String normalize(String number) {
        try {
            return new BigDecimal(number.replace(",", "")).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
