package com.example.hotelai.playerdata.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;
import java.util.Map;

/**
 * Multi-DataSource configuration with per-request environment selection.
 *
 * Three layers:
 *
 *   1. Primary H2 pool  — chat memory + JPA.  @Primary so Spring Boot auto-config
 *      and unqualified JdbcTemplate injections (HotelAiChatMemoryRepository) always
 *      land here.  No behaviour change from the original setup.
 *
 *   2. PlayerDataRoutingDataSource — an AbstractRoutingDataSource that holds the
 *      PlayerData MySQL LOCAL pool and delegates to it per request based on
 *      PlayerDataDbEnvSelector (ThreadLocal). Only LOCAL is registered; there are
 *      no remote QA1/QA2/UAT pools, so the app never connects to AWS RDS.
 *
 *   3. playerdataJdbcTemplate — wraps the routing datasource.  PlayerDataPlayerRepository
 *      and PlayerDataDiagnosticsController inject this via @Qualifier; they need no
 *      changes — they just see the right DB for each request automatically.
 *
 * Why @Primary on primaryJdbcTemplate:
 *   Spring Boot's JdbcTemplateAutoConfiguration has @ConditionalOnMissingBean(JdbcOperations).
 *   If ANY JdbcTemplate exists it backs off, leaving the MySQL one as the sole
 *   unqualified bean.  The explicit @Primary H2 bean prevents that.
 */
@Configuration
public class PlayerDataDataSourceConfig {

    // ── Primary: H2 (chat memory / JPA) ──────────────────────────────────────

    @Primary
    @Bean("primaryDataSourceProperties")
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties primaryDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Primary
    @Bean("dataSource")
    public DataSource primaryDataSource() {
        return primaryDataSourceProperties()
                .initializeDataSourceBuilder()
                .build();
    }

    @Primary
    @Bean("primaryJdbcTemplate")
    public JdbcTemplate primaryJdbcTemplate(
            @Qualifier("dataSource") DataSource ds) {
        return new JdbcTemplate(ds);
    }

    // ── PlayerData LOCAL pool ──────────────────────────────────────────────────

    @Bean("localPlayerDataDataSourceProperties")
    @ConfigurationProperties("playerdata.datasource.local")
    public DataSourceProperties localPlayerDataDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean("localPlayerDataDataSource")
    public DataSource localPlayerDataDataSource(
            @Qualifier("localPlayerDataDataSourceProperties") DataSourceProperties props) {
        return props.initializeDataSourceBuilder().build();
    }

    // ── Routing DataSource (selects the PlayerData pool per request) ─────────

    @Bean("playerdataDataSource")
    public DataSource playerdataDataSource(
            @Qualifier("localPlayerDataDataSource") DataSource localDs,
            PlayerDataDbEnvSelector envSelector) {

        AbstractRoutingDataSource routing = new AbstractRoutingDataSource() {
            @Override
            protected Object determineCurrentLookupKey() {
                return envSelector.get();   // "LOCAL" (only pool registered)
            }
        };

        // Only LOCAL is registered. PlayerDataDbEnvSelector always resolves to LOCAL,
        // and any other key falls back to the LOCAL default target (lenient).
        routing.setTargetDataSources(Map.of(PlayerDataDbEnvSelector.LOCAL, localDs));
        routing.setDefaultTargetDataSource(localDs);
        routing.afterPropertiesSet();
        return routing;
    }

    // ── PlayerData JdbcTemplate (routing — used by all PlayerData repos/controllers) ──

    @Bean("playerdataJdbcTemplate")
    public JdbcTemplate playerdataJdbcTemplate(
            @Qualifier("playerdataDataSource") DataSource ds) {
        return new JdbcTemplate(ds);
    }
}
