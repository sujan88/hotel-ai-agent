package com.example.hotelai.insights;

import com.example.hotelai.advisors.BudgetAdvisor;
import com.example.hotelai.advisors.OutputGuardrailAdvisor;
import com.example.hotelai.limits.LimitsSettings;
import com.example.hotelai.tools.ToolGuard;
import com.example.hotelai.advisors.InputGuardrailAdvisor;
import com.example.hotelai.advisors.TokenUsageAuditAdvisor;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.util.List;

/**
 * Dedicated ChatClient for the PlayerData Insights reporting agent.
 *
 * Separate from the Loyalty Concierge — this agent:
 *   - Has its own system prompt (insightsTemplate.st) focused on SQL generation
 *   - Has ONLY the executeSqlQuery tool (no loyalty API tools)
 *   - Has its own memory (conversations don't bleed into the concierge)
 *   - Shares the same guardrail and token audit advisors
 *
 * The reporting agent is NOT connected to the CRS loyalty API — it reads
 * directly from the PlayerData MySQL database for historical reporting.
 */
@Configuration
public class InsightsChatClientConfig {

    private static final Logger log = LoggerFactory.getLogger(InsightsChatClientConfig.class);

    @Value("classpath:/promptTemplates/insightsTemplate.st")
    Resource insightsTemplate;

    @Value("${app.output-guardrail.enabled:true}")
    private boolean outputGuardrailEnabled;
    @Value("${app.guardrail.enabled:true}")
    private boolean guardrailEnabled;

    @Value("${app.guardrail.log-full-message:false}")
    private boolean guardrailLogFull;

    @Bean("insightsChatClient")
    public ChatClient insightsChatClient(ChatClient.Builder builder,
                                         ChatMemory chatMemory,
                                         SqlQueryTool sqlQueryTool,
                                         MeterRegistry meterRegistry,
                                         LimitsSettings limits,
                                         ToolGuard toolGuard) {

        Advisor memory = MessageChatMemoryAdvisor.builder(chatMemory)
                .build();
        Advisor guardrail = new InputGuardrailAdvisor(guardrailEnabled, guardrailLogFull);
        TokenUsageAuditAdvisor tokenAudit = new TokenUsageAuditAdvisor(meterRegistry);

        Advisor budget = new BudgetAdvisor(tokenAudit, limits, meterRegistry);
        Advisor outputGuard = new OutputGuardrailAdvisor(outputGuardrailEnabled, meterRegistry);
        List<Advisor> advisors = List.of(guardrail, budget, memory, outputGuard, new SimpleLoggerAdvisor(), tokenAudit);

        log.info("Insights ChatClient configured — tool: executeSqlQuery, guardrail: {}", guardrailEnabled);

        return builder
                .defaultAdvisors(advisors)
                .defaultToolCallbacks(toolGuard.wrap(sqlQueryTool).toArray(new org.springframework.ai.tool.ToolCallback[0]))
                .defaultSystem(insightsTemplate)
                .build();
    }
}
