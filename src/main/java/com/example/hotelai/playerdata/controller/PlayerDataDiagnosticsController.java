package com.example.hotelai.playerdata.controller;

import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import com.example.hotelai.playerdata.repository.PlayerDataPlayerRepository;
import com.example.hotelai.playerdata.repository.PlayerDataRoomResRepository;
import com.example.hotelai.playerdata.repository.PlayerDataCompRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Dev-only diagnostics for the PlayerData MySQL connection.
 * Supports runtime DB switching via ?dbEnv=LOCAL.
 * Remove or secure before any non-local deployment.
 */
@Profile("dev")
@RestController
@RequestMapping("/playerdata")
public class PlayerDataDiagnosticsController {

    private final JdbcTemplate jdbc;
    private final PlayerDataDbEnvSelector dbEnvSelector;
    private final PlayerDataPlayerRepository playerRepo;
    private final PlayerDataRoomResRepository roomResRepo;
    private final PlayerDataCompRepository compRepo;

    public PlayerDataDiagnosticsController(
            @Qualifier("playerdataJdbcTemplate") JdbcTemplate jdbc,
            PlayerDataDbEnvSelector dbEnvSelector,
            PlayerDataPlayerRepository playerRepo,
            PlayerDataRoomResRepository roomResRepo,
            PlayerDataCompRepository compRepo) {
        this.jdbc = jdbc;
        this.dbEnvSelector = dbEnvSelector;
        this.playerRepo = playerRepo;
        this.roomResRepo = roomResRepo;
        this.compRepo = compRepo;
    }

    /**
     * Connectivity check — returns DB version, current schema, and active env.
     * GET /playerdata/ping?dbEnv=LOCAL
     */
    @GetMapping("/ping")
    public Map<String, Object> ping(
            @RequestParam(required = false, defaultValue = "LOCAL") String dbEnv) {
        dbEnvSelector.set(dbEnv);
        try {
            String version = jdbc.queryForObject("SELECT VERSION()", String.class);
            String schema  = jdbc.queryForObject("SELECT DATABASE()", String.class);
            return Map.of(
                    "status",   "connected",
                    "dbEnv",    dbEnvSelector.get(),
                    "database", schema,
                    "version",  version);
        } finally {
            dbEnvSelector.clear();
        }
    }

    /**
     * Run any raw SELECT query against the chosen environment.
     * GET /playerdata/query?dbEnv=LOCAL&sql=SELECT+*+FROM+roomres+WHERE+guestAccountId='1111'+LIMIT+5
     */
    @GetMapping("/query")
    public List<Map<String, Object>> query(
            @RequestParam String sql,
            @RequestParam(required = false, defaultValue = "LOCAL") String dbEnv) {
        if (!sql.trim().toLowerCase().startsWith("select")) {
            throw new IllegalArgumentException("Only SELECT queries are allowed");
        }
        dbEnvSelector.set(dbEnv);
        try {
            return jdbc.queryForList(sql);
        } finally {
            dbEnvSelector.clear();
        }
    }
}
