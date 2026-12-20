package com.example.hotelai.insights;
import com.example.hotelai.tools.ToolRisk;
import com.example.hotelai.tools.ToolRiskLevel;

import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spring AI tool that executes validated read-only SQL queries against the
 * PlayerData database and returns results as a structured list of maps.
 *
 * Safety layers:
 *   1. SqlSafetyValidator — blocks DML/DDL before execution
 *   2. The PlayerData DB connection uses a read-only user
 *   3. Results are capped at 200 rows (enforced by validator LIMIT clause)
 *   4. Column values are converted to strings to prevent serialization issues
 *
 * The LLM generates SQL based on the schema description, then calls this tool
 * to execute it. The tool returns the raw result set which the LLM formats
 * into a human-readable answer.
 */
@Component
public class SqlQueryTool {

    private static final Logger log = LoggerFactory.getLogger(SqlQueryTool.class);

    private final JdbcTemplate jdbc;
    private final SqlSafetyValidator validator;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public SqlQueryTool(@Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc,
                        SqlSafetyValidator validator,
                        PlayerDataDbEnvSelector dbEnvSelector) {
        this.jdbc = jdbc;
        this.validator = validator;
        this.dbEnvSelector = dbEnvSelector;
    }

    @ToolRisk(ToolRiskLevel.READ)
    @Tool(name = "executeSqlQuery",
            description = "Execute a READ-ONLY SQL query against the PlayerData hotel database and return results. " +
                    "ONLY SELECT queries are allowed — any mutation (INSERT, UPDATE, DELETE, DROP) will be blocked. " +
                    "The query is validated for safety before execution. Results are limited to 200 rows. " +
                    "Use the schema provided in the system prompt to write accurate MySQL queries. " +
                    "IMPORTANT RULES for query generation: " +
                    "  - Always filter cancelled stays with isCancelled = 0 unless user asks about cancellations " +
                    "  - Use MySQL date functions: DATE_SUB(CURDATE(), INTERVAL N MONTH), DATEDIFF(), DATE_FORMAT() " +
                    "  - To resolve property codes (like 'DEMO1') to propertyId, use a subquery: " +
                    "    WHERE propertyId = (SELECT propertyId FROM property WHERE propertyCode = 'DEMO1') " +
                    "  - NEVER return raw PII (full emails, full names). Mask or aggregate instead. " +
                    "  - Include meaningful column aliases for readability. " +
                    "  - Always include a LIMIT clause (max 200).")
    public QueryResult executeSqlQuery(
            @ToolParam(description = "The SELECT SQL query to execute. Must be valid MySQL syntax. " +
                    "Will be validated for safety — only SELECT/WITH statements allowed.") String sql,
            ToolContext toolContext) {

        applyDbEnv(toolContext);
        log.info("executeSqlQuery: raw SQL = {}", truncate(sql, 200));

        // 1. Validate safety
        String safeSql;
        try {
            safeSql = validator.validate(sql);
        } catch (SqlSafetyValidator.SqlSafetyException e) {
            log.warn("SQL validation failed [{}]: {}", e.getErrorCode(), e.getMessage());
            return QueryResult.error(e.getErrorCode(), e.getMessage(), sql);
        }

        // 2. Execute
        try {
            long startMs = System.currentTimeMillis();
            List<Map<String, Object>> rawResults = jdbc.queryForList(safeSql);
            long elapsedMs = System.currentTimeMillis() - startMs;

            // Convert all values to strings for safe serialization
            List<Map<String, String>> results = rawResults.stream()
                    .map(row -> {
                        Map<String, String> stringRow = new LinkedHashMap<>();
                        row.forEach((col, val) -> stringRow.put(col, val == null ? null : val.toString()));
                        return stringRow;
                    })
                    .toList();

            // Extract column names from first row (preserves order)
            List<String> columns = results.isEmpty()
                    ? List.of()
                    : List.copyOf(results.get(0).keySet());

            log.info("executeSqlQuery: {} rows returned in {}ms", results.size(), elapsedMs);

            return QueryResult.success(safeSql, columns, results, results.size(), elapsedMs);
        } catch (Exception e) {
            log.error("SQL execution error: {} | query: {}", e.getMessage(), truncate(safeSql, 150));
            return QueryResult.error("EXECUTION_ERROR",
                    "Query failed: " + e.getMessage() + ". Check column names and table references against the schema.",
                    safeSql);
        }
    }

    // ── Result model ─────────────────────────────────────────────────────────

    /**
     * Structured result returned to the LLM after query execution.
     */
    public record QueryResult(
            boolean success,
            String executedSql,
            List<String> columns,
            List<Map<String, String>> rows,
            int rowCount,
            long executionTimeMs,
            String errorCode,
            String errorMessage
    ) {
        static QueryResult success(String sql, List<String> columns,
                                   List<Map<String, String>> rows, int rowCount, long ms) {
            return new QueryResult(true, sql, columns, rows, rowCount, ms, null, null);
        }

        static QueryResult error(String code, String message, String sql) {
            return new QueryResult(false, sql, null, null, 0, 0, code, message);
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void applyDbEnv(ToolContext toolContext) {
        if (toolContext == null) return;
        Object v = toolContext.getContext().get("dbEnv");
        if (v != null) dbEnvSelector.set(v.toString());
    }

    private static String truncate(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) + "..." : s;
    }
}
