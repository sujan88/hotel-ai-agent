package com.example.hotelai.pulse;

import com.example.hotelai.pulse.LoyaltyPulseModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Loyalty-focused analytics engine for the Property Pulse.
 * Queries reservation data joined with loyalty tier, segment, and offer tables
 * to provide intelligence on loyalty program performance and revenue forecasting.
 */
@Service
public class LoyaltyPulseService {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyPulseService.class);
    private final JdbcTemplate jdbc;

    public LoyaltyPulseService(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public LoyaltyPulseData buildLoyaltyPulse(String propertyCode) {
        long start = System.currentTimeMillis();
        log.info("Building loyalty pulse for: {}", propertyCode);

        Long propertyId = resolvePropertyId(propertyCode);
        if (propertyId == null) {
            throw new IllegalArgumentException("Property not found: " + propertyCode);
        }

        LoyaltyOverview overview = getOverview(propertyId);
        List<TierPerformance> tiers = getTierBreakdown(propertyId);
        List<SegmentPerformance> segments = getSegmentBreakdown(propertyId);
        List<OfferPerformance> offers = getOfferPerformance(propertyId);
        List<LoyaltyMonthlyTrend> trends = getMonthlyTrends(propertyId);
        LoyaltyForecast forecast = buildForecast(propertyId, overview, trends);
        List<LoyaltyPlayerRisk> atRisk = getAtRiskPlayers(propertyId);
        PlayerLifecycle lifecycle = getPlayerLifecycle(propertyId);
        LoyaltyHealthScore healthScore = computeHealthScore(propertyId, overview, offers, atRisk, lifecycle, trends);

        log.info("Loyalty pulse for {} built in {}ms", propertyCode, System.currentTimeMillis() - start);

        return new LoyaltyPulseData(
                propertyCode,
                LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                overview, tiers, segments, offers, trends, forecast, atRisk,
                lifecycle, healthScore
        );
    }

    // ── Loyalty Overview ─────────────────────────────────────────────────────

    private LoyaltyOverview getOverview(Long propertyId) {
        String sql = """
                SELECT
                  SUM(CASE WHEN guestAccountId IS NOT NULL AND guestAccountId != '' THEN 1 ELSE 0 END) as loyaltyBk,
                  SUM(CASE WHEN guestAccountId IS NULL OR guestAccountId = '' THEN 1 ELSE 0 END) as nonLoyaltyBk,
                  COALESCE(SUM(CASE WHEN guestAccountId IS NOT NULL AND guestAccountId != '' THEN total ELSE 0 END), 0) as loyaltyRev,
                  COALESCE(SUM(CASE WHEN guestAccountId IS NULL OR guestAccountId = '' THEN total ELSE 0 END), 0) as nonLoyaltyRev,
                  SUM(CASE WHEN guestAccountId IS NOT NULL AND guestAccountId != '' AND loyaltyOfferOrTierCode IS NOT NULL AND loyaltyOfferOrTierCode != '' THEN 1 ELSE 0 END) as offerBk,
                  COALESCE(SUM(CASE WHEN guestAccountId IS NOT NULL AND guestAccountId != '' AND loyaltyOfferOrTierCode IS NOT NULL AND loyaltyOfferOrTierCode != '' THEN total ELSE 0 END), 0) as offerRev
                FROM roomres
                WHERE propertyId = ? AND isCancelled = 0
                  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                """;
        return jdbc.queryForObject(sql, (rs, i) -> {
            int loyBk = rs.getInt("loyaltyBk");
            int nonBk = rs.getInt("nonLoyaltyBk");
            double loyRev = rs.getDouble("loyaltyRev");
            double nonRev = rs.getDouble("nonLoyaltyRev");
            double total = loyRev + nonRev;
            double share = total > 0 ? loyRev / total * 100 : 0;
            double loyAvg = loyBk > 0 ? loyRev / loyBk : 0;
            double nonAvg = nonBk > 0 ? nonRev / nonBk : 0;
            return new LoyaltyOverview(loyBk, nonBk, r(loyRev), r(nonRev), r(share),
                    r(loyAvg), r(nonAvg), rs.getInt("offerBk"), r(rs.getDouble("offerRev")));
        }, propertyId);
    }

    // ── Tier Breakdown ───────────────────────────────────────────────────────

    private List<TierPerformance> getTierBreakdown(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(lbt.tierCode, 'Unknown') as tierCode,
                  COUNT(*) as bookings,
                  COALESCE(SUM(r.total), 0) as revenue,
                  COALESCE(AVG(r.total), 0) as avgValue,
                  COUNT(DISTINCT r.guestAccountId) as uniquePlayers
                FROM roomres r
                JOIN loyalty_benefit_tier_res lbt ON r.roomResId = lbt.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                GROUP BY lbt.tierCode
                ORDER BY revenue DESC
                LIMIT 10
                """;
        List<TierPerformance> tiers = jdbc.query(sql, (rs, i) -> new TierPerformance(
                rs.getString("tierCode"),
                rs.getInt("bookings"),
                r(rs.getDouble("revenue")),
                r(rs.getDouble("avgValue")),
                rs.getInt("uniquePlayers"),
                0
        ), propertyId);

        // Calculate revenue share
        double totalRev = tiers.stream().mapToDouble(TierPerformance::revenue).sum();
        return tiers.stream().map(t -> new TierPerformance(
                t.tierCode(), t.bookings(), t.revenue(), t.avgValue(), t.uniquePlayers(),
                r(totalRev > 0 ? t.revenue() / totalRev * 100 : 0)
        )).toList();
    }

    // ── Segment Breakdown ────────────────────────────────────────────────────

    private List<SegmentPerformance> getSegmentBreakdown(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(lpi.segment, 'Unknown') as segment,
                  COUNT(*) as bookings,
                  COALESCE(SUM(r.total), 0) as revenue,
                  COALESCE(AVG(r.total), 0) as avgValue,
                  COUNT(DISTINCT r.guestAccountId) as uniquePlayers
                FROM roomres r
                JOIN loyalty_player_info lpi ON r.roomResId = lpi.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                GROUP BY lpi.segment
                ORDER BY revenue DESC
                LIMIT 10
                """;
        return jdbc.query(sql, (rs, i) -> new SegmentPerformance(
                rs.getString("segment"),
                rs.getInt("bookings"),
                r(rs.getDouble("revenue")),
                r(rs.getDouble("avgValue")),
                rs.getInt("uniquePlayers")
        ), propertyId);
    }

    // ── Offer Performance ────────────────────────────────────────────────────

    private List<OfferPerformance> getOfferPerformance(Long propertyId) {
        String sql = """
                SELECT
                  r.loyaltyOfferOrTierCode as offerCode,
                  COUNT(*) as bookings,
                  COALESCE(SUM(r.total), 0) as revenue,
                  COALESCE(AVG(r.total), 0) as avgValue,
                  COUNT(DISTINCT r.guestAccountId) as uniquePlayers
                FROM roomres r
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.loyaltyOfferOrTierCode IS NOT NULL AND r.loyaltyOfferOrTierCode != ''
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                GROUP BY r.loyaltyOfferOrTierCode
                ORDER BY bookings DESC
                LIMIT 10
                """;
        return jdbc.query(sql, (rs, i) -> new OfferPerformance(
                rs.getString("offerCode"),
                rs.getInt("bookings"),
                r(rs.getDouble("revenue")),
                r(rs.getDouble("avgValue")),
                rs.getInt("uniquePlayers"),
                0
        ), propertyId);
    }

    // ── Monthly Loyalty Trends ───────────────────────────────────────────────

    private List<LoyaltyMonthlyTrend> getMonthlyTrends(Long propertyId) {
        String sql = """
                SELECT
                  DATE_FORMAT(r.arrivalDate, '%Y-%m') as month,
                  SUM(CASE WHEN r.guestAccountId IS NOT NULL AND r.guestAccountId != '' THEN 1 ELSE 0 END) as loyaltyBk,
                  SUM(CASE WHEN r.guestAccountId IS NULL OR r.guestAccountId = '' THEN 1 ELSE 0 END) as nonLoyaltyBk,
                  COALESCE(SUM(CASE WHEN r.guestAccountId IS NOT NULL AND r.guestAccountId != '' THEN r.total ELSE 0 END), 0) as loyaltyRev,
                  COALESCE(SUM(CASE WHEN r.guestAccountId IS NULL OR r.guestAccountId = '' THEN r.total ELSE 0 END), 0) as nonLoyaltyRev
                FROM roomres r
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                GROUP BY DATE_FORMAT(r.arrivalDate, '%Y-%m')
                ORDER BY month ASC
                """;
        return jdbc.query(sql, (rs, i) -> {
            double loyRev = rs.getDouble("loyaltyRev");
            double nonRev = rs.getDouble("nonLoyaltyRev");
            double total = loyRev + nonRev;
            return new LoyaltyMonthlyTrend(
                    rs.getString("month"),
                    rs.getInt("loyaltyBk"),
                    rs.getInt("nonLoyaltyBk"),
                    r(loyRev), r(nonRev),
                    r(total > 0 ? loyRev / total * 100 : 0)
            );
        }, propertyId);
    }

    // ── Forecast ─────────────────────────────────────────────────────────────

    private LoyaltyForecast buildForecast(Long propertyId, LoyaltyOverview overview,
                                          List<LoyaltyMonthlyTrend> trends) {
        // Simple projection: use the last 3 months avg pace to project this month
        if (trends.size() < 2) {
            return new LoyaltyForecast(0, 0, 0, 0, "Insufficient data", "UNKNOWN");
        }

        // Last 3 months avg loyalty revenue
        List<LoyaltyMonthlyTrend> recent = trends.subList(Math.max(0, trends.size() - 3), trends.size());
        double avgLoyaltyRev = recent.stream().mapToDouble(LoyaltyMonthlyTrend::loyaltyRevenue).average().orElse(0);
        double avgTotalRev = recent.stream().mapToDouble(t -> t.loyaltyRevenue() + t.nonLoyaltyRevenue()).average().orElse(0);
        int avgLoyaltyBk = (int) recent.stream().mapToInt(LoyaltyMonthlyTrend::loyaltyBookings).average().orElse(0);

        // Growth rate: compare first half vs second half of the trend
        double firstHalfRev = trends.subList(0, trends.size() / 2).stream()
                .mapToDouble(LoyaltyMonthlyTrend::loyaltyRevenue).average().orElse(0);
        double secondHalfRev = trends.subList(trends.size() / 2, trends.size()).stream()
                .mapToDouble(LoyaltyMonthlyTrend::loyaltyRevenue).average().orElse(0);
        double growthRate = firstHalfRev > 0 ? ((secondHalfRev - firstHalfRev) / firstHalfRev) * 100 : 0;

        // Risk assessment
        String risk;
        if (growthRate < -20) risk = "DECLINING — loyalty revenue dropping significantly";
        else if (growthRate < -5) risk = "SOFTENING — slight decline in loyalty revenue";
        else if (growthRate < 10) risk = "STABLE — loyalty revenue holding steady";
        else risk = "GROWING — loyalty program driving increasing revenue";

        return new LoyaltyForecast(
                r(avgLoyaltyRev * (1 + growthRate / 100)),
                r(avgTotalRev),
                r(growthRate),
                avgLoyaltyBk,
                "3-month rolling average with growth trend",
                risk
        );
    }

    // ── At-Risk Players ──────────────────────────────────────────────────────

    private List<LoyaltyPlayerRisk> getAtRiskPlayers(Long propertyId) {
        String sql = """
                SELECT
                  r.guestAccountId,
                  COALESCE(lbt.tierCode, 'Unknown') as lastTier,
                  COUNT(*) as totalBookings,
                  ROUND(SUM(r.total), 0) as totalRevenue,
                  DATEDIFF(CURDATE(), MAX(r.arrivalDate)) as daysSinceLast
                FROM roomres r
                LEFT JOIN loyalty_benefit_tier_res lbt ON r.roomResId = lbt.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.guestAccountId IS NOT NULL AND r.guestAccountId != ''
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                GROUP BY r.guestAccountId
                HAVING daysSinceLast > 60 AND totalBookings >= 2
                ORDER BY totalRevenue DESC
                LIMIT 8
                """;
        return jdbc.query(sql, (rs, i) -> {
            int days = rs.getInt("daysSinceLast");
            String risk = days > 120 ? "CRITICAL" : days > 90 ? "HIGH" : "MEDIUM";
            return new LoyaltyPlayerRisk(
                    rs.getString("guestAccountId"),
                    rs.getString("lastTier"),
                    rs.getInt("totalBookings"),
                    rs.getDouble("totalRevenue"),
                    days, risk
            );
        }, propertyId);
    }

    // ── Player Lifecycle ────────────────────────────────────────────────────

    private PlayerLifecycle getPlayerLifecycle(Long propertyId) {
        // Classify each loyalty player by their booking recency and frequency
        String sql = """
                SELECT
                  r.guestAccountId,
                  COUNT(*) as stayCount,
                  DATEDIFF(CURDATE(), MAX(r.arrivalDate)) as daysSinceLast,
                  MIN(r.arrivalDate) as firstStay
                FROM roomres r
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.guestAccountId IS NOT NULL AND r.guestAccountId != ''
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
                GROUP BY r.guestAccountId
                """;
        List<int[]> players = jdbc.query(sql, (rs, i) -> {
            int stays = rs.getInt("stayCount");
            int daysSince = rs.getInt("daysSinceLast");
            long firstDaysAgo = java.time.temporal.ChronoUnit.DAYS.between(
                    rs.getDate("firstStay").toLocalDate(), java.time.LocalDate.now());
            return new int[]{stays, daysSince, (int) firstDaysAgo};
        }, propertyId);

        int newP = 0, active = 0, loyal = 0, atRisk = 0, churned = 0;
        for (int[] p : players) {
            int stays = p[0], daysSince = p[1], firstDaysAgo = p[2];
            if (firstDaysAgo <= 90 && stays == 1) newP++;
            else if (stays >= 4 && daysSince <= 60) loyal++;
            else if (stays >= 2 && daysSince <= 60) active++;
            else if (daysSince > 120) churned++;
            else if (daysSince > 60) atRisk++;
            else active++;
        }

        // Prior month comparison (simplified: count players whose first stay was 30-60 days ago)
        String newPriorSql = """
                SELECT COUNT(DISTINCT guestAccountId) as cnt
                FROM roomres
                WHERE propertyId = ? AND isCancelled = 0
                  AND guestAccountId IS NOT NULL AND guestAccountId != ''
                  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 2 MONTH)
                  AND arrivalDate < DATE_SUB(CURDATE(), INTERVAL 1 MONTH)
                  AND guestAccountId NOT IN (
                    SELECT DISTINCT guestAccountId FROM roomres
                    WHERE propertyId = ? AND isCancelled = 0
                      AND guestAccountId IS NOT NULL AND guestAccountId != ''
                      AND arrivalDate < DATE_SUB(CURDATE(), INTERVAL 2 MONTH)
                  )
                """;
        int newPrior = jdbc.queryForObject(newPriorSql, Integer.class, propertyId, propertyId);
        int newDelta = newP - newPrior;

        return new PlayerLifecycle(players.size(), newP, active, loyal, atRisk, churned, newDelta, 0);
    }

    // ── Loyalty Health Score ─────────────────────────────────────────────────

    private LoyaltyHealthScore computeHealthScore(Long propertyId, LoyaltyOverview overview,
                                                   List<OfferPerformance> offers,
                                                   List<LoyaltyPlayerRisk> atRisk,
                                                   PlayerLifecycle lifecycle,
                                                   List<LoyaltyMonthlyTrend> trends) {
        List<HealthMetric> metrics = new java.util.ArrayList<>();
        int totalPoints = 0;

        // 1. Loyalty Revenue Share (target: 15%+) — max 20 points
        double revShare = overview.loyaltySharePercent();
        int revPts = (int) Math.min(20, revShare / 15.0 * 20);
        metrics.add(new HealthMetric("Revenue Share", revShare, 15.0, revPts, 20,
                revShare >= 15 ? "GOOD" : revShare >= 8 ? "FAIR" : "POOR"));
        totalPoints += revPts;

        // 2. Offer Redemption Activity (target: 5+ offer bookings/quarter) — max 20 points
        int offerBk = overview.loyaltyOfferBookings();
        int offerPts = (int) Math.min(20, (offerBk / 5.0) * 20);
        metrics.add(new HealthMetric("Offer Redemptions", offerBk, 5, offerPts, 20,
                offerBk >= 5 ? "GOOD" : offerBk >= 2 ? "FAIR" : "POOR"));
        totalPoints += offerPts;

        // 3. Player Growth (target: positive new players) — max 20 points
        int newPlayers = lifecycle.newPlayers();
        int growthPts = Math.min(20, newPlayers * 5);
        metrics.add(new HealthMetric("New Players", newPlayers, 4, growthPts, 20,
                newPlayers >= 4 ? "GOOD" : newPlayers >= 1 ? "FAIR" : "POOR"));
        totalPoints += growthPts;

        // 4. Churn Rate (target: <10% of players) — max 20 points
        int totalPlayers = lifecycle.totalLoyaltyPlayers();
        double churnRate = totalPlayers > 0 ? (double) lifecycle.churnedPlayers() / totalPlayers * 100 : 0;
        int churnPts = churnRate <= 10 ? 20 : churnRate <= 25 ? 12 : churnRate <= 40 ? 6 : 0;
        metrics.add(new HealthMetric("Churn Rate", r(churnRate), 10.0, churnPts, 20,
                churnRate <= 10 ? "GOOD" : churnRate <= 25 ? "FAIR" : "POOR"));
        totalPoints += churnPts;

        // 5. Loyalty Revenue Trend (target: growing MoM) — max 20 points
        double growthRate = 0;
        if (trends.size() >= 2) {
            List<LoyaltyMonthlyTrend> recent = trends.subList(Math.max(0, trends.size() - 3), trends.size());
            List<LoyaltyMonthlyTrend> earlier = trends.subList(0, Math.min(3, trends.size()));
            double recentAvg = recent.stream().mapToDouble(LoyaltyMonthlyTrend::loyaltyRevenue).average().orElse(0);
            double earlierAvg = earlier.stream().mapToDouble(LoyaltyMonthlyTrend::loyaltyRevenue).average().orElse(0);
            growthRate = earlierAvg > 0 ? ((recentAvg - earlierAvg) / earlierAvg) * 100 : 0;
        }
        int trendPts = growthRate >= 10 ? 20 : growthRate >= 0 ? 14 : growthRate >= -10 ? 8 : 0;
        metrics.add(new HealthMetric("Revenue Trend", r(growthRate), 10.0, trendPts, 20,
                growthRate >= 10 ? "GOOD" : growthRate >= 0 ? "FAIR" : "POOR"));
        totalPoints += trendPts;

        // Grade and color
        String grade, color;
        if (totalPoints >= 80) { grade = "A"; color = "#057a50"; }
        else if (totalPoints >= 60) { grade = "B"; color = "#406cc2"; }
        else if (totalPoints >= 40) { grade = "C"; color = "#f59e0b"; }
        else if (totalPoints >= 20) { grade = "D"; color = "#ef4444"; }
        else { grade = "F"; color = "#991b1b"; }

        return new LoyaltyHealthScore(totalPoints, grade, color, metrics);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Long resolvePropertyId(String propertyCode) {
        try {
            return jdbc.queryForObject(
                    "SELECT propertyId FROM property WHERE propertyCode = ? AND isActive = 1 AND isDeleted = 0",
                    Long.class, propertyCode);
        } catch (Exception e) {
            return null;
        }
    }

    private static double r(double val) {
        return Math.round(val * 100.0) / 100.0;
    }
}
