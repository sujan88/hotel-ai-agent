package com.example.hotelai.payment;

/**
 * A card the user added with the page's payment form: the token the payment provider returned, plus the
 * last four digits and expiry for display. The card number itself never reaches this server.
 *
 * {@link #toString()} leaves the token out so it cannot end up in a log line.
 */
public record PaymentMethod(String token, String last4, String expMonth, String expYear) {

    @Override
    public String toString() {
        return "PaymentMethod[card ending " + last4 + "]";
    }
}
