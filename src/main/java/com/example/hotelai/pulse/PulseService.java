package com.example.hotelai.pulse;

import com.example.hotelai.pulse.PulseModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Analytics engine for the Property Pulse dashboard.
 * Runs pre-built SQL queries against the PlayerData MySQL database
 * and assembles structured results for the REST API.
 */
@Service
public class PulseService {

    private static final Logger log = LoggerFactory.getLogger(PulseService.class);

    private final JdbcTemplate jdbc;

    public PulseService(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Build the full pulse snapshot for a given property.
     */
    public PulseData buildPulse(String propertyCode) {
        long start = System.currentTimeMillis();
        log.info("Building pulse for property: {}", propertyCode);

        Long propertyId = resolvePropertyId(propertyCode);
        String propertyName = resolvePropertyName(propertyCode);
        if (propertyId == null) {
            throw new IllegalArgumentException("Property not found: " + propertyCode);
        }

        RevenuePace revenue = getRevenuePace(propertyId);
        OccupancySnapshot occupancy = getOccupancy(propertyId);
        List<ChannelMix> channels = getChannelMix(propertyId);
        List<AddonPerformance> addons = getTopAddons(propertyId);
        CompBurnRate compBurn = getCompBurnRate(propertyId);
        BookingVelocity velocity = getBookingVelocity(propertyId);
        CancellationAlert cancellations = getCancellationAlert(propertyId);
        List<MonthlyTrend> trends = getMonthlyTrends(propertyId);

        log.info("Pulse for {} built in {}ms", propertyCode, System.currentTimeMillis() - start);

        return new PulseData(
                propertyCode,
                propertyName,
                LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                revenue, occupancy, channels, addons,
                compBurn, velocity, cancellations, trends
        );
    }

    /**
     * List all active properties for the dropdown selector.
     */
    public List<PropertySummary> listProperties() {
        return jdbc.query("""
                SELECT propertyId, propertyCode, propertyName, COALESCE(numberOfRooms, 0) as numberOfRooms
                FROM property
                WHERE isActive = 1 AND isDeleted = 0 AND propertyCode IS NOT NULL
                ORDER BY propertyCode
                """, (rs, i) -> new PropertySummary(
                rs.getLong("propertyId"),
                rs.getString("propertyCode"),
                cleanName(rs.getString("propertyName")),
                rs.getInt("numberOfRooms")
        ));
    }

    // ── Revenue Pace ─────────────────────────────────────────────────────────

    private RevenuePace getRevenuePace(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(SUM(CASE WHEN arrivalDate >= DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN total ELSE 0 END), 0) as thisMonth,
                  COALESCE(SUM(CASE WHEN arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                       AND arrivalDate < DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN total ELSE 0 END), 0) as lastMonth,
                  COALESCE(SUM(CASE WHEN arrivalDate >= DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN 1 ELSE 0 END), 0) as bookingsThisMonth,
                  COALESCE(SUM(CASE WHEN arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                       AND arrivalDate < DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN 1 ELSE 0 END), 0) as bookingsLastMonth
                FROM roomres
                WHERE propertyId = ? AND isCancelled = 0
                  AND arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                """;
        return jdbc.queryForObject(sql, (rs, i) -> {
            double thisMonth = rs.getDouble("thisMonth");
            double lastMonth = rs.getDouble("lastMonth");
            int bkThisMonth = rs.getInt("bookingsThisMonth");
            int bkLastMonth = rs.getInt("bookingsLastMonth");
            double delta = lastMonth > 0 ? ((thisMonth - lastMonth) / lastMonth) * 100 : 0;
            double avg = bkThisMonth > 0 ? thisMonth / bkThisMonth : 0;
            return new RevenuePace(thisMonth, lastMonth, round(delta), bkThisMonth, bkLastMonth, round(avg));
        }, propertyId);
    }

    // ── Occupancy ────────────────────────────────────────────────────────────

    private OccupancySnapshot getOccupancy(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(SUM(CASE WHEN date <= DATE_ADD(CURDATE(), INTERVAL 7 DAY) THEN roomInventory ELSE 0 END), 0) as rooms7,
                  COALESCE(SUM(CASE WHEN date <= DATE_ADD(CURDATE(), INTERVAL 7 DAY) THEN COALESCE(roomsSold, 0) ELSE 0 END), 0) as sold7,
                  COALESCE(SUM(roomInventory), 0) as rooms30,
                  COALESCE(SUM(COALESCE(roomsSold, 0)), 0) as sold30
                FROM dayinventory
                WHERE propertyId = ?
                  AND date >= CURDATE()
                  AND date <= DATE_ADD(CURDATE(), INTERVAL 30 DAY)
                """;
        return jdbc.queryForObject(sql, (rs, i) -> {
            int rooms7 = rs.getInt("rooms7");
            int sold7 = rs.getInt("sold7");
            int rooms30 = rs.getInt("rooms30");
            int sold30 = rs.getInt("sold30");
            double pct7 = rooms7 > 0 ? (double) sold7 / rooms7 * 100 : 0;
            double pct30 = rooms30 > 0 ? (double) sold30 / rooms30 * 100 : 0;
            return new OccupancySnapshot(rooms7, sold7, round(pct7), rooms30, sold30, round(pct30));
        }, propertyId);
    }

    // ── Channel Mix ──────────────────────────────────────────────────────────

    private List<ChannelMix> getChannelMix(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(bookingSource, 'Unknown') as channel,
                  COUNT(*) as bookings,
                  COALESCE(SUM(total), 0) as revenue,
                  COALESCE(AVG(total), 0) as avgValue
                FROM roomres
                WHERE propertyId = ? AND isCancelled = 0
                  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 3 MONTH)
                GROUP BY bookingSource
                ORDER BY bookings DESC
                LIMIT 8
                """;
        List<Map<String, Object>> rows = jdbc.queryForList(sql, propertyId);
        int totalBookings = rows.stream().mapToInt(r -> ((Number) r.get("bookings")).intValue()).sum();

        return rows.stream().map(r -> {
            int bk = ((Number) r.get("bookings")).intValue();
            double share = totalBookings > 0 ? (double) bk / totalBookings * 100 : 0;
            return new ChannelMix(
                    mapChannelName((String) r.get("channel")),
                    bk,
                    round(((Number) r.get("revenue")).doubleValue()),
                    round(((Number) r.get("avgValue")).doubleValue()),
                    round(share)
            );
        }).toList();
    }

    // ── Top Addons ───────────────────────────────────────────────────────────

    private List<AddonPerformance> getTopAddons(Long propertyId) {
        String sql = """
                SELECT
                  a.name as addonName,
                  COUNT(*) as timesBooked,
                  COALESCE(SUM(a.total), 0) as totalRevenue,
                  COALESCE(AVG(a.total), 0) as avgPrice,
                  COALESCE(SUM(a.isUpSellRes), 0) as upsellCount
                FROM addonres a
                JOIN roomres r ON a.roomResId = r.roomResId
                WHERE r.propertyId = ? AND r.isCancelled = 0
                  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 3 MONTH)
                GROUP BY a.name
                ORDER BY timesBooked DESC
                LIMIT 6
                """;
        return jdbc.query(sql, (rs, i) -> new AddonPerformance(
                rs.getString("addonName"),
                rs.getInt("timesBooked"),
                round(rs.getDouble("totalRevenue")),
                round(rs.getDouble("avgPrice")),
                rs.getInt("upsellCount")
        ), propertyId);
    }

    // ── Comp Burn Rate ───────────────────────────────────────────────────────

    private CompBurnRate getCompBurnRate(Long propertyId) {
        String sql = """
                SELECT
                  COUNT(*) as total,
                  SUM(CASE WHEN isCancelled = 0 THEN 1 ELSE 0 END) as active,
                  SUM(isCancelled) as cancelled,
                  COUNT(DISTINCT accountId) as players
                FROM controlsegment_compnight
                WHERE property_id = ?
                  AND comp_night >= DATE_FORMAT(CURDATE(), '%Y-%m-01')
                  AND comp_night < DATE_FORMAT(DATE_ADD(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                """;

        // Get the monthly limit from comp_restrictions_rules
        String limitSql = """
                SELECT COALESCE(SUM(maxNightMonth), 0) as monthlyLimit
                FROM comp_restrictions_rules
                WHERE propertyId = ?
                """;

        int monthlyLimit = jdbc.queryForObject(limitSql, Integer.class, propertyId);
        // If no rules exist, assume a reasonable default for display
        int effectiveLimit = monthlyLimit > 0 ? monthlyLimit : 30;

        return jdbc.queryForObject(sql, (rs, i) -> {
            int active = rs.getInt("active");
            int cancelled = rs.getInt("cancelled");
            int players = rs.getInt("players");
            double burn = effectiveLimit > 0 ? (double) active / effectiveLimit * 100 : 0;
            String status = burn >= 80 ? "CRITICAL" : burn >= 50 ? "WARNING" : "OK";
            return new CompBurnRate(effectiveLimit, active, cancelled, round(burn), players, status);
        }, propertyId);
    }

    // ── Booking Velocity ─────────────────────────────────────────────────────

    private BookingVelocity getBookingVelocity(Long propertyId) {
        String sql = """
                SELECT
                  COALESCE(SUM(CASE WHEN created >= DATE_SUB(NOW(), INTERVAL 7 DAY) THEN 1 ELSE 0 END), 0) as last7,
                  COALESCE(SUM(CASE WHEN created >= DATE_SUB(NOW(), INTERVAL 30 DAY) THEN 1 ELSE 0 END), 0) as last30
                FROM roomres
                WHERE propertyId = ? AND isCancelled = 0
                  AND created >= DATE_SUB(NOW(), INTERVAL 30 DAY)
                """;
        return jdbc.queryForObject(sql, (rs, i) -> {
            int last7 = rs.getInt("last7");
            int last30 = rs.getInt("last30");
            double avg7 = last7 / 7.0;
            double avg30 = last30 / 30.0;
            double delta = avg30 > 0 ? ((avg7 - avg30) / avg30) * 100 : 0;
            return new BookingVelocity(last7, last30, round(avg7), round(avg30), round(delta));
        }, propertyId);
    }

    // ── Cancellation Alert ───────────────────────────────────────────────────

    private CancellationAlert getCancellationAlert(Long propertyId) {
        String sql = """
                SELECT
                  SUM(CASE WHEN arrivalDate >= DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN 1 ELSE 0 END) as totalThisMonth,
                  SUM(CASE WHEN arrivalDate >= DATE_FORMAT(CURDATE(), '%Y-%m-01') AND isCancelled = 1 THEN 1 ELSE 0 END) as cancelledThisMonth,
                  SUM(CASE WHEN arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                       AND arrivalDate < DATE_FORMAT(CURDATE(), '%Y-%m-01') THEN 1 ELSE 0 END) as totalLastMonth,
                  SUM(CASE WHEN arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                       AND arrivalDate < DATE_FORMAT(CURDATE(), '%Y-%m-01') AND isCancelled = 1 THEN 1 ELSE 0 END) as cancelledLastMonth
                FROM roomres
                WHERE propertyId = ?
                  AND arrivalDate >= DATE_FORMAT(DATE_SUB(CURDATE(), INTERVAL 1 MONTH), '%Y-%m-01')
                """;
        return jdbc.queryForObject(sql, (rs, i) -> {
            int totalThis = rs.getInt("totalThisMonth");
            int cancelThis = rs.getInt("cancelledThisMonth");
            int totalLast = rs.getInt("totalLastMonth");
            int cancelLast = rs.getInt("cancelledLastMonth");
            double rateThis = totalThis > 0 ? (double) cancelThis / totalThis * 100 : 0;
            double rateLast = totalLast > 0 ? (double) cancelLast / totalLast * 100 : 0;
            String severity = rateThis > 30 ? "HIGH" : rateThis > 15 ? "MEDIUM" : "LOW";
            return new CancellationAlert(totalThis, cancelThis, round(rateThis), round(rateLast), severity);
        }, propertyId);
    }

    // ── Monthly Trends ───────────────────────────────────────────────────────

    private List<MonthlyTrend> getMonthlyTrends(Long propertyId) {
        String sql = """
                SELECT
                  DATE_FORMAT(arrivalDate, '%Y-%m') as month,
                  SUM(CASE WHEN isCancelled = 0 THEN 1 ELSE 0 END) as bookings,
                  COALESCE(SUM(CASE WHEN isCancelled = 0 THEN total ELSE 0 END), 0) as revenue,
                  SUM(isCancelled) as cancellations
                FROM roomres
                WHERE propertyId = ?
                  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
                GROUP BY DATE_FORMAT(arrivalDate, '%Y-%m')
                ORDER BY month ASC
                """;
        return jdbc.query(sql, (rs, i) -> {
            int bookings = rs.getInt("bookings");
            int cancellations = rs.getInt("cancellations");
            int total = bookings + cancellations;
            double rate = total > 0 ? (double) cancellations / total * 100 : 0;
            return new MonthlyTrend(
                    rs.getString("month"),
                    bookings,
                    round(rs.getDouble("revenue")),
                    cancellations,
                    round(rate)
            );
        }, propertyId);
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

    private String resolvePropertyName(String propertyCode) {
        try {
            String raw = jdbc.queryForObject(
                    "SELECT propertyName FROM property WHERE propertyCode = ? AND isActive = 1 AND isDeleted = 0",
                    String.class, propertyCode);
            return cleanName(raw);
        } catch (Exception e) {
            return propertyCode;
        }
    }

    /** Strip multi-language prefixes (lang=en ... lang=it ...) from property/room names. */
    private static String cleanName(String raw) {
        if (raw == null) return "";
        // Extract the English name (after "lang=en " prefix)
        if (raw.contains("lang=en ")) {
            int start = raw.indexOf("lang=en ") + 8;
            int end = raw.indexOf("lang=", start);
            return end > start ? raw.substring(start, end).trim() : raw.substring(start).trim();
        }
        return raw.trim();
    }

    /** Map raw bookingSource codes to human-readable channel names. */
    private static String mapChannelName(String source) {
        if (source == null) return "Unknown";
        return switch (source) {
            case "HWEB" -> "Website (IBE)";
            case "PMS" -> "PMS Direct";
            case "CALLC" -> "Call Center";
            case "Ch Mgr" -> "Channel Manager";
            case "RATEMATCH" -> "Rate Match";
            case "PolyAI" -> "AI Agent (PolyAI)";
            case "TBLT" -> "Tablet";
            case "HMOB" -> "Mobile App";
            case "Direct" -> "Direct";
            case "Rooming List" -> "Rooming List";
            default -> {
                if (source.startsWith("GDS")) yield "GDS";
                yield source;
            }
        };
    }

    private static double round(double val) {
        return Math.round(val * 100.0) / 100.0;
    }
}
