package com.example.hotelai.playerdata.repository;

import com.example.hotelai.playerdata.model.PlayerPreferenceModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read-only access to the PlayerData MySQL database (hotel_demo) —
 * property lookup, comp restriction rules, and comp night queries.
 *
 * All reads are SELECT-only. No writes to the PlayerData DB.
 */
@Repository
public class PlayerDataCompRepository {

    private static final Logger log = LoggerFactory.getLogger(PlayerDataCompRepository.class);

    private final JdbcTemplate jdbc;

    public PlayerDataCompRepository(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ── Property lookup ──────────────────────────────────────────────────────

    /**
     * Resolve a short property code (e.g. "DEMO1") to the numeric propertyId.
     *
     * The UI "Property codes" field contains these short codes; ALL other database
     * tools require the numeric propertyId.  Always call this first when you have
     * a property code from the session context.
     *
     *   SELECT propertyId FROM property WHERE propertyCode = 'DEMO1'  → "33"
     */
    public Optional<PropertyInfo> getPropertyByCode(String propertyCode) {
        log.debug("getPropertyByCode propertyCode={}", propertyCode);
        String sql = """
                SELECT propertyId, propertyCode, propertyName
                FROM property
                WHERE propertyCode = ?
                  AND (isDeleted IS NULL OR isDeleted = 0)
                LIMIT 1
                """;
        List<PropertyInfo> rows = jdbc.query(sql,
                (rs, n) -> new PropertyInfo(
                        rs.getString("propertyId"),
                        rs.getString("propertyCode"),
                        rs.getString("propertyName")),
                propertyCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * List all active properties — useful for showing which property codes are
     * available and what their numeric propertyIds are.
     */
    public List<PropertyInfo> listProperties() {
        log.debug("listProperties");
        String sql = """
                SELECT propertyId, propertyCode, propertyName
                FROM property
                WHERE (isDeleted IS NULL OR isDeleted = 0)
                  AND (isActive IS NULL OR isActive = 1)
                ORDER BY propertyCode
                """;
        return jdbc.query(sql,
                (rs, n) -> new PropertyInfo(
                        rs.getString("propertyId"),
                        rs.getString("propertyCode"),
                        rs.getString("propertyName")));
    }

    /**
     * Fetch the calendar week start day for a property from portal_config.
     *
     * PlayerData reads portal_config.calendarStartDay (a DayOfWeek name string such
     * as "SUNDAY" or "MONDAY") via the portal linked to the property's subdomain.
     * If no portal is found the default is SUNDAY — matching PlayerData's own default.
     *
     * Used to compute weekly comp-night windows that align exactly with what the
     * availability engine counts.
     */
    DayOfWeek getCalendarStartDay(String propertyId) {
        try {
            // property → propertySubdomain → portal.subdomain → portal_config.calendarStartDay
            List<String> rows = jdbc.queryForList(
                    "SELECT pc.calendarStartDay " +
                    "FROM portal_config pc " +
                    "JOIN portal p ON p.portalId = pc.portalId " +
                    "JOIN property prop ON prop.propertySubdomain = p.subdomain " +
                    "WHERE prop.propertyId = ? " +
                    "LIMIT 1",
                    String.class, propertyId);
            if (!rows.isEmpty() && rows.get(0) != null) {
                return DayOfWeek.valueOf(rows.get(0).toUpperCase());
            }
        } catch (Exception e) {
            log.debug("getCalendarStartDay: could not resolve portal for propertyId={}, defaulting to SUNDAY", propertyId);
        }
        return DayOfWeek.SUNDAY; // PlayerData default
    }

    /**
     * Compute the start of the calendar week that contains {@code date}, using the
     * property's configured week start day (from portal_config, default SUNDAY).
     *
     * Mirrors DateUtil.getCompWeeksList: roll back to the nearest prior occurrence
     * of the start day.  If {@code date} is already that day, it is the start.
     */
    static LocalDate weekStart(LocalDate date, DayOfWeek startDay) {
        // TemporalAdjusters.previousOrSame rolls back to startDay (inclusive)
        return date.with(TemporalAdjusters.previousOrSame(startDay));
    }

    /**
     * Internal helper: accept either a numeric propertyId string OR a short
     * property code (e.g. "DEMO1") and always return the numeric propertyId.
     *
     * This makes all comp tools robust against the LLM passing a property code
     * instead of the numeric ID — so counts never silently return 0.
     */
    String resolveNumericPropertyId(String propertyIdOrCode) {
        if (propertyIdOrCode == null) return null;
        // If it looks numeric, use it directly.
        if (propertyIdOrCode.matches("\\d+")) return propertyIdOrCode;
        // Otherwise treat it as a property code and look it up.
        return getPropertyByCode(propertyIdOrCode)
                .map(PropertyInfo::propertyId)
                .orElseGet(() -> {
                    log.warn("resolveNumericPropertyId: could not resolve '{}' to a propertyId", propertyIdOrCode);
                    return propertyIdOrCode; // fall back to original value
                });
    }

    // ── control_segment + comp_restrictions_rules ────────────────────

    /**
     * Resolve a player's segmentId to a control_segment row.
     *
     * IMPORTANT: the player's "segmentId" (e.g. 4) is stored as controlSegmentName,
     * NOT controlSegmentId. controlSegmentId is an internal PK used only in
     * comp_restrictions_rules.segmentId.
     *
     * @param segmentId  player's segment value — matches control_segment.controlSegmentName
     * @param propertyId property to scope the lookup
     */
    public Optional<ControlSegment> getControlSegment(long segmentId, String propertyId) {
        propertyId = resolveNumericPropertyId(propertyId);
        log.debug("getControlSegment segmentId={} propertyId={}", segmentId, propertyId);
        String sql = """
                SELECT controlSegmentId, controlSegmentName, propertyId
                FROM control_segment
                WHERE controlSegmentName = ?
                  AND propertyId = ?
                LIMIT 1
                """;
        List<ControlSegment> rows = jdbc.query(sql,
                (rs, n) -> new ControlSegment(
                        rs.getLong("controlSegmentId"),
                        rs.getString("controlSegmentName"),
                        rs.getString("propertyId")),
                String.valueOf(segmentId), propertyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * Get the comp restriction rule for a specific segment + property combination.
     *
     * IMPORTANT: the player's "segmentId" (e.g. 4) is control_segment.controlSegmentName.
     * comp_restrictions_rules.segmentId is the internal control_segment.controlSegmentId PK.
     * We resolve via JOIN so callers can pass the player-facing segment value directly.
     *
     * @param segmentId  player's segment value — matches control_segment.controlSegmentName
     * @param propertyId property to scope the rule
     */
    public Optional<CompRestrictionRule> getCompRestrictionRule(long segmentId, String propertyId) {
        propertyId = resolveNumericPropertyId(propertyId);
        log.debug("getCompRestrictionRule segmentId={} propertyId={}", segmentId, propertyId);
        String sql = """
                SELECT r.compResRuleId, r.segmentId, r.propertyId,
                       r.minLeadTime, r.maxLeadTime,
                       r.maxNightMonth, r.maxNightWeek, r.maxNightPerStay,
                       r.maxRoomsDay, r.gapNights, r.countNoShow,
                       s.controlSegmentName
                FROM comp_restrictions_rules r
                JOIN control_segment s
                  ON s.controlSegmentId = r.segmentId
                  AND s.propertyId = r.propertyId
                WHERE s.controlSegmentName = ?
                  AND r.propertyId = ?
                  AND (r.isDeleted = 0 OR r.isDeleted IS NULL)
                LIMIT 1
                """;
        List<CompRestrictionRule> rows = jdbc.query(sql,
                (rs, n) -> new CompRestrictionRule(
                        rs.getLong("compResRuleId"),
                        rs.getLong("segmentId"),
                        rs.getString("controlSegmentName"),
                        rs.getString("propertyId"),
                        rs.getObject("minLeadTime")    != null ? rs.getInt("minLeadTime")    : null,
                        rs.getObject("maxLeadTime")    != null ? rs.getInt("maxLeadTime")    : null,
                        rs.getObject("maxNightMonth")  != null ? rs.getInt("maxNightMonth")  : null,
                        rs.getObject("maxNightWeek")   != null ? rs.getInt("maxNightWeek")   : null,
                        rs.getObject("maxNightPerStay")!= null ? rs.getInt("maxNightPerStay"): null,
                        rs.getObject("maxRoomsDay")    != null ? rs.getInt("maxRoomsDay")    : null,
                        rs.getObject("gapNights")      != null ? rs.getInt("gapNights")      : null,
                        rs.getBoolean("countNoShow")),
                String.valueOf(segmentId), propertyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * List all active comp restriction rules for a property — one row per segment.
     * Useful for understanding all tiers configured for a property.
     */
    public List<CompRestrictionRule> listCompRestrictionRulesForProperty(String propertyId) {
        propertyId = resolveNumericPropertyId(propertyId);
        log.debug("listCompRestrictionRulesForProperty propertyId={}", propertyId);
        String sql = """
                SELECT r.compResRuleId, r.segmentId, r.propertyId,
                       r.minLeadTime, r.maxLeadTime,
                       r.maxNightMonth, r.maxNightWeek, r.maxNightPerStay,
                       r.maxRoomsDay, r.gapNights, r.countNoShow,
                       s.controlSegmentName
                FROM comp_restrictions_rules r
                LEFT JOIN control_segment s ON s.controlSegmentId = r.segmentId
                WHERE r.propertyId = ?
                  AND (r.isDeleted = 0 OR r.isDeleted IS NULL)
                ORDER BY s.controlSegmentName
                """;
        return jdbc.query(sql,
                (rs, n) -> new CompRestrictionRule(
                        rs.getLong("compResRuleId"),
                        rs.getLong("segmentId"),
                        rs.getString("controlSegmentName"),
                        rs.getString("propertyId"),
                        rs.getObject("minLeadTime")    != null ? rs.getInt("minLeadTime")    : null,
                        rs.getObject("maxLeadTime")    != null ? rs.getInt("maxLeadTime")    : null,
                        rs.getObject("maxNightMonth")  != null ? rs.getInt("maxNightMonth")  : null,
                        rs.getObject("maxNightWeek")   != null ? rs.getInt("maxNightWeek")   : null,
                        rs.getObject("maxNightPerStay")!= null ? rs.getInt("maxNightPerStay"): null,
                        rs.getObject("maxRoomsDay")    != null ? rs.getInt("maxRoomsDay")    : null,
                        rs.getObject("gapNights")      != null ? rs.getInt("gapNights")      : null,
                        rs.getBoolean("countNoShow")),
                propertyId);
    }

    /**
     * Full comp-night eligibility check for a player on a proposed stay.
     *
     * Mirrors the logic in CompNightRestrictionsService:
     *   1. Resolve segmentId → controlSegmentName via control_segment
     *   2. Load the rule from comp_restrictions_rules
     *   3. Count used nights in controlsegment_compnight (month / week / stay windows)
     *   4. Check lead-time and gap constraints
     *   5. Return a CompEligibilityCheck with all dimensions + overall verdict
     *
     * Only COMMITTED, non-cancelled, non-changed, restriction-allowed records
     * count toward the limits — matching the availability API's exact logic.
     *
     * @param accountId    player's loyalty account ID
     * @param segmentId    control_segment.controlSegmentId from getPlayerInfo
     * @param propertyId   numeric propertyId string
     * @param arrivalDate  proposed check-in date
     * @param departureDate proposed check-out date
     */
    public CompEligibilityCheck checkPlayerCompEligibility(
            String accountId, long segmentId, String propertyId,
            LocalDate arrivalDate, LocalDate departureDate) {

        propertyId = resolveNumericPropertyId(propertyId);
        log.debug("checkPlayerCompEligibility accountId={} segmentId={} propertyId={} {} → {}",
                accountId, segmentId, propertyId, arrivalDate, departureDate);

        // 1 — resolve segmentId → segment name
        Optional<ControlSegment> segOpt = getControlSegment(segmentId, propertyId);
        String segmentName = segOpt.map(ControlSegment::controlSegmentName)
                .orElse(null);

        // 2 — load the rule
        Optional<CompRestrictionRule> ruleOpt = getCompRestrictionRule(segmentId, propertyId);

        Integer maxMonth    = ruleOpt.map(CompRestrictionRule::maxNightMonth).orElse(null);
        Integer maxWeek     = ruleOpt.map(CompRestrictionRule::maxNightWeek).orElse(null);
        Integer maxStay     = ruleOpt.map(CompRestrictionRule::maxNightPerStay).orElse(null);
        Integer minLead     = ruleOpt.map(CompRestrictionRule::minLeadTime).orElse(null);
        Integer maxLead     = ruleOpt.map(CompRestrictionRule::maxLeadTime).orElse(null);
        Integer gap         = ruleOpt.map(CompRestrictionRule::gapNights).orElse(null);

        // Base SQL for counting committed comp nights — by player+property only (matches PlayerData)
        final String baseCnt = """
                SELECT COUNT(*) FROM controlsegment_compnight
                WHERE accountId = ?
                  AND property_id = ?
                  AND status = 'COMMITTED'
                  AND isCancelled = 0
                  AND wasChanged = 0
                  AND isCompRestrictionRuleAllowed = 1
                """;

        // 3a — monthly window: first day of arrival month → last day
        long usedMonth = 0;
        if (maxMonth != null) {
            LocalDate monthStart = arrivalDate.withDayOfMonth(1);
            LocalDate monthEnd   = arrivalDate.withDayOfMonth(arrivalDate.lengthOfMonth());
            Long cnt = jdbc.queryForObject(
                    baseCnt + " AND comp_night >= ? AND comp_night <= ?",
                    Long.class,
                    accountId, propertyId,
                    monthStart.toString(), monthEnd.toString());
            usedMonth = cnt != null ? cnt : 0;
        }

        // 3b — weekly window: property-configured start day (portal_config.calendarStartDay,
        //      default SUNDAY — matches PlayerData's DateUtil.getCompWeeksList default)
        DayOfWeek calStartDay = getCalendarStartDay(propertyId);
        long usedWeek = 0;
        if (maxWeek != null) {
            LocalDate weekStart = weekStart(arrivalDate, calStartDay);
            LocalDate weekEnd   = weekStart.plusDays(6); // always 7-day windows
            Long cnt = jdbc.queryForObject(
                    baseCnt + " AND comp_night >= ? AND comp_night <= ?",
                    Long.class,
                    accountId, propertyId,
                    weekStart.toString(), weekEnd.toString());
            usedWeek = cnt != null ? cnt : 0;
        }

        // 3c — per-stay window: arrival → day before departure
        long usedStay = 0;
        if (maxStay != null) {
            LocalDate stayEnd = departureDate.minusDays(1);
            Long cnt = jdbc.queryForObject(
                    baseCnt + " AND comp_night >= ? AND comp_night <= ?",
                    Long.class,
                    accountId, propertyId,
                    arrivalDate.toString(), stayEnd.toString());
            usedStay = cnt != null ? cnt : 0;
        }

        // 4a — lead time check
        long daysUntilArrival = LocalDate.now().until(arrivalDate, ChronoUnit.DAYS);
        boolean leadTimeOk = (minLead == null || daysUntilArrival >= minLead)
                          && (maxLead == null || daysUntilArrival <= maxLead);

        // 4b — gap nights check: find the most recent comp night
        String lastCompNight = null;
        boolean gapOk = true;
        if (gap != null) {
            List<String> recent = jdbc.query(
                    "SELECT comp_night FROM controlsegment_compnight " +
                    "WHERE accountId = ? AND property_id = ? " +
                    "  AND status = 'COMMITTED' AND isCancelled = 0 AND wasChanged = 0 " +
                    "ORDER BY comp_night DESC LIMIT 1",
                    (rs, n) -> rs.getString("comp_night"),
                    accountId, propertyId);
            if (!recent.isEmpty()) {
                lastCompNight = recent.get(0);
                LocalDate lastDate = LocalDate.parse(lastCompNight);
                // RT: PlayerData uses Math.abs(days) and strict > (not >=)
                // "if (!(gapNightsCalculated > gapNights)) FAIL"
                long daysSinceLast = Math.abs(lastDate.until(arrivalDate, ChronoUnit.DAYS));
                gapOk = daysSinceLast > gap;
            }
        }

        // 5 — compute remaining + overall verdict
        Integer remMonth = maxMonth != null ? (int) Math.max(0, maxMonth - usedMonth) : null;
        Integer remWeek  = maxWeek  != null ? (int) Math.max(0, maxWeek  - usedWeek)  : null;
        Integer remStay  = maxStay  != null ? (int) Math.max(0, maxStay  - usedStay)  : null;

        String reason = null;
        if (!leadTimeOk) {
            reason = "Lead time constraint failed: booking must be placed "
                   + (minLead != null ? minLead + "–" : "≤ ")
                   + (maxLead != null ? maxLead : "∞")
                   + " days before arrival (today is " + daysUntilArrival + " days out).";
        } else if (!gapOk) {
            reason = "Gap constraint failed: last comp night was " + lastCompNight
                   + " — must wait at least " + gap + " days between comp bookings.";
        } else if (remMonth != null && remMonth == 0) {
            reason = "Monthly limit reached: " + usedMonth + "/" + maxMonth + " comp nights used this month.";
        } else if (remWeek != null && remWeek == 0) {
            reason = "Weekly limit reached: " + usedWeek + "/" + maxWeek + " comp nights used this week.";
        } else if (remStay != null && remStay == 0) {
            reason = "Per-stay limit reached: " + usedStay + "/" + maxStay + " comp nights used for this stay.";
        }

        return new CompEligibilityCheck(
                accountId, segmentName, propertyId,
                arrivalDate.toString(), departureDate.toString(),
                maxMonth, usedMonth, remMonth,
                maxWeek,  usedWeek,  remWeek,
                maxStay,  usedStay,  remStay,
                minLead, maxLead, leadTimeOk,
                gap, lastCompNight, gapOk,
                reason == null, reason);
    }

    // ── controlsegment_compnight ──────────────────────────────────────────────

    /**
     * Comp nights for a player in a calendar date range.
     *
     * Mirrors: SELECT * FROM controlsegment_compnight
     *          WHERE accountId=? AND comp_night >= ? AND comp_night <= ?
     *
     * Only returns data for properties where enableCompRestrictions=1 in
     * loyalty_program_setting. Sorted most-recent first.
     */
    public List<CompNightRecord> getCompNightsByAccountId(
            String accountId, LocalDate startDate, LocalDate endDate) {
        log.debug("getCompNightsByAccountId accountId={} {} → {}", accountId, startDate, endDate);
        String sql = """
                SELECT compNightId, roomResId, controlSegment, accountId,
                       property_id, status, comp_night,
                       isCancelled, isCompRestrictionRuleAllowed,
                       created_on, last_updated_on
                FROM controlsegment_compnight
                WHERE accountId = ?
                  AND comp_night >= ?
                  AND comp_night <= ?
                ORDER BY comp_night DESC
                """;
        return jdbc.query(sql, this::mapCompNight,
                accountId, startDate.toString(), endDate.toString());
    }

    /**
     * All comp-night records for a specific roomResId.
     *
     * Mirrors: SELECT * FROM controlsegment_compnight WHERE roomResId=?
     */
    public List<CompNightRecord> getCompNightsByRoomResId(long roomResId) {
        log.debug("getCompNightsByRoomResId roomResId={}", roomResId);
        String sql = """
                SELECT compNightId, roomResId, controlSegment, accountId,
                       property_id, status, comp_night,
                       isCancelled, isCompRestrictionRuleAllowed,
                       created_on, last_updated_on
                FROM controlsegment_compnight
                WHERE roomResId = ?
                ORDER BY comp_night DESC
                """;
        return jdbc.query(sql, this::mapCompNight, roomResId);
    }

    /**
     * Aggregate comp-night stats for a player over the last N months.
     * Returns counts and distinct properties/segments for summary questions.
     */
    public CompNightSummary getCompNightSummary(String accountId, LocalDate since) {
        String sinceStr = since.toString();
        String today    = LocalDate.now().toString();
        log.debug("getCompNightSummary accountId={} since={}", accountId, sinceStr);

        String sql = """
                SELECT COUNT(*)                            AS total,
                       SUM(CASE WHEN isCancelled = 0 THEN 1 ELSE 0 END) AS active,
                       SUM(isCancelled)                    AS cancelled,
                       SUM(CASE WHEN isCompRestrictionRuleAllowed = 0 THEN 1 ELSE 0 END) AS blocked
                FROM controlsegment_compnight
                WHERE accountId = ?
                  AND comp_night >= ?
                """;

        record AggrRow(long total, long active, long cancelled, long blocked) {}
        AggrRow agg = jdbc.queryForObject(sql,
                (rs, n) -> new AggrRow(
                        rs.getLong("total"),
                        rs.getLong("active"),
                        rs.getLong("cancelled"),
                        rs.getLong("blocked")),
                accountId, sinceStr);

        List<String> properties = jdbc.queryForList(
                "SELECT DISTINCT property_id FROM controlsegment_compnight WHERE accountId = ? AND comp_night >= ?",
                String.class, accountId, sinceStr);

        List<String> segments = jdbc.queryForList(
                "SELECT DISTINCT controlSegment FROM controlsegment_compnight WHERE accountId = ? AND comp_night >= ?",
                String.class, accountId, sinceStr);

        return new CompNightSummary(
                accountId, sinceStr, today,
                agg != null ? agg.total()     : 0,
                agg != null ? agg.active()    : 0,
                agg != null ? agg.cancelled() : 0,
                agg != null ? agg.blocked()   : 0,
                properties, segments);
    }

    // ── loyalty_program_setting ───────────────────────────────────────────────

    /**
     * Look up the comp-restriction settings for a property.
     * Returns empty if the property has no loyalty_program_setting row.
     *
     * enableCompRestrictions = true means controlsegment_compnight has data for this property.
     */
    public Optional<PropertyCompSetting> getPropertyCompSetting(String propertyId) {
        log.debug("getPropertyCompSetting propertyId={}", propertyId);
        String sql = """
                SELECT propertyId, enableCompRestrictions, baseSegment,
                       showCompAvailabilityOnCalendar, allowPointRedemption
                FROM loyalty_program_setting
                WHERE propertyId = ?
                LIMIT 1
                """;
        List<PropertyCompSetting> results = jdbc.query(sql,
                (rs, n) -> new PropertyCompSetting(
                        rs.getString("propertyId"),
                        rs.getBoolean("enableCompRestrictions"),
                        rs.getString("baseSegment"),
                        rs.getBoolean("showCompAvailabilityOnCalendar"),
                        rs.getBoolean("allowPointRedemption")),
                propertyId);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    // ── CompNightFullReport ───────────────────────────────────────────────────

    /**
     * Combined comp-night report for a player: historical usage + restriction-rule
     * limits + current month/week remaining allowance in one call.
     *
     * Mirrors the flow in CompRestrictionUtil:
     *   1. Resolve segmentId → controlSegmentName (control_segment)
     *   2. Load limits from comp_restrictions_rules
     *   3. Count historical nights in controlsegment_compnight
     *   4. Count current-month and current-week usage against COMMITTED rows
     *   5. Compute remaining allowance per window
     *
     * @param accountId   player loyalty account ID
     * @param segmentId   control_segment.controlSegmentId (from getPlayerInfo API)
     * @param propertyId  numeric property ID string
     * @param monthsBack  how far back to look for the historical summary
     */
    /**
     * @param targetDate  the reference date for the month/week windows.
     *                    Pass today for "this week/month", or a date in the
     *                    target week for "next week" / "last week" questions.
     *                    If null, defaults to today.
     */
    public CompNightFullReport getPlayerCompNightFullReport(
            String accountId, long segmentId, String propertyId,
            int monthsBack, LocalDate targetDate) {

        propertyId = resolveNumericPropertyId(propertyId);
        if (targetDate == null) targetDate = LocalDate.now();

        log.debug("getPlayerCompNightFullReport accountId={} segmentId={} propertyId={} monthsBack={} targetDate={}",
                accountId, segmentId, propertyId, monthsBack, targetDate);

        LocalDate today     = targetDate;
        LocalDate histStart = LocalDate.now().minusMonths(monthsBack);

        // 1 — resolve segmentId → name
        Optional<ControlSegment> segOpt = getControlSegment(segmentId, propertyId);
        String segName = segOpt.map(ControlSegment::controlSegmentName).orElse(null);

        // 2 — load rule limits
        Optional<CompRestrictionRule> ruleOpt = getCompRestrictionRule(segmentId, propertyId);
        Integer maxMonth    = ruleOpt.map(CompRestrictionRule::maxNightMonth).orElse(null);
        Integer maxWeek     = ruleOpt.map(CompRestrictionRule::maxNightWeek).orElse(null);
        Integer maxStay     = ruleOpt.map(CompRestrictionRule::maxNightPerStay).orElse(null);
        Integer maxRoomsDay = ruleOpt.map(CompRestrictionRule::maxRoomsDay).orElse(null);
        Integer gap         = ruleOpt.map(CompRestrictionRule::gapNights).orElse(null);
        Integer minLead     = ruleOpt.map(CompRestrictionRule::minLeadTime).orElse(null);
        Integer maxLead     = ruleOpt.map(CompRestrictionRule::maxLeadTime).orElse(null);
        boolean countNoShow = ruleOpt.map(CompRestrictionRule::countNoShow).orElse(false);

        // 3 — historical summary stats (all statuses in window)
        String histStartStr = histStart.toString();
        String histEndStr   = today.toString();

        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? AND comp_night>=? AND comp_night<=?",
                Long.class, accountId, propertyId, histStartStr, histEndStr);

        Long committed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? AND comp_night>=? AND comp_night<=? " +
                "  AND status='COMMITTED' AND isCancelled=0 AND wasChanged=0",
                Long.class, accountId, propertyId, histStartStr, histEndStr);

        Long cancelled = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? AND comp_night>=? AND comp_night<=? " +
                "  AND isCancelled=1",
                Long.class, accountId, propertyId, histStartStr, histEndStr);

        Long blocked = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? AND comp_night>=? AND comp_night<=? " +
                "  AND isCompRestrictionRuleAllowed=0",
                Long.class, accountId, propertyId, histStartStr, histEndStr);

        // earliest and latest comp night dates
        Map<String, Object> minMax = jdbc.queryForMap(
                "SELECT MIN(comp_night) AS mn, MAX(comp_night) AS mx " +
                "FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? AND comp_night>=? AND comp_night<=?",
                accountId, propertyId, histStartStr, histEndStr);
        String earliest = minMax.get("mn") != null ? minMax.get("mn").toString() : null;
        String latest   = minMax.get("mx") != null ? minMax.get("mx").toString() : null;

        // 4 — current-month window
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate monthEnd   = today.withDayOfMonth(today.lengthOfMonth());
        String monthWindow   = monthStart + " → " + monthEnd;

        // RT-comp: count by player+property+date — segment name not used (matches PlayerData logic)
        Long cntMonth = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? " +
                "  AND status='COMMITTED' AND isCancelled=0 AND wasChanged=0 " +
                "  AND isCompRestrictionRuleAllowed=1 " +
                "  AND comp_night>=? AND comp_night<=?",
                Long.class, accountId, propertyId,
                monthStart.toString(), monthEnd.toString());
        long usedMonth = cntMonth != null ? cntMonth : 0;
        Integer remMonth = maxMonth != null ? (int) Math.max(0, maxMonth - usedMonth) : null;

        // 5 — current-week window using property's configured start day
        //      (portal_config.calendarStartDay, default SUNDAY — same as PlayerData)
        DayOfWeek calStartDay = getCalendarStartDay(propertyId);
        LocalDate weekStart = weekStart(today, calStartDay);
        LocalDate weekEnd   = weekStart.plusDays(6); // always 7-day window
        String weekWindow   = weekStart + " → " + weekEnd + " (week starts " + calStartDay + ")";

        // RT-comp: count by player+property+date — segment name not used (matches PlayerData logic)
        Long cntWeek = jdbc.queryForObject(
                "SELECT COUNT(*) FROM controlsegment_compnight " +
                "WHERE accountId=? AND property_id=? " +
                "  AND status='COMMITTED' AND isCancelled=0 AND wasChanged=0 " +
                "  AND isCompRestrictionRuleAllowed=1 " +
                "  AND comp_night>=? AND comp_night<=?",
                Long.class, accountId, propertyId,
                weekStart.toString(), weekEnd.toString());
        long usedWeek = cntWeek != null ? cntWeek : 0;
        Integer remWeek = maxWeek != null ? (int) Math.max(0, maxWeek - usedWeek) : null;

        return new CompNightFullReport(
                accountId, propertyId, segName, segmentId,
                monthsBack,
                total     != null ? total     : 0,
                committed != null ? committed : 0,
                cancelled != null ? cancelled : 0,
                blocked   != null ? blocked   : 0,
                earliest, latest,
                maxMonth, maxWeek, maxStay, maxRoomsDay,
                gap, minLead, maxLead, countNoShow,
                usedMonth, remMonth, monthWindow,
                usedWeek,  remWeek,  weekWindow,
                calStartDay.name());
    }

    /** Row mapper for controlsegment_compnight — reused by both query methods. */
    private CompNightRecord mapCompNight(java.sql.ResultSet rs, int n)
            throws java.sql.SQLException {
        return new CompNightRecord(
                rs.getLong("compNightId"),
                rs.getLong("roomResId"),
                rs.getString("controlSegment"),
                rs.getString("accountId"),
                rs.getString("property_id"),
                rs.getString("status"),
                rs.getString("comp_night"),
                rs.getBoolean("isCancelled"),
                rs.getBoolean("isCompRestrictionRuleAllowed"),
                rs.getString("created_on"),
                rs.getString("last_updated_on"));
    }
}
