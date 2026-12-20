package com.example.hotelai.payment;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The payment method each conversation scope has added, held in memory for a short time.
 *
 * Keyed by the same server-derived scope as the booking session, so one browser session cannot read
 * another's. In memory only: it is gone after a restart or after the time limit, and the user adds it
 * again. The AI model never sees the token. {@code prepareReservation} reads it here.
 */
@Component
public class PaymentMethodStore {

    static final long TTL_MILLIS = 15 * 60 * 1000L;
    private static final int PRUNE_THRESHOLD = 1_000;

    private record Entry(PaymentMethod method, long expiresAt) {
    }

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    public PaymentMethodStore() {
        this(Clock.systemUTC());
    }

    PaymentMethodStore(Clock clock) {
        this.clock = clock;
    }

    public void put(String scope, PaymentMethod method) {
        if (entries.size() > PRUNE_THRESHOLD) {
            long now = clock.millis();
            entries.values().removeIf(e -> e.expiresAt() <= now);
        }
        entries.put(scope, new Entry(method, clock.millis() + TTL_MILLIS));
    }

    public Optional<PaymentMethod> get(String scope) {
        Entry entry = entries.get(scope);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expiresAt() <= clock.millis()) {
            entries.remove(scope, entry);
            return Optional.empty();
        }
        return Optional.of(entry.method());
    }

    public void clear(String scope) {
        entries.remove(scope);
    }
}
