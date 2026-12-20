package com.example.hotelai.playerdata.config;

import com.example.hotelai.advisors.BudgetAdvisor;
import com.example.hotelai.advisors.OutputGuardrailAdvisor;
import com.example.hotelai.limits.LimitsSettings;
import com.example.hotelai.tools.ToolGuard;
import com.example.hotelai.advisors.InputGuardrailAdvisor;
import com.example.hotelai.advisors.TokenUsageAuditAdvisor;
import com.example.hotelai.rag.engineering.EngineeringKnowledgeBase;
import com.example.hotelai.playerdata.tool.PlayerPreferenceTools;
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

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight ChatClient for standalone PlayerData database queries.
 *
 * This client has ONLY the PlayerPreferenceTools (~20 tools) and a compact
 * system prompt — no loyalty API tools, no intelligence tools. Its only RAG is the
 * engineering knowledge base (searchEngineeringDocs), when that started.
 * Use this for pure DB analytics conversations (player history, comp nights,
 * addon affinity, stay profiles) where the full loyalty concierge is overkill.
 *
 * Token savings vs the full concierge:
 *   - ~13 fewer tool definitions (loyalty API tools)
 *   - ~4 fewer tool definitions (intelligence tools)
 *   - Shorter system prompt (no availability/reservation flow instructions)
 *   - No HTML card templates advisor (uses compact inline patterns)
 */
@Configuration
public class PlayerDataChatClientConfig {

    private static final Logger log = LoggerFactory.getLogger(PlayerDataChatClientConfig.class);

    @Value("classpath:/promptTemplates/playerdataConciergeTemplate.st")
    Resource playerdataTemplate;

    @Value("${app.output-guardrail.enabled:true}")
    private boolean outputGuardrailEnabled;
    @Value("${app.guardrail.enabled:true}")
    private boolean guardrailEnabled;

    @Value("${app.guardrail.log-full-message:false}")
    private boolean guardrailLogFull;

    @Bean("playerdataChatClient")
    public ChatClient playerdataChatClient(ChatClient.Builder builder,
                                          ChatMemory chatMemory,
                                          PlayerPreferenceTools preferenceTools,
                                          EngineeringKnowledgeBase engineeringDocs,
                                          MeterRegistry meterRegistry,
                                          LimitsSettings limits,
                                          ToolGuard toolGuard) {

        Advisor memory = MessageChatMemoryAdvisor.builder(chatMemory).build();
        Advisor guardrail = new InputGuardrailAdvisor(guardrailEnabled, guardrailLogFull);
        TokenUsageAuditAdvisor tokenAudit = new TokenUsageAuditAdvisor(meterRegistry);

        Advisor budget = new BudgetAdvisor(tokenAudit, limits, meterRegistry);
        Advisor outputGuard = new OutputGuardrailAdvisor(outputGuardrailEnabled, meterRegistry);
        List<Advisor> advisors = List.of(guardrail, budget, memory, outputGuard, new SimpleLoggerAdvisor(), tokenAudit);

        // Engineering answers come from their own knowledge base, offered only to this internal chat.
        List<Object> tools = new ArrayList<>(List.of(preferenceTools));
        engineeringDocs.tool().ifPresent(tools::add);
        log.info("PlayerData ChatClient configured — tools: PlayerPreferenceTools{}, guardrail: {}",
                engineeringDocs.tool().isPresent() ? " + searchEngineeringDocs" : "", guardrailEnabled);

        return builder
                .defaultAdvisors(advisors)
                .defaultToolCallbacks(toolGuard.wrap(tools.toArray()))
                .defaultSystem(playerdataTemplate)
                .build();
    }
}
