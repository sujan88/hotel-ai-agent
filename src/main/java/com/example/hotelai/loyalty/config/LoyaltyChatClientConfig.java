package com.example.hotelai.loyalty.config;

import com.example.hotelai.advisors.*;
import com.example.hotelai.limits.LimitsSettings;
import com.example.hotelai.loyalty.intelligence.LoyaltyIntelligenceTools;
import com.example.hotelai.loyalty.tool.LoyaltyConciergeTools;
import com.example.hotelai.rag.Bm25Index;
import com.example.hotelai.rag.rerank.CohereReranker;
import com.example.hotelai.rag.tool.KnowledgeBaseTool;
import com.example.hotelai.rag.rerank.RagRerankSettings;
import com.example.hotelai.rag.rerank.Reranker;
import com.example.hotelai.rag.RagAdvisorFactory;
import com.example.hotelai.rag.RagHybridSettings;
import com.example.hotelai.rag.RagSearchSettings;
import com.example.hotelai.tools.ToolGuard;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

import java.util.ArrayList;
import java.util.List;

/**
 * Dedicated ChatClient for the Loyalty Concierge: loyalty tools + memory +
 * token audit + the Lumen system prompt. Kept separate from the main concierge
 * so each agent has its own tool set and instructions.
 */
@Configuration
public class LoyaltyChatClientConfig {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyChatClientConfig.class);

    @Value("classpath:/promptTemplates/loyaltyConciergeTemplate.st")
    Resource loyaltyConciergeTemplate;


    @Value("${OPENAI_EMBEDDING_KEY:}")
    private String embeddingKey;

    @Value("${COHERE_API_KEY:}")
    private String cohereKey;

    @Value("${app.guardrail.enabled:true}")
    private boolean guardrailEnabled;

    @Value("${app.guardrail.log-full-message:false}")
    private boolean guardrailLogFull;

    @Value("${app.output-guardrail.enabled:true}")
    private boolean outputGuardrailEnabled;

    @Bean("loyaltyConciergeChatClient")
    public ChatClient loyaltyConciergeChatClient(ChatClient.Builder builder,
                                                 ChatMemory chatMemory,
                                                 LoyaltyConciergeTools loyaltyTools,
                                                 LoyaltyIntelligenceTools intelligenceTools,
                                                 @Autowired(required = false) VectorStore vectorStore,
                                                 MeterRegistry meterRegistry,
                                                 RagSearchSettings ragSearch,
                                                 LimitsSettings limits,
                                                 ToolGuard toolGuard,
                                                 RagHybridSettings ragHybrid,
                                                 RagRerankSettings ragRerank,
                                                 Bm25Index keywordIndex) {
        // Memory — window size controlled by app.chat.memory.max-messages property
        // (default 40 messages ≈ 20 conversation turns, configured in ChatMemoryConfig)
        Advisor memory = MessageChatMemoryAdvisor.builder(chatMemory).build();
        Advisor guardrail = new InputGuardrailAdvisor(guardrailEnabled, guardrailLogFull);
        TokenUsageAuditAdvisor tokenAudit = new TokenUsageAuditAdvisor(meterRegistry);

        // RAG requires a real OpenAI key for /v1/embeddings (gateway doesn't expose it)
        // AND a running Qdrant instance. If either is missing, RAG is disabled gracefully.
        Reranker reranker = ragRerank.enabled() && cohereKey != null && !cohereKey.isBlank()
                ? new CohereReranker(ragRerank, cohereKey) : null;
        boolean ragEnabled = vectorStore != null && embeddingKey != null && !embeddingKey.isBlank();
        if (ragRerank.enabled() && reranker == null) {
            log.warn("app.rag.rerank.enabled=true but COHERE_API_KEY is not set; reranking is OFF.");
        }
        log.info("RAG as tool {} (OPENAI_EMBEDDING_KEY {})",
                ragEnabled ? "ENABLED  — " + RagAdvisorFactory.describe(ragHybrid, ragRerank, reranker != null) : "DISABLED — set OPENAI_EMBEDDING_KEY to enable",
                ragEnabled ? "present" : "not set");
        log.info("Input guardrail: {}", guardrailEnabled ? "ENABLED" : "DISABLED");
        log.info("Chat memory window: {} messages max (configured in ChatMemoryConfig)");
        log.info("HTML cards: attached to tool results (promptTemplates/cards), not sent in the system prompt");
        log.info("Tool routing: loyalty + intelligence tools" + (ragEnabled ? " + searchKnowledgeBase" : "") + " (DB tools at /api/playerdata)");
        // RAG is a tool the model calls for policy questions, not an advisor on every turn,
        // so availability and other live requests never pay for an embedding call or show sources.
        Advisor budget = new BudgetAdvisor(tokenAudit, limits, meterRegistry);
        log.info("Limits: {} (session tokens {}, requests/min {}, tool rounds {})",
                limits.enabled() ? "ENABLED" : "DISABLED", limits.sessionTokenLimit(),
                limits.requestsPerMinute(), limits.maxToolRounds());
        Advisor outputGuard = new OutputGuardrailAdvisor(outputGuardrailEnabled, meterRegistry);
        log.info("Output guardrail: {}", outputGuardrailEnabled ? "ENABLED" : "DISABLED");
        List<Advisor> advisors = List.of(guardrail, budget, memory, outputGuard, new SimpleLoggerAdvisor(), tokenAudit);
        List<Object> tools = new ArrayList<>(List.of(loyaltyTools, intelligenceTools));
        if (ragEnabled) {
            tools.add(new KnowledgeBaseTool(RagAdvisorFactory.retriever(vectorStore, ragSearch, ragHybrid, keywordIndex, reranker, ragRerank)));
        }
        return builder
                .defaultAdvisors(advisors)
                .defaultToolCallbacks(toolGuard.wrap(tools.toArray()))
                .defaultSystem(loyaltyConciergeTemplate)
                .build();
    }
}
