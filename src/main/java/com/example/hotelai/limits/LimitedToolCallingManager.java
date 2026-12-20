package com.example.hotelai.limits;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Caps how many rounds of tool calls the model may make while answering one message.
 *
 * The controller puts a fresh AtomicInteger in the toolContext under {@link #ROUNDS_KEY}. Each round
 * of tool calls increments it. Past the limit, tools are not run: the model is told the limit was
 * reached and should answer with what it has. If it keeps asking for tools anyway, the turn is
 * stopped with an exception. Requests without the counter (for example MCP) are not limited.
 */
public class LimitedToolCallingManager implements ToolCallingManager {

    public static final String ROUNDS_KEY = "toolRounds";

    /** Extra rounds the model gets, after the limit, to answer in text before the turn is stopped. */
    static final int HARD_STOP_EXTRA_ROUNDS = 2;

    private static final String LIMIT_NOTICE =
            "\"Tool call limit reached for this message. Do not call any more tools. "
                    + "Answer with the information already gathered and say what is missing.\"";

    private static final Logger log = LoggerFactory.getLogger(LimitedToolCallingManager.class);

    private final ToolCallingManager delegate;
    private final Supplier<LimitsSettings> limits;
    private final Supplier<MeterRegistry> registry;

    public LimitedToolCallingManager(ToolCallingManager delegate, Supplier<LimitsSettings> limits,
                                     Supplier<MeterRegistry> registry) {
        this.delegate = delegate;
        this.limits = limits;
        this.registry = registry;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions options) {
        return delegate.resolveToolDefinitions(options);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        LimitsSettings settings = limits.get();
        AtomicInteger rounds = roundsCounter(prompt);
        if (settings == null || !settings.enabled() || rounds == null) {
            return delegate.executeToolCalls(prompt, chatResponse);
        }
        int round = rounds.incrementAndGet();
        if (round <= settings.maxToolRounds()) {
            return delegate.executeToolCalls(prompt, chatResponse);
        }

        count();
        log.warn("LIMIT REACHED: reason=tool_rounds, round={}, max={}", round, settings.maxToolRounds());
        if (round > settings.maxToolRounds() + HARD_STOP_EXTRA_ROUNDS) {
            throw new IllegalStateException("Tool call limit exceeded: the model kept requesting tools after "
                    + settings.maxToolRounds() + " rounds.");
        }
        AssistantMessage assistant = chatResponse.getResults().stream()
                .map(g -> g.getOutput())
                .filter(AssistantMessage::hasToolCalls)
                .findFirst()
                .orElse(null);
        if (assistant == null) {
            return delegate.executeToolCalls(prompt, chatResponse);
        }
        List<ToolResponseMessage.ToolResponse> notices = assistant.getToolCalls().stream()
                .map(call -> new ToolResponseMessage.ToolResponse(call.id(), call.name(), LIMIT_NOTICE))
                .toList();
        List<Message> history = new ArrayList<>(prompt.getInstructions());
        history.add(assistant);
        history.add(new ToolResponseMessage(notices));
        return ToolExecutionResult.builder().conversationHistory(history).build();
    }

    private static AtomicInteger roundsCounter(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options
                && options.getToolContext() != null
                && options.getToolContext().get(ROUNDS_KEY) instanceof AtomicInteger rounds) {
            return rounds;
        }
        return null;
    }

    private void count() {
        MeterRegistry meters = registry.get();
        if (meters != null) {
            Counter.builder("ai.limit.blocks").tag("reason", "tool_rounds").register(meters).increment();
        }
    }
}
