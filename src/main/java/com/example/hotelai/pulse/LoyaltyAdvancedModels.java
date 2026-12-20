package com.example.hotelai.pulse;

import java.util.List;

/**
 * Models for Comp Night ROI and Tier/Segment Migration features.
 */
public class LoyaltyAdvancedModels {

    /** Full response for the loyalty-advanced endpoint. */
    public record LoyaltyAdvancedData(
            String propertyCode,
            String generatedAt,
            CompRoi compRoi,
            List<TierMigration> tierMigrations,
            List<SegmentMigration> segmentMigrations
    ) {}

    // ── Comp Night ROI ───────────────────────────────────────────────────────

    /** Aggregate comp night ROI summary. */
    public record CompRoi(
            int totalCompNights,
            double estimatedCompCost,
            double avgCompNightValue,
            double compPlayerTotalRevenue,
            double compPlayerAddonRevenue,
            double nonCompPlayerAddonPerPlayer,
            double compPlayerAddonPerPlayer,
            double addonUpliftMultiple,
            double roiRatio,
            int compPlayerCount,
            int nonCompPlayerCount,
            List<CompPlayerRoi> topPlayers
    ) {}

    /** Per-player comp ROI detail. */
    public record CompPlayerRoi(
            String accountId,
            String tierCode,
            int compNights,
            double compCostEstimate,
            int totalStays,
            double totalRevenue,
            double addonRevenue,
            double netReturn,
            double roiMultiple
    ) {}

    // ── Tier Migration ───────────────────────────────────────────────────────

    /** A detected tier change for a player. */
    public record TierMigration(
            String accountId,
            String fromTier,
            String toTier,
            String fromDate,
            String toDate,
            String direction,
            int staysInNewTier
    ) {}

    // ── Segment Migration ────────────────────────────────────────────────────

    /** A detected control segment change for a player. */
    public record SegmentMigration(
            String accountId,
            String fromSegment,
            String toSegment,
            String firstDateInNew,
            String lastDateInNew,
            int nightsInNewSegment,
            String direction
    ) {}
}
