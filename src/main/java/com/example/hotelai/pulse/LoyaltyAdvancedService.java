package com.example.hotelai.pulse;

import com.example.hotelai.pulse.LoyaltyAdvancedModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Comp Night ROI Calculator and Tier/Segment Migration Tracker.
 */
@Service
public class LoyaltyAdvancedService {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyAdvancedService.class);
    private final JdbcTemplate jdbc;

    public LoyaltyAdvancedService(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public LoyaltyAdvancedData build(String propertyCode) {
        long start = System.currentTimeMillis();
        Long propertyId = resolvePropertyId(propertyCode);
        if (propertyId == null) throw new IllegalArgumentException("Property not found: " + propertyCode);

        CompRoi compRoi = computeCompRoi(propertyId);
        List<TierMigration> tierMigrations = detectTierMigrations(propertyId);
        List<SegmentMigration> segmentMigrations = detectSegmentMigrations(propertyId);

        log.info("Loyalty advanced for {} built in {}ms", propertyCode, System.currentTimeMillis() - start);
        return new LoyaltyAdvancedData(
                propertyCode,
                LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                compRoi, tierMigrations, segmentMigrations
        );
    }

    // ── Comp Night ROI ───────────────────────────────────────────────────────

    private CompRoi computeCompRoi(Long propertyId) {
        // Average paid nightly rate (used as opportunity cost for comp nights)
        double avgPaidRate = queryDouble("""
                SELECT COALESCE(AVG(d.total), 200)
                FROM dayres d JOIN roomres r ON d.roomResId = r.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0 AND d.isComplimentary = 0
                  AND d.total > 0 AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                """, propertyId);

        // Total comp nights and estimated cost
        String compSql = """
                SELECT COUNT(*) as nights
                FROM controlsegment_compnight
                WHERE property_id = ? AND isCancelled = 0
                  AND comp_night >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                """;
        int totalCompNights = jdbc.queryForObject(compSql, Integer.class, propertyId);
        double estimatedCost = totalCompNights * avgPaidRate;

        // Comp player revenue (total room revenue from players who have comp nights)
        String compPlayerRevSql = """
                SELECT
                  COALESCE(SUM(r.total), 0) as totalRev,
                  COUNT(DISTINCT r.guestAccountId) as playerCount
                FROM roomres r
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.guestAccountId IN (
                    SELECT DISTINCT accountId FROM controlsegment_compnight
                    WHERE property_id = ? AND isCancelled = 0
                      AND comp_night >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                  )
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                """;
        Map<String, Object> compPlayerStats = jdbc.queryForMap(compPlayerRevSql, propertyId, propertyId);
        double compPlayerRevenue = ((Number) compPlayerStats.get("totalRev")).doubleValue();
        int compPlayerCount = ((Number) compPlayerStats.get("playerCount")).intValue();

        // Addon revenue: comp players vs non-comp players
        String addonSql = """
                SELECT
                  CASE WHEN r.guestAccountId IN (
                    SELECT DISTINCT accountId FROM controlsegment_compnight
                    WHERE property_id = ? AND isCancelled = 0
                  ) THEN 'comp' ELSE 'non_comp' END as ptype,
                  COUNT(DISTINCT r.guestAccountId) as players,
                  COALESCE(SUM(a.total), 0) as addonRev
                FROM roomres r
                LEFT JOIN addonres a ON r.roomResId = a.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.guestAccountId IS NOT NULL AND r.guestAccountId != ''
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                GROUP BY ptype
                """;
        List<Map<String, Object>> addonRows = jdbc.queryForList(addonSql, propertyId, propertyId);
        double compAddonRev = 0, nonCompAddonPerPlayer = 0, compAddonPerPlayer = 0;
        int nonCompCount = 0;
        for (Map<String, Object> row : addonRows) {
            String type = (String) row.get("ptype");
            double rev = ((Number) row.get("addonRev")).doubleValue();
            int players = ((Number) row.get("players")).intValue();
            if ("comp".equals(type)) {
                compAddonRev = rev;
                compAddonPerPlayer = players > 0 ? rev / players : 0;
            } else {
                nonCompCount = players;
                nonCompAddonPerPlayer = players > 0 ? rev / players : 0;
            }
        }
        double uplift = nonCompAddonPerPlayer > 0 ? compAddonPerPlayer / nonCompAddonPerPlayer : compAddonPerPlayer > 0 ? 99 : 0;

        // ROI ratio: (total revenue from comp players - comp cost) / comp cost
        double roi = estimatedCost > 0 ? (compPlayerRevenue + compAddonRev - estimatedCost) / estimatedCost : 0;

        // Per-player ROI breakdown
        List<CompPlayerRoi> topPlayers = getTopCompPlayers(propertyId, avgPaidRate);

        return new CompRoi(
                totalCompNights, r(estimatedCost), r(avgPaidRate),
                r(compPlayerRevenue), r(compAddonRev),
                r(nonCompAddonPerPlayer), r(compAddonPerPlayer), r(uplift),
                r(roi), compPlayerCount, nonCompCount, topPlayers
        );
    }

    private List<CompPlayerRoi> getTopCompPlayers(Long propertyId, double avgRate) {
        String sql = """
                SELECT
                  cn.accountId,
                  COUNT(DISTINCT cn.comp_night) as compNights,
                  (SELECT COUNT(*) FROM roomres r2 WHERE r2.guestAccountId = cn.accountId AND r2.propertyId = ? AND r2.isCancelled = 0) as totalStays,
                  (SELECT COALESCE(SUM(r3.total), 0) FROM roomres r3 WHERE r3.guestAccountId = cn.accountId AND r3.propertyId = ? AND r3.isCancelled = 0) as totalRevenue,
                  (SELECT COALESCE(SUM(a.total), 0) FROM addonres a JOIN roomres r4 ON a.roomResId = r4.roomResId WHERE r4.guestAccountId = cn.accountId AND r4.propertyId = ? AND r4.isCancelled = 0) as addonRevenue
                FROM controlsegment_compnight cn
                WHERE cn.property_id = ? AND cn.isCancelled = 0
                  AND cn.comp_night >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                GROUP BY cn.accountId
                ORDER BY compNights DESC
                LIMIT 8
                """;
        return jdbc.query(sql, (rs, i) -> {
            int compNights = rs.getInt("compNights");
            double cost = compNights * avgRate;
            double totalRev = rs.getDouble("totalRevenue");
            double addonRev = rs.getDouble("addonRevenue");
            double netReturn = totalRev + addonRev - cost;
            double roiMult = cost > 0 ? (totalRev + addonRev) / cost : 0;
            return new CompPlayerRoi(
                    rs.getString("accountId"), "—",
                    compNights, r(cost), rs.getInt("totalStays"),
                    r(totalRev), r(addonRev), r(netReturn), r(roiMult)
            );
        }, propertyId, propertyId, propertyId, propertyId);
    }

    // ── Tier Migration ───────────────────────────────────────────────────────

    private List<TierMigration> detectTierMigrations(Long propertyId) {
        // Get tier history per player ordered by date
        String sql = """
                SELECT r.guestAccountId, lbt.tierCode, MIN(r.arrivalDate) as firstDate, MAX(r.arrivalDate) as lastDate, COUNT(*) as stays
                FROM roomres r
                JOIN loyalty_benefit_tier_res lbt ON r.roomResId = lbt.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                GROUP BY r.guestAccountId, lbt.tierCode
                ORDER BY r.guestAccountId, firstDate
                """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql, propertyId);

        // Detect transitions: sequential tier entries for the same player
        List<TierMigration> migrations = new ArrayList<>();
        Map<String, List<Map<String, Object>>> byPlayer = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            byPlayer.computeIfAbsent((String) row.get("guestAccountId"), k -> new ArrayList<>()).add(row);
        }
        for (var entry : byPlayer.entrySet()) {
            List<Map<String, Object>> tiers = entry.getValue();
            if (tiers.size() < 2) continue;
            for (int i = 1; i < tiers.size(); i++) {
                String from = (String) tiers.get(i - 1).get("tierCode");
                String to = (String) tiers.get(i).get("tierCode");
                if (from.equals(to)) continue;
                String direction = tierRank(to) > tierRank(from) ? "UPGRADE" : "DOWNGRADE";
                migrations.add(new TierMigration(
                        entry.getKey(), from, to,
                        tiers.get(i - 1).get("lastDate").toString(),
                        tiers.get(i).get("firstDate").toString(),
                        direction,
                        ((Number) tiers.get(i).get("stays")).intValue()
                ));
            }
        }
        return migrations;
    }

    private int tierRank(String tier) {
        if (tier == null) return 0;
        return switch (tier.toLowerCase()) {
            case "platinum" -> 4;
            case "gold" -> 3;
            case "silver" -> 2;
            case "base_tier", "base" -> 1;
            default -> 0;
        };
    }

    // ── Segment Migration ────────────────────────────────────────────────────

    private List<SegmentMigration> detectSegmentMigrations(Long propertyId) {
        String sql = """
                SELECT accountId, controlSegment, MIN(comp_night) as firstDate, MAX(comp_night) as lastDate, COUNT(*) as nights
                FROM controlsegment_compnight
                WHERE property_id = ? AND isCancelled = 0
                GROUP BY accountId, controlSegment
                ORDER BY accountId, firstDate
                """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql, propertyId);

        List<SegmentMigration> migrations = new ArrayList<>();
        Map<String, List<Map<String, Object>>> byPlayer = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            byPlayer.computeIfAbsent((String) row.get("accountId"), k -> new ArrayList<>()).add(row);
        }
        for (var entry : byPlayer.entrySet()) {
            List<Map<String, Object>> segs = entry.getValue();
            if (segs.size() < 2) continue;
            for (int i = 1; i < segs.size(); i++) {
                String from = String.valueOf(segs.get(i - 1).get("controlSegment"));
                String to = String.valueOf(segs.get(i).get("controlSegment"));
                if (from.equals(to)) continue;
                // Higher segment number = more comp privileges typically
                int fromNum = parseSegNum(from), toNum = parseSegNum(to);
                String direction = toNum > fromNum ? "UPGRADED" : toNum < fromNum ? "DOWNGRADED" : "LATERAL";
                migrations.add(new SegmentMigration(
                        entry.getKey(), from, to,
                        segs.get(i).get("firstDate").toString(),
                        segs.get(i).get("lastDate").toString(),
                        ((Number) segs.get(i).get("nights")).intValue(),
                        direction
                ));
            }
        }
        return migrations;
    }

    private int parseSegNum(String seg) {
        try { return Integer.parseInt(seg); } catch (Exception e) { return 0; }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Long resolvePropertyId(String code) {
        try {
            return jdbc.queryForObject(
                    "SELECT propertyId FROM property WHERE propertyCode = ? AND isActive=1 AND isDeleted=0",
                    Long.class, code);
        } catch (Exception e) { return null; }
    }

    private double queryDouble(String sql, Object... args) {
        try {
            Double v = jdbc.queryForObject(sql, Double.class, args);
            return v != null ? v : 0;
        } catch (Exception e) { return 0; }
    }

    private static double r(double v) { return Math.round(v * 100.0) / 100.0; }
}
