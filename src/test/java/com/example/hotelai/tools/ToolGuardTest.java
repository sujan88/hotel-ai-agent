package com.example.hotelai.tools;

import com.example.hotelai.loyalty.intelligence.LoyaltyIntelligenceTools;
import com.example.hotelai.loyalty.tool.LoyaltyConciergeTools;
import com.example.hotelai.rag.tool.KnowledgeBaseTool;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolGuardTest {

    public static class SampleTools {
        public int paymentCalls;

        @Tool(name = "readThing", description = "reads a thing")
        @ToolRisk(ToolRiskLevel.READ)
        public String readThing(String q, ToolContext ctx) {
            return "read:" + q;
        }

        @Tool(name = "chargeThing", description = "charges a thing")
        @ToolRisk(ToolRiskLevel.PAYMENT)
        public String chargeThing(String q, ToolContext ctx) {
            paymentCalls++;
            return "charged:" + q;
        }

        @Tool(name = "boom", description = "always fails")
        @ToolRisk(ToolRiskLevel.READ)
        public String boom(String q, ToolContext ctx) {
            throw new IllegalStateException("secret detail about guest@example.com");
        }
    }

    public static class UnratedTools {
        @Tool(name = "noRisk", description = "no risk level")
        public String noRisk(String q) {
            return q;
        }
    }

    private JdbcTemplate jdbc;
    private ToolAuditLog audit;
    private SimpleMeterRegistry meters;
    private ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registry;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:toolaudit-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        audit = new ToolAuditLog(jdbc);
        meters = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(meters);
        registry = provider;
    }

    private static ToolCallback byName(List<ToolCallback> callbacks, String name) {
        return callbacks.stream().filter(c -> c.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void toolResultsAreHandedToTheCollectorTheOutputGuardrailReads() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE");
        ToolResultCollector collector = new ToolResultCollector();
        ToolContext context = new ToolContext(Map.of("callerId", "scope-1", ToolResultCollector.KEY, collector));

        byName(guard.wrap(new SampleTools()), "readThing").call("{\"q\":\"abc\"}", context);

        assertTrue(collector.text().contains("read:abc"), collector.text());
    }

    @Test
    void theModelGetsTheCardButTheAuditAndOutputCheckSeeTheRawResult() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE",
                com.example.hotelai.cards.ToolCards.of(Map.of("readThing", "<div>CARD</div>")));
        ToolResultCollector collector = new ToolResultCollector();
        ToolContext context = new ToolContext(Map.of("callerId", "scope-1", ToolResultCollector.KEY, collector));

        String forModel = byName(guard.wrap(new SampleTools()), "readThing").call("{\"q\":\"abc\"}", context);

        assertTrue(forModel.contains("read:abc") && forModel.contains("<div>CARD</div>"), forModel);
        assertFalse(collector.text().contains("CARD"), "the output check must compare against the raw result");
        assertTrue(collector.text().contains("read:abc"));
    }

    @Test
    void aBlockedToolGetsNoCard() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ",
                com.example.hotelai.cards.ToolCards.of(Map.of("chargeThing", "<div>CARD</div>")));

        String result = byName(guard.wrap(new SampleTools()), "chargeThing").call("{\"q\":\"x\"}", ctx());

        assertFalse(result.contains("CARD"), result);
    }

    private static ToolContext ctx() {
        return new ToolContext(Map.of("callerId", "scope-1"));
    }

    @Test
    void readToolRunsAndIsAuditedWithoutStoringArguments() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE");
        ToolCallback read = byName(guard.wrap(new SampleTools()), "readThing");

        String result = read.call("{\"q\":\"guest-jane-doe\"}", ctx());

        assertTrue(result.contains("read:guest-jane-doe"));
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM tool_audit");
        assertEquals("readThing", row.get("TOOL"));
        assertEquals("READ", row.get("RISK"));
        assertEquals("OK", row.get("OUTCOME"));
        assertEquals("scope-1", row.get("SCOPE"));
        String hash = (String) row.get("ARGS_HASH");
        assertEquals(16, hash.length());
        assertFalse(row.values().toString().contains("jane"), "arguments must not be stored");
        assertEquals(1L, meters.get("ai.tool.duration").tag("tool", "readThing").tag("outcome", "OK").timer().count());
    }

    @Test
    void toolAboveTheAllowedRiskIsBlockedAndNeverRuns() {
        SampleTools tools = new SampleTools();
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE");
        ToolCallback charge = byName(guard.wrap(tools), "chargeThing");

        String result = charge.call("{\"q\":\"x\"}", ctx());

        assertTrue(result.contains("not allowed"));
        assertEquals(0, tools.paymentCalls);
        assertEquals("BLOCKED", jdbc.queryForObject("SELECT outcome FROM tool_audit", String.class));
        assertEquals(1L, meters.get("ai.tool.duration").tag("outcome", "BLOCKED").timer().count());
    }

    @Test
    void paymentToolRunsWhenExplicitlyAllowed() {
        SampleTools tools = new SampleTools();
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE,PAYMENT");

        byName(guard.wrap(tools), "chargeThing").call("{\"q\":\"x\"}", ctx());

        assertEquals(1, tools.paymentCalls);
    }

    @Test
    void failingToolIsAuditedAsErrorStoresOnlyTheClassNameAndRethrows() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE");
        ToolCallback boom = byName(guard.wrap(new SampleTools()), "boom");

        assertThrows(RuntimeException.class, () -> boom.call("{\"q\":\"x\"}", ctx()));

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM tool_audit");
        assertEquals("ERROR", row.get("OUTCOME"));
        assertNotNull(row.get("ERROR"));
        assertFalse(row.get("ERROR").toString().contains("guest@example.com"), "error message must not be stored");
    }

    @Test
    void startupFailsWhenAToolHasNoRiskLevel() {
        ToolGuard guard = new ToolGuard(audit, registry, "READ,WRITE");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> guard.wrap(new UnratedTools()));

        assertTrue(e.getMessage().contains("noRisk"), e.getMessage());
    }

    @Test
    void everyRealLoyaltyToolHasARiskLevelAndOnlyPrepareReservationWrites() {
        Map<String, ToolRiskLevel> concierge = ToolGuard.riskByToolName(LoyaltyConciergeTools.class);
        Map<String, ToolRiskLevel> intelligence = ToolGuard.riskByToolName(LoyaltyIntelligenceTools.class);
        Map<String, ToolRiskLevel> knowledge = ToolGuard.riskByToolName(KnowledgeBaseTool.class);

        assertEquals(11, concierge.size());
        assertEquals(4, intelligence.size());
        assertEquals(1, knowledge.size());
        assertEquals(ToolRiskLevel.WRITE, concierge.get("prepareReservation"));
        Map<String, ToolRiskLevel> all = new java.util.HashMap<>();
        all.putAll(concierge);
        all.putAll(intelligence);
        all.putAll(knowledge);
        all.forEach((name, risk) -> {
            if (!name.equals("prepareReservation")) {
                assertEquals(ToolRiskLevel.READ, risk, name);
            }
        });
    }

    @Test
    void parsesTheAllowedRiskSetting() {
        assertEquals(java.util.Set.of(ToolRiskLevel.READ, ToolRiskLevel.WRITE), ToolGuard.parse(" read , WRITE "));
        assertTrue(ToolGuard.parse("").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ToolGuard.parse("READ,DELETE"));
    }
}
