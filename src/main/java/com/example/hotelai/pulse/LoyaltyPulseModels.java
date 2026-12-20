package com.example.hotelai.pulse;

import java.util.List;

/**
 * Data models for Loyalty-specific Pulse analytics.
 * Focuses on tier performance, segment revenue, offer redemption, and loyalty forecasting.
 */
public class LoyaltyPulseModels {

    /** Full loyalty analytics response. */
    public record LoyaltyPulseData(
            String propertyCode,
            String generatedAt,
            LoyaltyOverview overview,
            List<TierPerformance> tierBreakdown,
            List<SegmentPerformance> segmentBreakdown,
            List<OfferPerformance> offerPerformance,
            List<LoyaltyMonthlyTrend> monthlyTrends,
            LoyaltyForecast forecast,
            List<LoyaltyPlayerRisk> atRiskPlayers,
            PlayerLifecycle lifecycle,
            LoyaltyHealthScore healthScore
    ) {}

    /** High-level loyalty vs non-loyalty split. */
    public record LoyaltyOverview(
            int loyaltyBookings,
            int nonLoyaltyBookings,
            double loyaltyRevenue,
            double nonLoyaltyRevenue,
            double loyaltySharePercent,
            double loyaltyAvgValue,
            double nonLoyaltyAvgValue,
            int loyaltyOfferBookings,
            double loyaltyOfferRevenue
    ) {}

    /** Revenue and bookings by tier. */
    public record TierPerformance(
            String tierCode,
            int bookings,
            double revenue,
            double avgValue,
            int uniquePlayers,
            double revenueSharePercent
    ) {}

    /** Revenue and bookings by segment. */
    public record SegmentPerformance(
            String segment,
            int bookings,
            double revenue,
            double avgValue,
            int uniquePlayers
    ) {}

    /** Performance of individual loyalty offers. */
    public record OfferPerformance(
            String offerCode,
            int bookings,
            double revenue,
            double avgValue,
            int uniquePlayers,
            double conversionIndicator
    ) {}

    /** Monthly loyalty trend with pace comparison. */
    public record LoyaltyMonthlyTrend(
            String month,
            int loyaltyBookings,
            int nonLoyaltyBookings,
            double loyaltyRevenue,
            double nonLoyaltyRevenue,
            double loyaltySharePercent
    ) {}

    /** Revenue forecast based on loyalty booking velocity. */
    public record LoyaltyForecast(
            double projectedLoyaltyRevenue,
            double projectedTotalRevenue,
            double loyaltyGrowthRate,
            int projectedLoyaltyBookings,
            String projectionBasis,
            String riskAssessment
    ) {}

    /** Players at risk of churn (no recent loyalty bookings). */
    public record LoyaltyPlayerRisk(
            String guestAccountId,
            String lastTierCode,
            int totalBookings,
            double totalRevenue,
            int daysSinceLastVisit,
            String riskLevel
    ) {}

    // ── Player Lifecycle ─────────────────────────────────────────────────────

    /** Lifecycle stage distribution for all loyalty players at this property. */
    public record PlayerLifecycle(
            int totalLoyaltyPlayers,
            int newPlayers,
            int activePlayers,
            int loyalPlayers,
            int atRiskPlayers,
            int churnedPlayers,
            int newVsPriorMonth,
            int churnedVsPriorMonth
    ) {}

    // ── Loyalty Health Score ─────────────────────────────────────────────────

    /** Composite loyalty program health score (0–100). */
    public record LoyaltyHealthScore(
            int score,
            String grade,
            String color,
            List<HealthMetric> metrics
    ) {}

    /** Individual sub-metric contributing to the health score. */
    public record HealthMetric(
            String name,
            double value,
            double target,
            int points,
            int maxPoints,
            String status
    ) {}
}
