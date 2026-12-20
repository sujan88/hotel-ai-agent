package com.example.hotelai.advisors;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import reactor.core.publisher.Flux;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.core.Ordered;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

/**
 * Post-call advisor that tracks token usage per conversation and exposes
 * cumulative metrics via Micrometer (scraped by Prometheus).
 *
 * Two levels of tracking:
 *
 * 1. PER-CONVERSATION (in-memory): ConcurrentHashMap keyed by conversationId.
 *    Answers "how many tokens has session X consumed?" — useful for per-user cost
 *    attribution and budget enforcement.
 *
 * 2. GLOBAL COUNTERS (Micrometer): Total prompt/completion/total tokens across ALL
 *    conversations, exposed at /actuator/prometheus:
 *      ai_tokens_prompt_total
 *      ai_tokens_completion_total
 *      ai_tokens_total
 *      ai_requests_total
 *      ai_guardrail_blocks_total  (incremented by InputGuardrailAdvisor if wired)
 *
 * Estimated cost is logged per call using configurable $/1K-token rates for the
 * model in use. Default rates approximate GPT-4.1-mini pricing.
 *
 * USAGE:
 *   // With Micrometer (auto-injected by Spring Boot Actuator):
 *   new TokenUsageAuditAdvisor(meterRegistry)
 *
 *   // Without Micrometer (logging only):
 *   new TokenUsageAuditAdvisor()
 */
public class TokenUsageAuditAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(TokenUsageAuditAdvisor.class);

    // Default cost per 1K tokens (GPT-4.1-mini approximate pricing as of 2026)
    private static final double DEFAULT_PROMPT_COST_PER_1K = 0.0004;    // $0.40 / 1M input
    private static final double DEFAULT_COMPLETION_COST_PER_1K = 0.0016; // $1.60 / 1M output

    // ── Per-conversation accumulation ────────────────────────────────────────
    private final ConcurrentHashMap<String, SessionTokenStats> sessionStats = new ConcurrentHashMap<>();

    // ── Micrometer counters (null-safe if no registry provided) ──────────────
    private final Counter promptTokenCounter;
    private final Counter completionTokenCounter;
    private final Counter totalTokenCounter;
    private final Counter requestCounter;

    // ── Cost rates ───────────────────────────────────────────────────────────
    private final double promptCostPer1K;
    private final double completionCostPer1K;

    /** No-metrics constructor — logging only. */
    public TokenUsageAuditAdvisor() {
        this(null, DEFAULT_PROMPT_COST_PER_1K, DEFAULT_COMPLETION_COST_PER_1K);
    }

    /** With Micrometer registry — exposes counters to Prometheus. */
    public TokenUsageAuditAdvisor(MeterRegistry registry) {
        this(registry, DEFAULT_PROMPT_COST_PER_1K, DEFAULT_COMPLETION_COST_PER_1K);
    }

    /** Full constructor with custom cost rates. */
    public TokenUsageAuditAdvisor(MeterRegistry registry, double promptCostPer1K, double completionCostPer1K) {
        this.promptCostPer1K = promptCostPer1K;
        this.completionCostPer1K = completionCostPer1K;

        if (registry != null) {
            this.promptTokenCounter = Counter.builder("ai.tokens.prompt")
                    .description("Cumulative prompt tokens across all conversations")
                    .register(registry);
            this.completionTokenCounter = Counter.builder("ai.tokens.completion")
                    .description("Cumulative completion tokens across all conversations")
                    .register(registry);
            this.totalTokenCounter = Counter.builder("ai.tokens.total")
                    .description("Cumulative total tokens across all conversations")
                    .register(registry);
            this.requestCounter = Counter.builder("ai.requests")
                    .description("Total LLM API requests")
                    .register(registry);
        } else {
            this.promptTokenCounter = null;
            this.completionTokenCounter = null;
            this.totalTokenCounter = null;
            this.requestCounter = null;
        }
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        record(request, response);
        return response;
    }

    /**
     * Streaming path (.stream()). Spring AI skips advisors that do not implement StreamAdvisor.
     * Chunks are passed through untouched; usage is recorded once, when the stream completes.
     * Token counts need stream usage enabled (spring.ai.openai.chat.options.stream-usage=true).
     * Without it the request is still counted, with zero tokens.
     */
    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        AtomicReference<ChatClientResponse> withUsage = new AtomicReference<>();
        return chain.nextStream(request)
                .doOnNext(chunk -> {
                    // Usage arrives on one chunk (usually the last). Earlier chunks carry empty usage.
                    if (chunk.chatResponse() != null && chunk.chatResponse().getMetadata() != null) {
                        Usage u = chunk.chatResponse().getMetadata().getUsage();
                        if (u != null && u.getTotalTokens() != null && u.getTotalTokens() > 0) {
                            withUsage.set(chunk);
                        }
                    }
                })
                // doFinally runs once on complete, error or client disconnect, so the request is always counted
                .doFinally(signal -> record(request, withUsage.get()));
    }

    /** Shared by the call and stream paths. */
    private void record(ChatClientRequest request, ChatClientResponse response) {
        if (requestCounter != null) {
            requestCounter.increment();
        }
        if (response != null && response.chatResponse() != null && response.chatResponse().getMetadata() != null) {
            Usage usage = response.chatResponse().getMetadata().getUsage();
            if (usage != null) {
                long prompt = usage.getPromptTokens();
                long completion = usage.getCompletionTokens();
                long total = usage.getTotalTokens();

                // Estimate cost
                double costUsd = (prompt / 1000.0) * promptCostPer1K
                        + (completion / 1000.0) * completionCostPer1K;

                // Resolve conversation ID for per-session tracking
                String conversationId = resolveConversationId(request);

                // Accumulate per-session
                SessionTokenStats stats = sessionStats.computeIfAbsent(
                        conversationId, k -> new SessionTokenStats());
                stats.addUsage(prompt, completion, total, costUsd);

                // Log with session context
                log.info("Token usage [session={}] → prompt: {}, completion: {}, total: {} | " +
                         "cost: ${} | session cumulative: {} tokens, ${}",
                        conversationId, prompt, completion, total,
                        String.format("%.4f", costUsd),
                        stats.totalTokens.get(),
                        String.format("%.4f", stats.totalCostUsd()));

                // Increment Micrometer counters
                if (promptTokenCounter != null) {
                    promptTokenCounter.increment(prompt);
                    completionTokenCounter.increment(completion);
                    totalTokenCounter.increment(total);
                }
            }
        }
    }

    @Override
    public String getName() {
        return "TokenUsageAuditAdvisor";
    }

    @Override
    public int getOrder() {
        // Not LOWEST_PRECEDENCE: Spring AI's built-in model-calling advisor uses that value and ends the
        // chain. On a tie it can sit ahead of this advisor, so this advisor is never reached.
        return Ordered.LOWEST_PRECEDENCE - 100;
    }

    // ── Public accessors for programmatic cost queries ────────────────────────

    /**
     * Get cumulative token stats for a specific conversation.
     * Returns null if the conversation hasn't been seen yet.
     */
    public SessionTokenStats getSessionStats(String conversationId) {
        return sessionStats.get(conversationId);
    }

    /** Get the number of active tracked sessions. */
    public int getActiveSessionCount() {
        return sessionStats.size();
    }

    /**
     * Clear stats for a conversation (e.g., when session ends).
     * The Micrometer counters are NOT decremented — they are monotonic.
     */
    public void clearSession(String conversationId) {
        sessionStats.remove(conversationId);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private String resolveConversationId(ChatClientRequest request) {
        // Try to extract from advisor params (set by controller via .advisors(a -> a.param(...)))
        if (request.context() != null) {
            Object convId = request.context().get(CONVERSATION_ID);
            if (convId != null) {
                return convId.toString();
            }
        }
        return "unknown";
    }

    // ── Per-session stats record ─────────────────────────────────────────────

    public static class SessionTokenStats {
        private final AtomicLong promptTokens = new AtomicLong();
        private final AtomicLong completionTokens = new AtomicLong();
        private final AtomicLong totalTokens = new AtomicLong();
        private final AtomicLong requestCount = new AtomicLong();
        private volatile double cumulativeCostUsd = 0.0;

        void addUsage(long prompt, long completion, long total, double costUsd) {
            promptTokens.addAndGet(prompt);
            completionTokens.addAndGet(completion);
            totalTokens.addAndGet(total);
            requestCount.incrementAndGet();
            synchronized (this) {
                cumulativeCostUsd += costUsd;
            }
        }

        public long getPromptTokens() { return promptTokens.get(); }
        public long getCompletionTokens() { return completionTokens.get(); }
        public long getTotalTokens() { return totalTokens.get(); }
        public long getRequestCount() { return requestCount.get(); }
        public synchronized double totalCostUsd() { return cumulativeCostUsd; }

        @Override
        public String toString() {
            return String.format("SessionTokenStats{requests=%d, prompt=%d, completion=%d, total=%d, cost=$%.4f}",
                    requestCount.get(), promptTokens.get(), completionTokens.get(),
                    totalTokens.get(), cumulativeCostUsd);
        }
    }
}
