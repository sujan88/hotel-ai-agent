package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.security.*;
import java.time.*;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Drafts are immutable; the database claim precedes every downstream booking attempt. */
@Service
public class BookingConfirmationService {
    public record Draft(String id, String scope, String revision, String env, String playerId,
            String propertyCode, String offerCode, String currency, String arrivalDate, String departureDate,
            int adults, int children, String roomCode, String ratePlanCode,
            List<TaxNightlyRate> nightlyRates, TaxAndPolicyResult policy,
            ReservationGuestInfo guest, ReservationBillingDetails billing, String email,
            String playerToken) {}
    public record Prepared(boolean success, String message, String draftId) {}
    public record Review(String draftId, String confirmationToken, Instant expiresAt,
            String propertyCode, String roomCode, String ratePlanCode, String currency, String arrivalDate,
            String departureDate, int adults, int children, ReservationGuestInfo guest,
            String email, String cardLastFour, double roomTotal, TaxAndPolicyResult policy) {}
    private record Row(Draft draft, byte[] tokenHash, Instant expires, String status, String result) {}
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final BookingSessionStore bookings;
    private final LoyaltyTokenSession players;
    private final LoyaltyGateway gateway;
    private final LoyaltyEnvSelector environments;
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private BookingAuditLog audit;
    static final String NOT_BOOKED = "Nothing was booked: the reservation system rejected the request. You can prepare it again.";

    @org.springframework.beans.factory.annotation.Autowired
    public BookingConfirmationService(JdbcTemplate jdbc, ObjectMapper mapper, BookingSessionStore bookings,
            LoyaltyTokenSession players, LoyaltyGateway gateway, LoyaltyEnvSelector environments) {
        this(jdbc, mapper, bookings, players, gateway, environments, Clock.systemUTC());
    }
    BookingConfirmationService(JdbcTemplate jdbc, ObjectMapper mapper, BookingSessionStore bookings,
            LoyaltyTokenSession players, LoyaltyGateway gateway, LoyaltyEnvSelector environments, Clock clock) {
        this.jdbc = jdbc; this.mapper = mapper; this.bookings = bookings; this.players = players;
        this.gateway = gateway; this.environments = environments; this.clock = clock;
        jdbc.execute("CREATE TABLE IF NOT EXISTS booking_confirmation (id VARCHAR(36) PRIMARY KEY, scope VARCHAR(128) NOT NULL, payload CLOB, token_hash VARCHAR(64), expires BIGINT NOT NULL, status VARCHAR(20) NOT NULL, result CLOB)");
        jdbc.execute("ALTER TABLE booking_confirmation ADD COLUMN IF NOT EXISTS recon CLOB");
    }
    public Prepared prepare(String scope, String env, ReservationGuestInfo guest,
            ReservationBillingDetails billing, String email) {
        synchronized (bookings) {
            if (hasUnresolved(scope)) return new Prepared(false, "BOOKING_ATTEMPT_UNRESOLVED: An earlier booking attempt in this conversation has an unknown outcome. Do not prepare another one. Tell the guest plainly, offer lookupReservations to check whether it was created, and suggest starting a New session only if the guest confirms it was not.", null);
            var s = bookings.get(scope);
            if (s == null || !s.hasRoomSelection()) return new Prepared(false, "BOOKING_FLOW_INCOMPLETE: Select a room and retrieve taxes and policies first.", null);
            if (s.selectedCurrency == null || s.selectedCurrency.isBlank())
                return new Prepared(false, "Refresh availability: the selected rate has no currency.", null);
            if (billing == null || billing.cardNumber() == null || !billing.cardNumber().matches("[0-9]{4}")
                    || billing.creditCardToken() == null || billing.creditCardToken().isBlank())
                return new Prepared(false, "A payment token and exactly four card digits are required.", null);
            try {
                var expiry = YearMonth.of(Integer.parseInt(billing.cardExpYear()), Integer.parseInt(billing.cardExpMonth()));
                if (expiry.isBefore(YearMonth.now(clock))) throw new IllegalArgumentException();
            } catch (RuntimeException ex) { return new Prepared(false, "A valid, unexpired card expiry month/year is required.", null); }
            // Do not authorize a quote obtained for different dates, property, or room.
            var p = s.lastTaxAndPolicy;
            if (!Objects.equals(p.propertyCode(), s.propertyCode) || !Objects.equals(p.roomCode(), s.selectedRoomCode)
                    || !Objects.equals(p.arrivalDate(), s.arrivalDate) || !Objects.equals(p.departureDate(), s.departureDate))
                return new Prepared(false, "BOOKING_FLOW_INCOMPLETE: Refresh taxes and policies for the selected stay.", null);
            String id = UUID.randomUUID().toString();
            var policy = new TaxAndPolicyResult(p.success(), p.message(), p.propertyCode(), p.roomCode(), p.arrivalDate(),
                    p.departureDate(), p.depositAmount(), p.depositAmountType(), p.taxBreakdown() == null ? List.of() : List.copyOf(p.taxBreakdown()),
                    p.policyCode(), p.cancelDescription(), p.checkInTime(), p.checkOutTime(), p.showTaxBreakdown(), p.totalTax());
            var draft = new Draft(id, scope, s.revision, env, players.getAccountId(scope), s.propertyCode,
                    s.selectedOfferCode, s.selectedCurrency, s.arrivalDate, s.departureDate, s.numberOfAdults, s.numberOfChildren,
                    s.selectedRoomCode, s.selectedRatePlanCode, List.copyOf(s.selectedNightlyRates), policy,
                    guest, billing, email, players.getToken(scope));
            jdbc.update("DELETE FROM booking_confirmation WHERE status = 'PENDING' AND (scope = ? OR expires < ?)", scope, clock.millis());
            jdbc.update("INSERT INTO booking_confirmation (id,scope,payload,expires,status) VALUES (?,?,?,?, 'PENDING')",
                    id, scope, json(draft), clock.instant().plusSeconds(300).toEpochMilli());
            return new Prepared(true, "Ready for review. Use the application's Confirm booking button; no reservation has been made.", id);
        }
    }
    /** Only the browser endpoint calls this. Tokens are never returned to AI tools. */
    public Review review(String scope) {
        var ids = jdbc.queryForList("SELECT id FROM booking_confirmation WHERE scope = ? AND status = 'PENDING' AND expires > ?", String.class, scope, clock.millis());
        if (ids.isEmpty()) return null;
        Row row = load(ids.get(0), scope);
        synchronized (bookings) { requireCurrent(row.draft); }
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        if (jdbc.update("UPDATE booking_confirmation SET token_hash = ? WHERE id = ? AND status = 'PENDING'", hash(token), row.draft.id) != 1)
            throw error(HttpStatus.CONFLICT, "Booking already submitted");
        var d = row.draft;
        return new Review(d.id, token, row.expires, d.propertyCode, d.roomCode, d.ratePlanCode, d.currency,
                d.arrivalDate, d.departureDate, d.adults, d.children, d.guest, d.email, d.billing.cardNumber(),
                d.nightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum(), d.policy);
    }
    /** Optional: tests that do not care about auditing skip it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditLog(BookingAuditLog audit) { this.audit = audit; }

    /** Current state of a draft in this scope, or null when it does not exist. */
    String statusOf(String scope, String id) {
        var rows = jdbc.queryForList("SELECT status FROM booking_confirmation WHERE id = ? AND scope = ?", String.class, id, scope);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public NewReservationResult confirm(String scope, String id, String token) {
        return audited("CONFIRM", scope, id, () -> doConfirm(scope, id, token));
    }

    private <T> T audited(String action, String scope, String id, java.util.function.Supplier<T> work) {
        long started = System.nanoTime();
        int http = 200;
        try {
            return work.get();
        } catch (ResponseStatusException ex) {
            http = ex.getStatusCode().value();
            throw ex;
        } catch (RuntimeException ex) {
            http = 500;
            throw ex;
        } finally {
            if (audit != null) audit.record(action, id, scope, http, statusOf(scope, id), (System.nanoTime() - started) / 1_000_000);
        }
    }

    private NewReservationResult doConfirm(String scope, String id, String token) {
        Row row = load(id, scope);
        if (token == null || token.length() > 128 || row.tokenHash == null
                || !MessageDigest.isEqual(row.tokenHash, digest(token))) throw error(HttpStatus.FORBIDDEN, "Invalid confirmation token");
        if ("SUCCEEDED".equals(row.status)) return read(row.result, NewReservationResult.class);
        if ("FAILED".equals(row.status)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, NOT_BOOKED);
        if (!"PENDING".equals(row.status)) throw error(HttpStatus.CONFLICT, "Booking outcome requires review; do not submit another reservation");
        var d = row.draft;
        synchronized (bookings) {
            if (!clock.instant().isBefore(row.expires)) throw error(HttpStatus.GONE, "Confirmation expired; prepare a new draft");
            requireCurrent(d);
            if (jdbc.update("UPDATE booking_confirmation SET status = 'PROCESSING', payload = NULL WHERE id = ? AND status = 'PENDING' AND token_hash = ? AND expires > ?",
                    id, hash(token), clock.millis()) != 1) throw error(HttpStatus.CONFLICT, "Booking already submitted");
        }
        NewReservationResult result = null;
        List<String> baseline = null;
        try {
            environments.set(d.env);
            var p = d.policy;
            // CRS has no idempotency key, so remember what the guest already had. After an unknown
            // outcome, a booking that is new compared with this list is the one we attempted.
            baseline = baselineOf(d);
            result = gateway.createReservation(d.propertyCode, d.offerCode, d.arrivalDate, d.departureDate,
                    d.adults, d.children, p.policyCode(), d.roomCode, d.ratePlanCode, d.nightlyRates,
                    p.totalTax(), p.taxBreakdown(), d.guest, d.billing, d.email, d.playerToken);
        } catch (RuntimeException ex) {
            result = null; // outcome unknown: CRS may have saved the booking before the failure
        } finally { environments.clear(); }
        // Only an answer that proves nothing was booked may release the hold. Timeouts, 5xx and
        // empty answers stay UNKNOWN because CRS may have accepted the reservation.
        String state = result != null && result.success() ? "SUCCEEDED"
                : result != null && result.definitelyNotBooked() ? "FAILED" : "UNKNOWN";
        jdbc.update("UPDATE booking_confirmation SET status = ?, result = ?, payload = NULL WHERE id = ?", state, json(result), id);
        if ("UNKNOWN".equals(state)) {
            double total = d.nightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum() + d.policy.totalTax();
            var recon = new Recon(d.revision, d.env, d.propertyCode, d.guest.firstName(), d.guest.lastName(),
                    d.arrivalDate, d.departureDate, d.adults, d.children, total,
                    d.policy.checkInTime(), d.policy.checkOutTime(), baseline);
            jdbc.update("UPDATE booking_confirmation SET recon = ? WHERE id = ?", json(recon), id);
        }
        if ("FAILED".equals(state)) throw error(HttpStatus.UNPROCESSABLE_ENTITY, NOT_BOOKED);
        if (!"SUCCEEDED".equals(state)) throw error(HttpStatus.CONFLICT, "Booking outcome is unknown. Check reservations before trying again.");
        synchronized (bookings) {
            var current = bookings.get(scope);
            if (current != null && Objects.equals(current.revision, d.revision)) bookings.clear(scope);
        }
        return result;
    }
    /** What is needed to find out later whether an unknown attempt reached CRS. Deleted once resolved. */
    record Recon(String revision, String env, String propertyCode, String firstName, String lastName,
            String arrival, String departure, int adults, int children, double total,
            String checkIn, String checkOut, List<String> baseline) {}
    /** BOOKED: a new reservation was found. NOT_FOUND: nothing new. AMBIGUOUS: several new. UNAVAILABLE: cannot compare. */
    public record Reconciliation(String outcome, String message, NewReservationResult result) {}

    /**
     * A failed baseline must never stop the booking; it only disables automatic checking later.
     * The first CRS search after a cold start can be slow enough to time out, so one retry is made.
     */
    private List<String> baselineOf(Draft d) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                List<String> codes = codes(lookup(d.propertyCode, d.guest.firstName(), d.guest.lastName(), d.arrivalDate, d.departureDate));
                if (codes != null) return codes;
            } catch (RuntimeException ex) { /* try once more, then give up */ }
        }
        return null;
    }
    private ReservationLookupResult lookup(String property, String first, String last, String arrival, String departure) {
        return gateway.lookupReservations(property, null, first, last, null, arrival, arrival, departure, departure);
    }
    private static List<String> codes(ReservationLookupResult r) {
        if (r == null || !r.success() || r.reservations() == null) return null;
        return r.reservations().stream().map(x -> x.confirmationCode() != null ? x.confirmationCode() : x.reservationId())
                .filter(Objects::nonNull).toList();
    }

    /** Compares CRS now with the list taken before the attempt. Only a single new reservation counts as booked. */
    public Reconciliation reconcile(String scope, String id) {
        return audited("RECONCILE", scope, id, () -> doReconcile(scope, id));
    }
    private Reconciliation doReconcile(String scope, String id) {
        var rows = jdbc.queryForList("SELECT status, recon, result FROM booking_confirmation WHERE id = ? AND scope = ?", id, scope);
        if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND, "Booking draft not found");
        String status = String.valueOf(rows.get(0).get("STATUS"));
        if ("SUCCEEDED".equals(status))
            return new Reconciliation("BOOKED", "This booking is already confirmed.", read((String) rows.get(0).get("RESULT"), NewReservationResult.class));
        if (!"UNKNOWN".equals(status)) throw error(HttpStatus.CONFLICT, "This booking has no unknown outcome to check");
        String raw = (String) rows.get(0).get("RECON");
        Recon r = raw == null ? null : read(raw, Recon.class);
        if (r == null || r.baseline() == null)
            return new Reconciliation("UNAVAILABLE", "This attempt cannot be compared automatically. Check the reservation system directly.", null);
        List<ReservationSummary> now;
        try {
            environments.set(r.env());
            var found = lookup(r.propertyCode(), r.firstName(), r.lastName(), r.arrival(), r.departure());
            now = codes(found) == null ? null : found.reservations();
        } catch (RuntimeException ex) { now = null; } finally { environments.clear(); }
        if (now == null) return new Reconciliation("UNAVAILABLE", "The reservation system could not be checked right now. Try again shortly.", null);
        var fresh = now.stream().filter(x -> {
            String key = x.confirmationCode() != null ? x.confirmationCode() : x.reservationId();
            return key != null && !r.baseline().contains(key);
        }).toList();
        if (fresh.isEmpty()) return new Reconciliation("NOT_FOUND", "No new reservation was found for this guest and stay.", null);
        if (fresh.size() > 1) return new Reconciliation("AMBIGUOUS", "More than one new reservation was found. Check the reservation system directly.", null);
        var f = fresh.get(0);
        Long resId = null;
        try { resId = f.reservationId() == null ? null : Long.valueOf(f.reservationId()); } catch (NumberFormatException ignored) { }
        var result = new NewReservationResult(true, "Reservation found after an unconfirmed attempt", f.confirmationCode(),
                f.masterConfirmationCode(), resId, f.status(), r.propertyCode(), f.propertyName(), null,
                r.arrival(), r.departure(), r.checkIn(), r.checkOut(), r.adults(), r.children(),
                f.firstName(), f.lastName(), f.email(), r.total(), 0, null);
        // Atomic: two concurrent checks cannot both settle the draft.
        if (jdbc.update("UPDATE booking_confirmation SET status = 'SUCCEEDED', result = ?, recon = NULL WHERE id = ? AND scope = ? AND status = 'UNKNOWN'",
                json(result), id, scope) != 1) throw error(HttpStatus.CONFLICT, "Booking state changed; check again");
        synchronized (bookings) {
            var current = bookings.get(scope);
            if (current != null && Objects.equals(current.revision, r.revision())) bookings.clear(scope);
        }
        return new Reconciliation("BOOKED", "A matching reservation was found and linked to this booking.", result);
    }

    /** The guest has verified that nothing was booked. Releases the hold so a new draft can be prepared. */
    public void release(String scope, String id) {
        audited("RELEASE", scope, id, () -> {
            if (jdbc.update("UPDATE booking_confirmation SET status = 'FAILED', recon = NULL WHERE id = ? AND scope = ? AND status = 'UNKNOWN'", id, scope) != 1)
                throw error(HttpStatus.CONFLICT, "This booking has no unknown outcome to release");
            return null;
        });
    }

    private void requireCurrent(Draft d) {
        var s = bookings.get(d.scope);
        if (s == null || !Objects.equals(s.revision, d.revision) || !Objects.equals(players.getAccountId(d.scope), d.playerId))
            throw error(HttpStatus.CONFLICT, "Booking details changed; prepare a new draft");
        if (hasUnresolved(d.scope)) throw error(HttpStatus.CONFLICT, "An earlier booking requires reconciliation before continuing");
    }
    private boolean hasUnresolved(String scope) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM booking_confirmation WHERE scope = ? AND status IN ('PROCESSING','UNKNOWN')", Integer.class, scope);
        return count != null && count > 0;
    }
    private Row load(String id, String scope) {
        var rows = jdbc.query("SELECT * FROM booking_confirmation WHERE id = ? AND scope = ?", (rs,n) -> new Row(
                rs.getString("payload") == null ? null : read(rs.getString("payload"), Draft.class),
                rs.getString("token_hash") == null ? null : HexFormat.of().parseHex(rs.getString("token_hash")),
                Instant.ofEpochMilli(rs.getLong("expires")), rs.getString("status"), rs.getString("result")), id, scope);
        if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND, "Booking draft not found");
        return rows.get(0);
    }
    private static byte[] digest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static String hash(String value) { return HexFormat.of().formatHex(digest(value)); }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); } catch (Exception ex) { throw new IllegalStateException("Cannot save booking", ex); }
    }
    private <T> T read(String value, Class<T> type) {
        try { return mapper.readValue(value, type); } catch (Exception ex) { throw new IllegalStateException("Cannot load booking", ex); }
    }
    private static ResponseStatusException error(HttpStatus status, String message) { return new ResponseStatusException(status, message); }
}
