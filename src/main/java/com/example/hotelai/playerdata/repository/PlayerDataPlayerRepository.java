package com.example.hotelai.playerdata.repository;

import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Read-only access to the PlayerData MySQL database (hotel_demo).
 *
 * Table/column names are sourced directly from the HBM mappings in playerdata_java11:
 *
 *   reservation          → guestAccountId is the loyalty/player accountId
 *   roomres              → links back to reservation; holds firstName/lastName/email
 *   guest_reservation_pref → per-reservation preference answers
 *   guest_pref_question  → question metadata (category, code, text)
 *   guest_info           → alternative accountId lookup via tRNumber / loyaltyNumber
 *
 * All reads are SELECT-only. No writes to the PlayerData DB.
 * PII (name, email) is masked before being returned.
 */
@Repository
public class PlayerDataPlayerRepository {

    private static final Logger log = LoggerFactory.getLogger(PlayerDataPlayerRepository.class);

    // Max reservations to scan per accountId lookup (keeps queries fast)
    private static final int MAX_RESERVATIONS = 20;

    private final JdbcTemplate jdbc;

    public PlayerDataPlayerRepository(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ── Preference profile by guestAccountId ─────────────────────────────────

    /**
     * Full preference profile for a player identified by reservation.guestAccountId.
     *
     * Scans up to {@value MAX_RESERVATIONS} most recent reservations and aggregates
     * all guest_reservation_pref rows, de-duplicating by (category, questionCode) —
     * most recent answer wins.
     */
    public Optional<PlayerPreferenceSummary> getPreferenceSummary(String accountId) {
        log.debug("getPreferenceSummary accountId={}", accountId);

        // Step 1: get the player's recent reservations
        String resSql = """
                SELECT r.reservationId, r.propertyId, rr.firstName, rr.lastName, rr.email
                FROM reservation r
                JOIN roomres rr ON rr.reservationId = r.reservationId
                WHERE r.guestAccountId = ?
                  AND rr.isCancelled = 0
                ORDER BY r.reservationDateTime DESC
                LIMIT ?
                """;

        record ResRow(String reservationId, String propertyId,
                      String firstName, String lastName, String email) {}

        List<ResRow> rows = jdbc.query(resSql,
                (rs, n) -> new ResRow(
                        rs.getString("reservationId"),
                        rs.getString("propertyId"),
                        rs.getString("firstName"),
                        rs.getString("lastName"),
                        rs.getString("email")),
                accountId, MAX_RESERVATIONS);

        if (rows.isEmpty()) {
            log.debug("getPreferenceSummary: no reservations found for accountId={}", accountId);
            return Optional.empty();
        }

        ResRow first = rows.get(0);
        String maskedName = maskName(first.firstName(), first.lastName());
        String propertyId = first.propertyId();

        // Step 2: load all preferences across those reservations
        List<String> resIds = rows.stream().map(ResRow::reservationId).toList();
        List<GuestPrefAnswer> prefs = loadPreferencesForReservations(resIds);

        return Optional.of(new PlayerPreferenceSummary(
                accountId, maskedName, propertyId, rows.size(), prefs));
    }

    /**
     * Load preferences joining guest_reservation_pref + guest_pref_question
     * for the given list of reservationIds.
     *
     * De-duplicates by (category, questionCode) — most recently inserted row wins
     * (ORDER BY grp.id DESC, so first occurrence per key is the newest).
     */
    public List<GuestPrefAnswer> loadPreferencesForReservations(List<String> reservationIds) {
        if (reservationIds.isEmpty()) return List.of();

        String placeholders = reservationIds.stream().map(id -> "?").collect(Collectors.joining(","));
        String sql = """
                SELECT q.question_category,
                       q.code             AS question_code,
                       q.question_text,
                       grp.guest_option_label,
                       grp.guest_option_text,
                       grp.option_text
                FROM guest_reservation_pref grp
                JOIN guest_pref_question q ON q.question_id = grp.question_id
                WHERE grp.reservation_id IN (%s)
                  AND (q.is_deleted IS NULL OR q.is_deleted = 0)
                ORDER BY grp.id DESC
                """.formatted(placeholders);

        List<GuestPrefAnswer> all = jdbc.query(sql,
                (rs, n) -> {
                    String label = rs.getString("guest_option_label");
                    String text  = rs.getString("guest_option_text");
                    if ((text == null || text.isBlank()) && rs.getString("option_text") != null) {
                        text = rs.getString("option_text");
                    }
                    return new GuestPrefAnswer(
                            rs.getString("question_category"),
                            rs.getString("question_code"),
                            rs.getString("question_text"),
                            label,
                            text);
                },
                reservationIds.toArray());

        // De-duplicate: keep first occurrence per (category, questionCode) = most recent
        Map<String, GuestPrefAnswer> seen = new LinkedHashMap<>();
        for (GuestPrefAnswer pref : all) {
            String key = pref.category() + "|" + pref.questionCode();
            seen.putIfAbsent(key, pref);
        }
        return new ArrayList<>(seen.values());
    }

    // ── Preference profile by tRNumber / loyaltyNumber (Example path) ────────

    /**
     * Find a player's reservations via guest_info.tRNumber (Example Total Rewards number).
     * Use this when accountId is a TR number rather than reservation.guestAccountId.
     */
    public Optional<PlayerPreferenceSummary> getPreferenceSummaryByTrNumber(String trNumber) {
        log.debug("getPreferenceSummaryByTrNumber trNumber={}", trNumber);

        String sql = """
                SELECT r.reservationId, r.guestAccountId, r.propertyId,
                       rr.firstName, rr.lastName, rr.email
                FROM guest_info gi
                JOIN roomres rr ON rr.roomResId = gi.roomResId
                JOIN reservation r ON r.reservationId = rr.reservationId
                WHERE gi.tRNumber = ?
                  AND rr.isCancelled = 0
                ORDER BY r.reservationDateTime DESC
                LIMIT ?
                """;

        record ResRow(String reservationId, String accountId,
                      String propertyId, String firstName, String lastName, String email) {}

        List<ResRow> rows = jdbc.query(sql,
                (rs, n) -> new ResRow(
                        rs.getString("reservationId"),
                        rs.getString("guestAccountId"),
                        rs.getString("propertyId"),
                        rs.getString("firstName"),
                        rs.getString("lastName"),
                        rs.getString("email")),
                trNumber, MAX_RESERVATIONS);

        if (rows.isEmpty()) return Optional.empty();

        ResRow first = rows.get(0);
        List<String> resIds = rows.stream().map(ResRow::reservationId).toList();
        List<GuestPrefAnswer> prefs = loadPreferencesForReservations(resIds);

        // Use guestAccountId if present, else fall back to TR number
        String resolvedAccountId = first.accountId() != null ? first.accountId() : trNumber;

        return Optional.of(new PlayerPreferenceSummary(
                resolvedAccountId,
                maskName(first.firstName(), first.lastName()),
                first.propertyId(),
                rows.size(),
                prefs));
    }

    // ── Preferences by category ───────────────────────────────────────────────

    /**
     * Return only preferences matching a specific category for a player.
     * category match is case-insensitive (e.g. "BED_TYPE", "DINING", "ROOM").
     */
    public List<GuestPrefAnswer> getPreferencesByCategory(String accountId, String category) {
        return getPreferenceSummary(accountId)
                .map(PlayerPreferenceSummary::preferences)
                .orElse(List.of())
                .stream()
                .filter(p -> p.category() != null &&
                        p.category().equalsIgnoreCase(category.trim()))
                .toList();
    }

    // ── Available preference questions (for a property) ───────────────────────

    /**
     * Return all active preference questions for a property.
     * Useful for understanding what categories exist before querying a player.
     */
    public List<String> getPreferenceCategoriesForProperty(String propertyId) {
        String sql = """
                SELECT DISTINCT question_category
                FROM guest_pref_question
                WHERE property_id = ?
                  AND (is_deleted IS NULL OR is_deleted = 0)
                ORDER BY question_category
                """;
        return jdbc.queryForList(sql, String.class, propertyId);
    }

    // ── Search by name ────────────────────────────────────────────────────────

    /**
     * Search for players by first/last name (partial LIKE) or email (exact).
     * Searches across roomres — returns lightweight results with masked PII.
     * Provide at least one non-null field.
     */
    public List<PlayerSearchResult> searchPlayers(String firstName, String lastName, String email) {
        StringBuilder sql = new StringBuilder("""
                SELECT DISTINCT r.guestAccountId, rr.firstName, rr.lastName,
                       rr.email, r.propertyId
                FROM reservation r
                JOIN roomres rr ON rr.reservationId = r.reservationId
                WHERE r.guestAccountId IS NOT NULL
                  AND r.guestAccountId != ''
                """);

        List<Object> params = new ArrayList<>();

        if (firstName != null && !firstName.isBlank()) {
            sql.append(" AND LOWER(rr.firstName) LIKE ?");
            params.add("%" + firstName.trim().toLowerCase() + "%");
        }
        if (lastName != null && !lastName.isBlank()) {
            sql.append(" AND LOWER(rr.lastName) LIKE ?");
            params.add("%" + lastName.trim().toLowerCase() + "%");
        }
        if (email != null && !email.isBlank()) {
            sql.append(" AND LOWER(rr.email) = ?");
            params.add(email.trim().toLowerCase());
        }
        sql.append(" ORDER BY r.reservationDateTime DESC LIMIT 20");

        log.debug("searchPlayers sql={} params={}", sql, params);
        return jdbc.query(sql.toString(),
                (rs, n) -> new PlayerSearchResult(
                        rs.getString("guestAccountId"),
                        maskName(rs.getString("firstName"), rs.getString("lastName")),
                        maskEmail(rs.getString("email")),
                        rs.getString("propertyId")),
                params.toArray());
    }

    // ── Guest info (Example loyalty fields) ───────────────────────────────────

    /**
     * Return guest_info rows for a given roomResId.
     * Useful when you already know the roomResId and want Example loyalty details.
     */
    public List<GuestInfo> getGuestInfoByRoomResId(String roomResId) {
        String sql = """
                SELECT roomResId, firstName, lastName, emailAddress,
                       loyaltyNumber, tRNumber, clientTierAG
                FROM guest_info
                WHERE roomResId = ?
                """;
        return jdbc.query(sql,
                (rs, n) -> new GuestInfo(
                        rs.getString("roomResId"),
                        rs.getString("firstName"),
                        rs.getString("lastName"),
                        maskEmail(rs.getString("emailAddress")),
                        rs.getString("loyaltyNumber"),
                        rs.getString("tRNumber"),
                        rs.getString("clientTierAG")),
                roomResId);
    }

    // ── PII masking ───────────────────────────────────────────────────────────

    private String maskName(String first, String last) {
        String f = first != null ? first : "?";
        if (last == null || last.isBlank()) return f;
        return f + " " + last.charAt(0) + ".";
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) return "***";
        int at = email.indexOf('@');
        return (at > 0 ? email.charAt(0) + "***" : "***") + email.substring(at);
    }
}
