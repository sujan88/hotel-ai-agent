package com.example.hotelai.payment;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentMethodStoreTest {

    private static class MutableClock extends Clock {
        long millis = 1_000_000;

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return this;
        }

        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        public long millis() {
            return millis;
        }
    }

    private static final PaymentMethod VISA = new PaymentMethod("tok_ABCDEFGH1234", "1111", "12", "2030");

    @Test
    void holdsAMethodPerScopeAndKeepsScopesApart() {
        PaymentMethodStore store = new PaymentMethodStore(new MutableClock());

        store.put("scope-a", VISA);

        assertEquals(VISA, store.get("scope-a").orElseThrow());
        assertTrue(store.get("scope-b").isEmpty());
    }

    @Test
    void forgetsAMethodAfterTheTimeLimit() {
        MutableClock clock = new MutableClock();
        PaymentMethodStore store = new PaymentMethodStore(clock);
        store.put("scope-a", VISA);

        clock.millis += PaymentMethodStore.TTL_MILLIS - 1;
        assertTrue(store.get("scope-a").isPresent());

        clock.millis += 1;
        assertTrue(store.get("scope-a").isEmpty());
    }

    @Test
    void clearRemovesTheMethodAndReplacingKeepsOnlyTheNewOne() {
        PaymentMethodStore store = new PaymentMethodStore(new MutableClock());
        store.put("scope-a", VISA);
        store.put("scope-a", new PaymentMethod("tok_ZZZZZZZZ9999", "4242", "01", "2031"));
        assertEquals("4242", store.get("scope-a").orElseThrow().last4());

        store.clear("scope-a");

        assertTrue(store.get("scope-a").isEmpty());
        store.clear("never-existed");   // no error
    }
}
