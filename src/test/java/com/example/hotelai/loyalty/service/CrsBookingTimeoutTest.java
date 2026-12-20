package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** A slow newReservation answer must end as an unknown outcome, never as "not booked". */
class CrsBookingTimeoutTest {
    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();
    private volatile long delayMs;
    private volatile String body = "[]";

    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/demo/newReservation.json", ex -> {
            hits.incrementAndGet();
            try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { }
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            try {
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, out.length);
                ex.getResponseBody().write(out);
            } catch (java.io.IOException clientGone) { /* the client gave up, as intended */ }
            finally { ex.close(); }
        });
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }

    private NewReservationResult book(int readTimeoutMs) {
        var env = new LoyaltyEnvSelector() {
            @Override public String currentBaseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        };
        var client = new CrsLoyaltyQaClient(env, "1111", "HOTEL", 2000, readTimeoutMs, readTimeoutMs);
        return client.createReservation("HOTEL", null, "2027-01-01", "2027-01-02", 2, 0, "FLEX", "KING", "BAR",
                List.of(new TaxNightlyRate("2027-01-01", 100, false)), 10, List.of(),
                new ReservationGuestInfo("Ava", "Reynolds", "US", "NV", "89101", "5550001", "1 Main St", null),
                new ReservationBillingDetails("1234", "payment-reference", "12", "2035"), "ava@example.com", "token");
    }

    @Test void answerSlowerThanTheLimitIsUnknownNotRefused() {
        delayMs = 1500;
        long started = System.nanoTime();
        var result = book(300);
        long tookMs = (System.nanoTime() - started) / 1_000_000;
        assertFalse(result.success());
        assertFalse(result.definitelyNotBooked(), "CRS may still save the booking, so the outcome must stay UNKNOWN");
        assertTrue(tookMs < 1200, "the call must stop at the limit, took " + tookMs + " ms");
        assertEquals(1, hits.get());
    }
    @Test void answerWithinTheLimitIsReadNormally() {
        delayMs = 0;
        body = "[{\"status\":{\"success\":false,\"status_text\":\"No inventory\"}}]";
        var result = book(2000);
        assertFalse(result.success());
        assertTrue(result.definitelyNotBooked());
    }
    @Test void aSlowReservationSearchIsAFailedLookupSoTheBookingCanStillProceed() {
        server.createContext("/demo/reservations.json", ex -> {
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
            try { ex.sendResponseHeaders(200, -1); } catch (java.io.IOException gone) { }
            finally { ex.close(); }
        });
        var env = new LoyaltyEnvSelector() {
            @Override public String currentBaseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        };
        var client = new CrsLoyaltyQaClient(env, "1111", "HOTEL", 2000, 300, 300);
        long started = System.nanoTime();
        var found = client.lookupReservations("HOTEL", null, "Ava", "Reynolds", null, "2027-01-01", "2027-01-01", "2027-01-02", "2027-01-02");
        assertFalse(found.success());
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1200);
    }
    @Test void reservationSearchSendsTheAuthorizationHeaderCrsRequires() {
        var seen = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/demo/reservations.json", ex -> {
            seen.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] out = "{\"status\":{\"success\":true},\"data\":[{\"confirmationCode\":\"CEN1\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length); ex.getResponseBody().write(out); ex.close();
        });
        var env = new LoyaltyEnvSelector() {
            @Override public String currentBaseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
        };
        var found = new CrsLoyaltyQaClient(env, "1111", "HOTEL", 2000, 2000, 2000)
                .lookupReservations("HOTEL", null, "Ava", "Reynolds", null, null, null, null, null);
        assertNotNull(seen.get(), "CRS answers 401 without an Authorization header");
        assertTrue(found.success());
        assertEquals("CEN1", found.reservations().get(0).confirmationCode());
    }
    @Test void zeroDisablesTheLimit() {
        delayMs = 600;
        body = "[{\"status\":{\"success\":false,\"status_text\":\"No inventory\"}}]";
        assertTrue(book(0).definitelyNotBooked(), "with no limit the slow answer is still read");
    }
}
