package com.example.hotelai.tools;

import com.example.hotelai.cards.ToolCards;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Wraps one tool: refuses it when its risk level is not allowed, then audits and times every call.
 * The model sees a blocked call as a tool result saying the action is not allowed.
 */
public class AuditedToolCallback implements ToolCallback {

    static final String BLOCKED_RESULT =
            "{\"error\":\"This action is not allowed in this deployment. Tell the user you cannot do it.\"}";

    private static final Logger log = LoggerFactory.getLogger(AuditedToolCallback.class);

    private final ToolCallback delegate;
    private final ToolRiskLevel risk;
    private final Set<ToolRiskLevel> allowed;
    private final ToolAuditLog audit;
    private final Supplier<MeterRegistry> registry;
    private final ToolCards cards;

    public AuditedToolCallback(ToolCallback delegate, ToolRiskLevel risk, Set<ToolRiskLevel> allowed,
                               ToolAuditLog audit, Supplier<MeterRegistry> registry, ToolCards cards) {
        this.cards = cards;
        this.delegate = delegate;
        this.risk = risk;
        this.allowed = allowed;
        this.audit = audit;
        this.registry = registry;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        String tool = getToolDefinition().name();
        String scope = scopeOf(toolContext);
        long start = System.nanoTime();

        if (!allowed.contains(risk)) {
            log.warn("TOOL BLOCKED: tool={}, risk={}, scope={}", tool, risk, scope);
            finish(scope, tool, toolInput, ToolAuditLog.Outcome.BLOCKED, start, null);
            return BLOCKED_RESULT;
        }
        try {
            String result = toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext);
            finish(scope, tool, toolInput, ToolAuditLog.Outcome.OK, start, null);
            // Keep what the tool returned so the output guardrail can check the reply against it
            if (toolContext != null && toolContext.getContext().get(ToolResultCollector.KEY) instanceof ToolResultCollector collector) {
                collector.add(result);
            }
            // The card goes to the model only. The audit and the output check above use the raw result.
            return cards.attach(tool, result);
        } catch (RuntimeException e) {
            finish(scope, tool, toolInput, ToolAuditLog.Outcome.ERROR, start, e);
            throw e;
        }
    }

    private void finish(String scope, String tool, String input, ToolAuditLog.Outcome outcome,
                        long startNanos, Throwable error) {
        long nanos = System.nanoTime() - startNanos;
        audit.record(scope, tool, risk, input, outcome, nanos / 1_000_000, error);
        MeterRegistry meters = registry.get();
        if (meters != null) {
            Timer.builder("ai.tool.duration")
                    .tag("tool", tool)
                    .tag("risk", risk.name())
                    .tag("outcome", outcome.name())
                    .register(meters)
                    .record(Duration.ofNanos(nanos));
        }
    }

    private static String scopeOf(ToolContext toolContext) {
        if (toolContext != null && toolContext.getContext().get("callerId") instanceof String id) {
            return id;
        }
        // Chats without a loyalty caller (Insights, PlayerData) name their conversation here.
        if (toolContext != null && toolContext.getContext().get("auditScope") instanceof String id) {
            return id;
        }
        return "unknown";
    }
}
