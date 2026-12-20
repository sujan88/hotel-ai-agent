package com.example.hotelai.playerdata.repository;

import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Read-only access to the PlayerData MySQL database (hotel_demo) —
 * room reservation, addon, night-level, and stay-profile queries.
 *
 * All reads are SELECT-only. No writes to the PlayerData DB.
 * PII (name) is masked before being returned.
 */
@Repository
public class PlayerDataRoomResRepository {

    private static final Logger log = LoggerFactory.getLogger(PlayerDataRoomResRepository.class);

    private final JdbcTemplate jdbc;

    public PlayerDataRoomResRepository(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ── Recent reservations ───────────────────────────────────────────────────

    /**
     * Return the most recent reservations for a player (no preferences loaded).
     * Useful for showing stay history context to the LLM.
     */
    public List<ReservationSummary> getRecentReservations(String accountId, int limit) {
        log.debug("getRecentReservations accountId={} limit={}", accountId, limit);
        String sql = """
                SELECT r.reservationId, r.confirmationCode, r.propertyId,
                       r.reservationDateTime,
                       rr.isCancelled, rr.smokingPreference, rr.specialRequests
                FROM reservation r
                JOIN roomres rr ON rr.reservationId = r.reservationId
                WHERE r.guestAccountId = ?
                ORDER BY r.reservationDateTime DESC
                LIMIT ?
                """;

        List<ReservationSummary> result = jdbc.query(sql,
                (rs, n) -> new ReservationSummary(
                        rs.getString("reservationId"),
                        rs.getString("confirmationCode"),
                        rs.getString("propertyId"),
                        rs.getString("reservationDateTime"),
                        rs.getBoolean("isCancelled"),
                        rs.getString("smokingPreference"),
                        rs.getString("specialRequests")),
                accountId, limit);
        log.info("getRecentReservations accountId={} → {} records", accountId, result.size());
        return result;
    }

    // ── RoomRes by guestAccountId ─────────────────────────────────────────────

    /**
     * Count roomres rows for a player since a given date, optionally filtered by property.
     *
     * @param accountId  roomres.guestAccountId value
     * @param since      start of the window (inclusive lower bound on roomres.created)
     * @param propertyId optional — null or blank means all properties
     */
    public RoomResStats countRoomRes(String accountId, LocalDate since, String propertyId) {
        since = capSince(since);
        String sinceStr = since.toString();
        boolean filterProp = propertyId != null && !propertyId.isBlank();
        log.debug("countRoomRes accountId={} since={} propertyId={}", accountId, sinceStr, propertyId);

        String countSql = """
                SELECT COUNT(CASE WHEN isCancelled = 0 AND wasChanged = 0 THEN 1 END)          AS total,
                       COUNT(CASE WHEN isCancelled = 1 AND wasChanged = 0 THEN 1 END)          AS cancelled,
                       SUM(CASE WHEN isCancelled = 0 AND wasChanged = 0 THEN total ELSE 0 END) AS revenue
                FROM roomres
                WHERE guestAccountId = ?
                  AND created > ?
                """ + (filterProp ? "  AND propertyId = ?" : "");

        Object[] params = filterProp
                ? new Object[]{accountId, sinceStr, propertyId}
                : new Object[]{accountId, sinceStr};

        RoomResStats result = jdbc.queryForObject(countSql,
                (rs, n) -> new RoomResStats(
                        accountId,
                        rs.getLong("total"),
                        sinceStr,
                        filterProp ? propertyId : null,
                        rs.getLong("cancelled"),
                        rs.getDouble("revenue"),
                        null),
                params);
        log.info("countRoomRes accountId={} → count={} cancelled={} revenue={}",
                accountId,
                result != null ? result.count() : 0,
                result != null ? result.cancelledCount() : 0,
                result != null ? result.totalRevenue() : 0);
        return result;
    }

    /**
     * List roomres rows for a player since a given date, most recent first.
     *
     * @param accountId  roomres.guestAccountId value
     * @param since      start of the window
     * @param limit      max rows to return (cap at 200)
     * @param propertyId optional — null or blank means all properties
     */
    public List<RoomResSummary> listRoomRes(String accountId, LocalDate since, int limit, String propertyId) {
        since = capSince(since);
        int cap = Math.min(limit, 200);
        String sinceStr = since.toString();
        boolean filterProp = propertyId != null && !propertyId.isBlank();
        log.debug("listRoomRes accountId={} since={} limit={} propertyId={}", accountId, sinceStr, cap, propertyId);

        String sql = """
                SELECT roomResId, reservationId, propertyId, confirmationCode,
                       firstName, lastName,
                       resStatus, isCancelled,
                       arrivalDate, departureDate, created,
                       total, smokingPreference, specialRequests,
                       loyaltyOfferOrTierCode
                FROM roomres
                WHERE guestAccountId = ?
                  AND created > ?
                """ + (filterProp ? "  AND propertyId = ?\n" : "")
                + "ORDER BY created DESC\nLIMIT ?";

        Object[] params = filterProp
                ? new Object[]{accountId, sinceStr, propertyId, cap}
                : new Object[]{accountId, sinceStr, cap};

        List<RoomResSummary> result = jdbc.query(sql,
                (rs, n) -> new RoomResSummary(
                        rs.getString("roomResId"),
                        rs.getString("reservationId"),
                        rs.getString("propertyId"),
                        rs.getString("confirmationCode"),
                        maskName(rs.getString("firstName"), rs.getString("lastName")),
                        rs.getString("resStatus"),
                        rs.getBoolean("isCancelled"),
                        rs.getString("arrivalDate"),
                        rs.getString("departureDate"),
                        rs.getString("created"),
                        rs.getDouble("total"),
                        rs.getString("smokingPreference"),
                        rs.getString("specialRequests"),
                        rs.getString("loyaltyOfferOrTierCode")),
                params);
        log.info("listRoomRes accountId={} → {} records", accountId, result.size());
        return result;
    }

    // ── Addon history by guestAccountId ──────────────────────────────────────

    /**
     * All addon bookings (addonres rows) for a player in the given window,
     * joined via roomres.guestAccountId → addonres.roomResId.
     * Skips cancelled roomres rows.
     */
    public List<AddonBooking> getAddonHistory(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getAddonHistory accountId={} since={}", accountId, sinceStr);
        String sql = """
                SELECT ar.addOnResId, ar.name, ar.isDayLevel, ar.quantity,
                       ar.total, ar.isUpSellRes, ar.addOnSource,
                       ar.effectiveDate, ar.roomResId
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                ORDER BY rr.created DESC, ar.addOnResId
                LIMIT 500
                """;
        List<AddonBooking> result = jdbc.query(sql,
                (rs, n) -> new AddonBooking(
                        rs.getString("addOnResId"),
                        rs.getString("name"),
                        rs.getInt("isDayLevel"),
                        rs.getInt("quantity"),
                        rs.getDouble("total"),
                        rs.getInt("isUpSellRes"),
                        rs.getString("addOnSource"),
                        rs.getString("effectiveDate"),
                        rs.getString("roomResId")),
                accountId, sinceStr);
        log.info("getAddonHistory accountId={} → {} records", accountId, result.size());
        return result;
    }

    /**
     * Addon booking frequency grouped by addon name — how often and how much
     * this player spends on each addon type.
     *
     * Equivalent to:
     *   SELECT ar.name, COUNT(*), SUM(total), AVG(total), SUM(isUpSellRes)
     *   FROM addonres ar JOIN roomres rr ON rr.roomResId = ar.roomResId
     *   WHERE rr.guestAccountId = ? AND rr.created > ? AND rr.isCancelled = 0
     *   GROUP BY ar.name
     */
    public List<AddonFrequency> getAddonFrequency(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getAddonFrequency accountId={} since={}", accountId, sinceStr);
        String sql = """
                SELECT ar.name AS addonName,
                       COUNT(*)           AS timesBooked,
                       SUM(ar.total)      AS totalSpend,
                       AVG(ar.total)      AS avgSpend,
                       SUM(ar.isUpSellRes) AS upsellCount,
                       SUM(ar.isDayLevel) AS dayLevelSum
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                GROUP BY ar.name
                ORDER BY timesBooked DESC, totalSpend DESC
                LIMIT 20
                """;
        List<AddonFrequency> result = jdbc.query(sql,
                (rs, n) -> {
                    long booked = rs.getLong("timesBooked");
                    long daySum = rs.getLong("dayLevelSum");
                    String level = (daySum == 0) ? "stay-level"
                                 : (daySum == booked) ? "day-level"
                                 : "mixed";
                    return new AddonFrequency(
                            rs.getString("addonName"),
                            booked,
                            rs.getDouble("totalSpend"),
                            rs.getDouble("avgSpend"),
                            rs.getLong("upsellCount"),
                            level);
                },
                accountId, sinceStr);
        log.info("getAddonFrequency accountId={} → {} addon types", accountId, result.size());
        return result;
    }

    // ── Night-level profile via dayres ────────────────────────────────────────

    /**
     * Aggregate night-level stats for a player from dayres.
     * Joins roomres → dayres; skips cancelled roomres.
     */
    public StayNightProfile getNightProfile(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getNightProfile accountId={} since={}", accountId, sinceStr);
        String sql = """
                SELECT COUNT(*)              AS totalNights,
                       SUM(dr.isComplimentary) AS compNights,
                       AVG(dr.total)          AS avgNightlyRate,
                       MIN(dr.date)           AS earliestNight,
                       MAX(dr.date)           AS latestNight
                FROM dayres dr
                JOIN roomres rr ON rr.roomResId = dr.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                """;
        StayNightProfile result = jdbc.queryForObject(sql,
                (rs, n) -> {
                    long total = rs.getLong("totalNights");
                    long comp  = rs.getLong("compNights");
                    double pct = (total > 0) ? comp * 100.0 / total : 0;
                    return new StayNightProfile(
                            accountId,
                            total,
                            comp,
                            rs.getDouble("avgNightlyRate"),
                            pct,
                            rs.getString("earliestNight"),
                            rs.getString("latestNight"));
                },
                accountId, sinceStr);
        log.info("getNightProfile accountId={} → totalNights={} compNights={} avgRate={}",
                accountId,
                result != null ? result.totalNights() : 0,
                result != null ? result.complimentaryNights() : 0,
                result != null ? result.avgNightlyRate() : 0);
        return result;
    }

    // ── Full player stay profile / persona ────────────────────────────────────

    /**
     * Builds a full PlayerStayProfile from three aggregate queries:
     *   1. roomres — stay count, avg total, avg LoS, lead time
     *   2. dayres  — night count, complimentary nights, avg nightly rate
     *   3. addonres — addon count, spend, upsell rate, top 5 addons
     *
     * Assigns a personaLabel in Java based on thresholds.
     */
    public PlayerStayProfile getPlayerStayProfile(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getPlayerStayProfile accountId={} since={}", accountId, sinceStr);

        // 1 — roomres aggregate
        String staySql = """
                SELECT COUNT(*)                        AS stayCount,
                       SUM(isCancelled)                AS cancelledCount,
                       AVG(total)                      AS avgTotal,
                       AVG(DATEDIFF(departureDate, arrivalDate)) AS avgNights,
                       AVG(DATEDIFF(arrivalDate, DATE(created))) AS avgLead,
                       SUM(CASE WHEN isCancelled = 0 THEN total ELSE 0 END) AS totalRevenue
                FROM roomres
                WHERE guestAccountId = ?
                  AND created > ?
                """;

        record StayRow(long stayCount, long cancelledCount, double avgTotal,
                       double avgNights, double avgLead, double totalRevenue) {}

        StayRow stay = jdbc.queryForObject(staySql,
                (rs, n) -> new StayRow(
                        rs.getLong("stayCount"),
                        rs.getLong("cancelledCount"),
                        rs.getDouble("avgTotal"),
                        rs.getDouble("avgNights"),
                        rs.getDouble("avgLead"),
                        rs.getDouble("totalRevenue")),
                accountId, sinceStr);

        // 2 — dayres aggregate
        String nightSql = """
                SELECT COUNT(*)               AS totalNights,
                       SUM(dr.isComplimentary) AS compNights,
                       AVG(dr.total)           AS avgRate
                FROM dayres dr
                JOIN roomres rr ON rr.roomResId = dr.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                """;

        record NightRow(long totalNights, long compNights, double avgRate) {}

        NightRow night = jdbc.queryForObject(nightSql,
                (rs, n) -> new NightRow(
                        rs.getLong("totalNights"),
                        rs.getLong("compNights"),
                        rs.getDouble("avgRate")),
                accountId, sinceStr);

        // 3 — addonres aggregate
        String addonAggrSql = """
                SELECT COUNT(*)             AS addonBookings,
                       SUM(ar.total)        AS addonSpend,
                       SUM(ar.isUpSellRes)  AS upsellCount
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                """;

        record AddonAggrRow(long addonBookings, double addonSpend, long upsellCount) {}

        AddonAggrRow addonAggr = jdbc.queryForObject(addonAggrSql,
                (rs, n) -> new AddonAggrRow(
                        rs.getLong("addonBookings"),
                        rs.getDouble("addonSpend"),
                        rs.getLong("upsellCount")),
                accountId, sinceStr);

        // 4 — top 5 addons
        List<AddonFrequency> topAddons = getAddonFrequency(accountId, since)
                .stream().limit(5).toList();

        // Derived metrics
        double totalRev = stay != null ? stay.totalRevenue() : 0;
        double addonSpend = addonAggr != null ? addonAggr.addonSpend() : 0;
        double addonRatio = (totalRev > 0) ? addonSpend / totalRev * 100 : 0;
        long addonBookings = addonAggr != null ? addonAggr.addonBookings() : 0;
        long upsellCount = addonAggr != null ? addonAggr.upsellCount() : 0;
        double upsellRate = (addonBookings > 0) ? upsellCount * 100.0 / addonBookings : 0;
        long totalNights = night != null ? night.totalNights() : 0;
        long compNights  = night != null ? night.compNights() : 0;
        double compPct   = (totalNights > 0) ? compNights * 100.0 / totalNights : 0;

        String[] labelAndRationale = computePersonaFromValues(
                stay != null ? stay.stayCount() : 0,
                stay != null ? stay.avgTotal()  : 0,
                stay != null ? stay.avgNights() : 0,
                addonRatio, upsellRate, compPct, addonBookings);

        PlayerStayProfile profile = new PlayerStayProfile(
                accountId,
                (int) since.until(LocalDate.now(), java.time.temporal.ChronoUnit.MONTHS),
                stay != null ? stay.stayCount() : 0,
                stay != null ? stay.cancelledCount() : 0,
                stay != null ? stay.avgTotal() : 0,
                stay != null ? stay.avgNights() : 0,
                stay != null ? stay.avgLead() : 0,
                totalRev,
                totalNights,
                compNights,
                night != null ? night.avgRate() : 0,
                addonBookings,
                addonSpend,
                addonRatio,
                upsellCount,
                upsellRate,
                topAddons,
                labelAndRationale[0],
                labelAndRationale[1]);
        log.info("getPlayerStayProfile accountId={} → stays={} revenue={} persona={}",
                accountId, profile.stayCount(), profile.totalRevenue(), profile.personaLabel());
        return profile;
    }

    /** Classify the player into a persona based on aggregate thresholds. */
    private String[] computePersonaFromValues(long stayCount, double avgTotal, double avgNights,
                                              double addonRatio, double upsellRate,
                                              double compPct, long addonBookings) {
        if (stayCount == 0) {
            return new String[]{"NO_HISTORY", "No reservations found in the given window."};
        }
        // HIGH_VALUE first — highest-confidence signal
        if (avgTotal > 800 && addonRatio > 20) {
            return new String[]{"HIGH_VALUE_UPSELL_TARGET",
                "High average stay spend with significant addon purchases — ideal for premium upsell offers."};
        }
        if (addonBookings > 3 && addonRatio > 25) {
            return new String[]{"ADDON_ENTHUSIAST",
                "Consistently books add-ons across stays — proactively surface new addon options."};
        }
        if (compPct > 30) {
            return new String[]{"LOYALTY_COMPED_GUEST",
                "Significant share of nights are complimentary — high loyalty tier, handle with care on upsells."};
        }
        if (upsellRate > 30) {
            return new String[]{"UPSELL_RECEPTIVE",
                "Has accepted upsell offers in more than 30% of addon bookings — actively target with upgrade offers."};
        }
        if (avgNights > 5) {
            return new String[]{"EXTENDED_STAY_GUEST",
                "Average stay length exceeds 5 nights — good fit for weekly packages and extended-stay addons."};
        }
        if (avgTotal < 200 && addonBookings == 0) {
            return new String[]{"BUDGET_TRAVELER",
                "Low average spend and no addon history — focus on value offers rather than premium upsells."};
        }
        if (stayCount >= 4) {
            return new String[]{"LOYAL_REPEAT_GUEST",
                "Multiple stays on record — loyalty-driven; good candidate for tier upgrade offers."};
        }
        return new String[]{"OCCASIONAL_GUEST",
                "Limited stay history and addon activity — too early to classify; watch for next booking."};
    }

    // ── Upsell targeting: find players who've booked a given addon ────────────

    /**
     * Find accountIds that have booked an addon by (partial) name in the given time window.
     * Useful for building targeted upsell lists: "who has booked the spa before?"
     */
    public List<String> findAddonBuyers(String addonNameLike, LocalDate since, int limit) {
        String sinceStr = since.toString();
        int cap = Math.min(limit, 200);
        log.debug("findAddonBuyers addonNameLike={} since={} limit={}", addonNameLike, sinceStr, cap);
        String sql = """
                SELECT DISTINCT rr.guestAccountId
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                WHERE LOWER(ar.name) LIKE ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                  AND rr.guestAccountId IS NOT NULL
                  AND rr.guestAccountId != ''
                LIMIT ?
                """;
        List<String> result = jdbc.queryForList(sql, String.class,
                "%" + addonNameLike.trim().toLowerCase() + "%", sinceStr, cap);
        log.info("findAddonBuyers addonNameLike={} → {} accounts", addonNameLike, result.size());
        return result;
    }

    // ── roomres_loyalty_offer ─────────────────────────────────────────────────

    /**
     * Loyalty offer redemption history for a player since a given date.
     * Includes offer status, redemption transaction, and points redeemed.
     *
     * Note: FK column is "roomresId" (lowercase 's') — do not change.
     */
    public List<LoyaltyOfferRedemption> getLoyaltyOfferRedemptions(
            String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getLoyaltyOfferRedemptions accountId={} since={}", accountId, sinceStr);
        String sql = """
                SELECT id, roomresId, accountId, offerId, ratePlanId, offerStatus,
                       redeemedOn, redeemedStatusCode,
                       redeemStartDate, redeemEndDate,
                       pointsRedeemed, redeemableCash,
                       voidOn, voidStatusCode
                FROM roomres_loyalty_offer
                WHERE accountId = ?
                  AND (redeemStartDate >= ? OR redeemedOn >= ?)
                ORDER BY COALESCE(redeemedOn, redeemStartDate) DESC
                LIMIT 100
                """;
        List<LoyaltyOfferRedemption> result = jdbc.query(sql,
                (rs, n) -> new LoyaltyOfferRedemption(
                        rs.getLong("id"),
                        rs.getLong("roomresId"),
                        rs.getString("accountId"),
                        rs.getString("offerId"),
                        rs.getString("ratePlanId"),
                        rs.getString("offerStatus"),
                        rs.getString("redeemedOn"),
                        rs.getString("redeemedStatusCode"),
                        rs.getString("redeemStartDate"),
                        rs.getString("redeemEndDate"),
                        rs.getObject("pointsRedeemed") != null ? rs.getInt("pointsRedeemed") : null,
                        rs.getObject("redeemableCash") != null ? rs.getDouble("redeemableCash") : null,
                        rs.getString("voidOn"),
                        rs.getString("voidStatusCode")),
                accountId, sinceStr, sinceStr);
        log.info("getLoyaltyOfferRedemptions accountId={} → {} records", accountId, result.size());
        return result;
    }

    // ── roomres_extension ─────────────────────────────────────────────────────

    /**
     * Extension data for a specific roomResId (one-to-one with roomres).
     * Includes the offer name/description applied at booking time, coupon info,
     * and BRG/day-use flags.
     */
    public Optional<RoomResExtensionDetail> getRoomResExtension(long roomResId) {
        log.debug("getRoomResExtension roomResId={}", roomResId);
        String sql = """
                SELECT roomResId, offerName, offerDescription,
                       frequentGuestNumber, singleUseCouponCode,
                       COALESCE(totalCouponDiscountApplied, 0) AS totalCouponDiscountApplied,
                       COALESCE(isBrgBooking, 0)              AS isBrgBooking,
                       COALESCE(dayUseOnlyBooking, 0)         AS dayUseOnlyBooking
                FROM roomres_extension
                WHERE roomResId = ?
                """;
        List<RoomResExtensionDetail> rows = jdbc.query(sql,
                (rs, n) -> new RoomResExtensionDetail(
                        rs.getLong("roomResId"),
                        rs.getString("offerName"),
                        rs.getString("offerDescription"),
                        rs.getString("frequentGuestNumber"),
                        rs.getString("singleUseCouponCode"),
                        rs.getDouble("totalCouponDiscountApplied"),
                        rs.getBoolean("isBrgBooking"),
                        rs.getBoolean("dayUseOnlyBooking")),
                roomResId);
        log.info("getRoomResExtension roomResId={} → {}", roomResId, rows.isEmpty() ? "not found" : "found");
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    // ── roomResBookingHistory ─────────────────────────────────────────────────

    /**
     * Audit trail of property-transfer and confirmation-code changes for a roomResId.
     * Created whenever a reservation is moved to a different property or modified.
     */
    public List<BookingHistoryRecord> getBookingHistory(long roomResId) {
        log.debug("getBookingHistory roomResId={}", roomResId);
        String sql = """
                SELECT historyId, roomResId, oldPropertyId, newPropertyId,
                       confirmationCode, oldConfirmationCode,
                       status, updatedBy, updatedDateTime
                FROM roomResBookingHistory
                WHERE roomResId = ?
                ORDER BY updatedDateTime DESC
                """;
        List<BookingHistoryRecord> result = jdbc.query(sql,
                (rs, n) -> new BookingHistoryRecord(
                        rs.getLong("historyId"),
                        rs.getLong("roomResId"),
                        rs.getString("oldPropertyId"),
                        rs.getString("newPropertyId"),
                        rs.getString("confirmationCode"),
                        rs.getString("oldConfirmationCode"),
                        rs.getString("status"),
                        rs.getString("updatedBy"),
                        rs.getString("updatedDateTime")),
                roomResId);
        log.info("getBookingHistory roomResId={} → {} records", roomResId, result.size());
        return result;
    }

    // ── Per-property breakdown ────────────────────────────────────────────────

    /**
     * Break down a player's stays by property — one row per property they have visited.
     *
     * Three queries (roomres, dayres, addonres) grouped by propertyId, merged in Java.
     * property.propertyName is resolved via LEFT JOIN — adjust the column name here if
     * your schema uses a different field (e.g. `name`, `shortName`, `propertyCode`).
     *
     * @param accountId roomres.guestAccountId
     * @param since     start of the lookback window
     */
    public List<PropertyStayBreakdown> getStayBreakdownByProperty(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getStayBreakdownByProperty accountId={} since={}", accountId, sinceStr);

        // 1 — roomres aggregate per property (+ property name via LEFT JOIN)
        // RT-player-intel: stayCount counts ACTIVE (non-cancelled, non-superseded) rows only,
        // matching the isCancelled=0 filter applied to dayres so stays and nights are consistent.
        String staySql = """
                SELECT rr.propertyId,
                       COALESCE(p.propertyName, rr.propertyId) AS propertyName,
                       COUNT(CASE WHEN rr.isCancelled = 0 AND rr.wasChanged = 0 THEN 1 END) AS stayCount,
                       COUNT(CASE WHEN rr.isCancelled = 1 AND rr.wasChanged = 0 THEN 1 END) AS cancelledCount,
                       SUM(CASE WHEN rr.isCancelled = 0 AND rr.wasChanged = 0 THEN rr.total ELSE 0 END) AS totalRevenue,
                       AVG(CASE WHEN rr.isCancelled = 0 AND rr.wasChanged = 0 THEN rr.total END) AS avgStayTotal,
                       AVG(CASE WHEN rr.isCancelled = 0 AND rr.wasChanged = 0
                                THEN DATEDIFF(rr.departureDate, rr.arrivalDate) END)           AS avgNights
                FROM roomres rr
                LEFT JOIN property p ON p.propertyId = rr.propertyId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                GROUP BY rr.propertyId, p.propertyName
                ORDER BY totalRevenue DESC
                """;

        record StayRow(String propertyId, String propertyName,
                       long stayCount, long cancelledCount,
                       double totalRevenue, double avgStayTotal, double avgNights) {}

        List<StayRow> stayRows = jdbc.query(staySql,
                (rs, n) -> new StayRow(
                        rs.getString("propertyId"),
                        rs.getString("propertyName"),
                        rs.getLong("stayCount"),
                        rs.getLong("cancelledCount"),
                        rs.getDouble("totalRevenue"),
                        rs.getDouble("avgStayTotal"),
                        rs.getDouble("avgNights")),
                accountId, sinceStr);

        if (stayRows.isEmpty()) {
            log.info("getStayBreakdownByProperty accountId={} → 0 properties", accountId);
            return List.of();
        }

        // 2 — dayres night counts per property (non-cancelled only)
        String nightSql = """
                SELECT rr.propertyId,
                       COUNT(*)                AS totalNights,
                       SUM(dr.isComplimentary) AS compNights,
                       AVG(dr.total)           AS avgRate
                FROM dayres dr
                JOIN roomres rr ON rr.roomResId = dr.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                GROUP BY rr.propertyId
                """;

        record NightRow(String propertyId, long totalNights, long compNights, double avgRate) {}

        Map<String, NightRow> nightMap = jdbc.query(nightSql,
                (rs, n) -> new NightRow(
                        rs.getString("propertyId"),
                        rs.getLong("totalNights"),
                        rs.getLong("compNights"),
                        rs.getDouble("avgRate")),
                accountId, sinceStr)
                .stream().collect(Collectors.toMap(NightRow::propertyId, r -> r, (a, b) -> a));

        // 3 — addonres totals per property (non-cancelled only)
        String addonSql = """
                SELECT rr.propertyId,
                       COUNT(*)          AS addonBookings,
                       SUM(ar.total)     AS addonSpend
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                GROUP BY rr.propertyId
                """;

        record AddonRow(String propertyId, long addonBookings, double addonSpend) {}

        Map<String, AddonRow> addonMap = jdbc.query(addonSql,
                (rs, n) -> new AddonRow(
                        rs.getString("propertyId"),
                        rs.getLong("addonBookings"),
                        rs.getDouble("addonSpend")),
                accountId, sinceStr)
                .stream().collect(Collectors.toMap(AddonRow::propertyId, r -> r, (a, b) -> a));

        // Merge all three by propertyId
        List<PropertyStayBreakdown> result = stayRows.stream().map(s -> {
            NightRow nr = nightMap.getOrDefault(s.propertyId(),
                    new NightRow(s.propertyId(), 0L, 0L, 0.0));
            AddonRow ar = addonMap.getOrDefault(s.propertyId(),
                    new AddonRow(s.propertyId(), 0L, 0.0));
            double compPct = (nr.totalNights() > 0) ? nr.compNights() * 100.0 / nr.totalNights() : 0;
            return new PropertyStayBreakdown(
                    s.propertyId(), s.propertyName(),
                    s.stayCount(), s.cancelledCount(),
                    s.totalRevenue(), s.avgStayTotal(), s.avgNights(),
                    nr.totalNights(), nr.compNights(), compPct, nr.avgRate(),
                    ar.addonBookings(), ar.addonSpend());
        }).toList();
        log.info("getStayBreakdownByProperty accountId={} → {} properties", accountId, result.size());
        return result;
    }

    /**
     * Addon frequency grouped by both propertyId and addon name.
     * Shows which addons a player books at each property — useful for cross-property
     * comparison ("does this guest prefer spa at DEMO1 or DEMO2?").
     */
    public List<PropertyAddonFrequency> getAddonFrequencyByProperty(String accountId, LocalDate since) {
        since = capSince(since);
        String sinceStr = since.toString();
        log.debug("getAddonFrequencyByProperty accountId={} since={}", accountId, sinceStr);
        String sql = """
                SELECT rr.propertyId,
                       COALESCE(p.propertyName, rr.propertyId) AS propertyName,
                       ar.name                                  AS addonName,
                       COUNT(*)                                 AS timesBooked,
                       SUM(ar.total)                            AS totalSpend,
                       SUM(ar.isUpSellRes)                      AS upsellCount
                FROM addonres ar
                JOIN roomres rr ON rr.roomResId = ar.roomResId
                LEFT JOIN property p ON p.propertyId = rr.propertyId
                WHERE rr.guestAccountId = ?
                  AND rr.created > ?
                  AND rr.isCancelled = 0
                GROUP BY rr.propertyId, p.propertyName, ar.name
                ORDER BY rr.propertyId, timesBooked DESC
                """;
        List<PropertyAddonFrequency> result = jdbc.query(sql,
                (rs, n) -> new PropertyAddonFrequency(
                        rs.getString("propertyId"),
                        rs.getString("propertyName"),
                        rs.getString("addonName"),
                        rs.getLong("timesBooked"),
                        rs.getDouble("totalSpend"),
                        rs.getLong("upsellCount")),
                accountId, sinceStr);
        log.info("getAddonFrequencyByProperty accountId={} → {} rows", accountId, result.size());
        return result;
    }

    // ── Date range guard ─────────────────────────────────────────────────────

    private static final int MAX_LOOKBACK_DAYS = 365;

    /**
     * Enforce a 1-year maximum lookback window. If the requested since date is
     * older than 365 days, it is silently clamped and a WARN is logged.
     * This is a last-resort safety net; callers should cap before reaching here.
     */
    private LocalDate capSince(LocalDate since) {
        LocalDate floor = LocalDate.now().minusDays(MAX_LOOKBACK_DAYS);
        if (since.isBefore(floor)) {
            log.warn("capSince: requested since={} exceeds max lookback; clamping to {}", since, floor);
            return floor;
        }
        return since;
    }

    // ── PII masking ───────────────────────────────────────────────────────────

    private String maskName(String first, String last) {
        String f = first != null ? first : "?";
        if (last == null || last.isBlank()) return f;
        return f + " " + last.charAt(0) + ".";
    }
}
