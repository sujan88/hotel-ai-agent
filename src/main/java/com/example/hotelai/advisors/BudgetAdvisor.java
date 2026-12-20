package com.example.hotelai.advisors;

import com.example.hotelai.limits.LimitsSettings;
import com.example.hotelai.limits.RequestRateLimiter;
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
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.util.List;

import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

/**
 * Refuses a request, without calling the model, when its conversation is over a limit:
 * <ul>
 *   <li>token budget: total tokens already used by the conversation (read from TokenUsageAuditAdvisor)</li>
 *   <li>rate limit: too many requests in the last 60 seconds</li>
 * </ul>
 * Runs right after the input guardrail, so refused and blocked requests cost nothing.
 * Limits are keyed by conversation id, which the controller derives from the principal, session and env.
 *
 * The token budget only grows when the model API reports usage. For streamed replies that needs
 * spring.ai.openai.chat.options.stream-usage=true. The rate limit works either way.
 */
public class BudgetAdvisor implements CallAdvisor, StreamAdvisor {

    public static final String BUDGET_MESSAGE =
            "This conversation has reached its usage limit. Please start a new conversation to continue.";
    public static final String RATE_MESSAGE =
            "You are sending requests too quickly. Please wait a moment and try again.";

    private static final Logger log = LoggerFactory.getLogger(BudgetAdvisor.class);

    private final TokenUsageAuditAdvisor tokenAudit;
    private final LimitsSettings limits;
    private final MeterRegistry registry;
    private final RequestRateLimiter rateLimiter;

    public BudgetAdvisor(TokenUsageAuditAdvisor tokenAudit, LimitsSettings limits, MeterRegistry registry) {
        this(tokenAudit, limits, registry, Clock.systemUTC());
    }

    BudgetAdvisor(TokenUsageAuditAdvisor tokenAudit, LimitsSettings limits, MeterRegistry registry, Clock clock) {
        this.tokenAudit = tokenAudit;
        this.limits = limits;
        this.registry = registry;
        this.rateLimiter = new RequestRateLimiter(limits.requestsPerMinute(), 60_000, clock);
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String refusal = refusalFor(request);
        return refusal != null ? refusalResponse(refusal) : chain.nextCall(request);
    }

    /** Streaming path (.stream()). Spring AI skips advisors that do not implement StreamAdvisor. */
    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String refusal = refusalFor(request);
        return refusal != null ? Flux.just(refusalResponse(refusal)) : chain.nextStream(request);
    }

    @Override
    public String getName() {
        return "BudgetAdvisor";
    }

    @Override
    public int getOrder() {
        // Just after the input guardrail (HIGHEST_PRECEDENCE), before everything else
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }

    /** The refusal text when a limit is hit, otherwise null. */
    private String refusalFor(ChatClientRequest request) {
        if (!limits.enabled()) {
            return null;
        }
        Object id = request.context() == null ? null : request.context().get(CONVERSATION_ID);
        if (id == null) {
            return null;
        }
        String conversationId = id.toString();

        TokenUsageAuditAdvisor.SessionTokenStats stats = tokenAudit.getSessionStats(conversationId);
        if (stats != null && stats.getTotalTokens() >= limits.sessionTokenLimit()) {
            blocked("token_budget", conversationId);
            return BUDGET_MESSAGE;
        }
        if (!rateLimiter.tryAcquire(conversationId)) {
            blocked("rate_limit", conversationId);
            return RATE_MESSAGE;
        }
        return null;
    }

    private void blocked(String reason, String conversationId) {
        log.warn("LIMIT REACHED: reason={}, session={}", reason, conversationId);
        if (registry != null) {
            Counter.builder("ai.limit.blocks").tag("reason", reason).register(registry).increment();
        }
    }

    private static ChatClientResponse refusalResponse(String text) {
        ChatResponse chatResponse = new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
        return ChatClientResponse.builder().chatResponse(chatResponse).build();
    }
}
