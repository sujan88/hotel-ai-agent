package com.example.hotelai.pulse;

import java.util.List;

/**
 * Data models for the Property Pulse Dashboard.
 * All records are JSON-serializable for the REST API.
 */
public class PulseModels {

    /** Top-level pulse response for a single property. */
    public record PulseData(
            String propertyCode,
            String propertyName,
            String generatedAt,
            RevenuePace revenue,
            OccupancySnapshot occupancy,
            List<ChannelMix> channels,
            List<AddonPerformance> topAddons,
            CompBurnRate compBurn,
            BookingVelocity velocity,
            CancellationAlert cancellations,
            List<MonthlyTrend> monthlyTrends
    ) {}

    /** Revenue this month vs prior month with delta. */
    public record RevenuePace(
            double thisMonth,
            double lastMonth,
            double deltaPercent,
            int bookingsThisMonth,
            int bookingsLastMonth,
            double avgBookingValue
    ) {}

    /** Forward-looking occupancy for the next 7 and 30 days. */
    public record OccupancySnapshot(
            int totalRoomsNext7Days,
            int soldNext7Days,
            double occupancyPctNext7Days,
            int totalRoomsNext30Days,
            int soldNext30Days,
            double occupancyPctNext30Days
    ) {}

    /** Booking source channel breakdown. */
    public record ChannelMix(
            String channel,
            int bookings,
            double revenue,
            double avgValue,
            double sharePercent
    ) {}

    /** Top-performing addons by booking count. */
    public record AddonPerformance(
            String addonName,
            int timesBooked,
            double totalRevenue,
            double avgPrice,
            int upsellCount
    ) {}

    /** Comp night usage vs allocation for the current month. */
    public record CompBurnRate(
            int allocatedThisMonth,
            int usedThisMonth,
            int cancelledThisMonth,
            double burnPercent,
            int uniquePlayers,
            String status  // "OK", "WARNING", "CRITICAL"
    ) {}

    /** Booking velocity: how fast are reservations coming in. */
    public record BookingVelocity(
            int bookingsLast7Days,
            int bookingsLast30Days,
            double avgPerDay7,
            double avgPerDay30,
            double velocityDelta  // 7-day vs 30-day pace comparison
    ) {}

    /** Cancellation rate alert. */
    public record CancellationAlert(
            int totalBookingsThisMonth,
            int cancellationsThisMonth,
            double cancelRatePercent,
            double priorMonthCancelRate,
            String severity  // "LOW", "MEDIUM", "HIGH"
    ) {}

    /** Monthly revenue and booking trend data point. */
    public record MonthlyTrend(
            String month,
            int bookings,
            double revenue,
            int cancellations,
            double cancelRate
    ) {}

    /** Lightweight property info for the selector dropdown. */
    public record PropertySummary(
            long propertyId,
            String propertyCode,
            String propertyName,
            int numberOfRooms
    ) {}
}
