package com.example.hotelai.limits;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LimitedToolCallingManagerTest {

    private static final LimitsSettings TWO_ROUNDS = new LimitsSettings(true, 50_000, 20, 2);

    private static Prompt promptWithCounter(AtomicInteger counter) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolContext(LimitedToolCallingManager.ROUNDS_KEY, counter)
                .build();
        return new Prompt("hi", options);
    }

    private static ChatResponse responseWithToolCall() {
        AssistantMessage assistant = new AssistantMessage("", java.util.Map.of(),
                List.of(new AssistantMessage.ToolCall("call-1", "function", "listOffers", "{}")));
        return new ChatResponse(List.of(new Generation(assistant)));
    }

    private ToolCallingManager delegate() {
        ToolCallingManager delegate = mock(ToolCallingManager.class);
        when(delegate.executeToolCalls(any(), any()))
                .thenReturn(ToolExecutionResult.builder().conversationHistory(List.of()).build());
        return delegate;
    }

    @Test
    void runsToolsUpToTheLimitThenTellsTheModelToStop() {
        ToolCallingManager delegate = delegate();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        LimitedToolCallingManager manager = new LimitedToolCallingManager(delegate, () -> TWO_ROUNDS, () -> registry);
        Prompt prompt = promptWithCounter(new AtomicInteger());

        manager.executeToolCalls(prompt, responseWithToolCall());
        manager.executeToolCalls(prompt, responseWithToolCall());
        verify(delegate, times(2)).executeToolCalls(any(), any());

        ToolExecutionResult third = manager.executeToolCalls(prompt, responseWithToolCall());
        verify(delegate, times(2)).executeToolCalls(any(), any());   // not called again

        List<Message> history = third.conversationHistory();
        Message last = history.get(history.size() - 1);
        ToolResponseMessage notice = assertInstanceOf(ToolResponseMessage.class, last);
        assertEquals("call-1", notice.getResponses().get(0).id());
        assertTrue(notice.getResponses().get(0).responseData().contains("limit reached"));
        assertEquals(1.0, registry.get("ai.limit.blocks").tag("reason", "tool_rounds").counter().count());
    }

    @Test
    void stopsTheTurnWhenTheModelKeepsAskingForTools() {
        LimitedToolCallingManager manager = new LimitedToolCallingManager(delegate(), () -> TWO_ROUNDS, () -> null);
        Prompt prompt = promptWithCounter(new AtomicInteger());

        for (int i = 0; i < 2 + LimitedToolCallingManager.HARD_STOP_EXTRA_ROUNDS; i++) {
            manager.executeToolCalls(prompt, responseWithToolCall());
        }
        assertThrows(IllegalStateException.class, () -> manager.executeToolCalls(prompt, responseWithToolCall()));
    }

    @Test
    void doesNotLimitRequestsWithoutACounterOrWhenDisabled() {
        ToolCallingManager delegate = delegate();
        LimitedToolCallingManager noCounter = new LimitedToolCallingManager(delegate, () -> TWO_ROUNDS, () -> null);
        for (int i = 0; i < 5; i++) {
            noCounter.executeToolCalls(new Prompt("hi"), responseWithToolCall());
        }
        verify(delegate, times(5)).executeToolCalls(any(), any());

        ToolCallingManager delegate2 = delegate();
        LimitsSettings off = new LimitsSettings(false, 50_000, 20, 2);
        LimitedToolCallingManager disabled = new LimitedToolCallingManager(delegate2, () -> off, () -> null);
        Prompt prompt = promptWithCounter(new AtomicInteger());
        for (int i = 0; i < 5; i++) {
            disabled.executeToolCalls(prompt, responseWithToolCall());
        }
        verify(delegate2, times(5)).executeToolCalls(any(), any());
    }
}
