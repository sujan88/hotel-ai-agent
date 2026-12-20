package com.example.hotelai.advisors;

import com.example.hotelai.limits.LimitsSettings;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

class BudgetAdvisorTest {

    /** A clock the test can move forward. */
    static class TestClock extends Clock {
        long millis = 1_000_000;

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }

    private static LimitsSettings settings(boolean enabled, long tokens, int perMinute) {
        return new LimitsSettings(enabled, tokens, perMinute, 8);
    }

    private static ChatClientRequest request(String conversationId) {
        return ChatClientRequest.builder()
                .prompt(new Prompt("hi"))
                .context(conversationId == null ? Map.of() : Map.of(CONVERSATION_ID, conversationId))
                .build();
    }

    private static ChatClientResponse reply(String text, int prompt, int completion) {
        ChatResponseMetadata meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(prompt, completion, prompt + completion)).build();
        ChatResponse chat = new ChatResponse(List.of(new Generation(new AssistantMessage(text))), meta);
        return ChatClientResponse.builder().chatResponse(chat).build();
    }

    private static String text(ChatClientResponse r) {
        return r.chatResponse().getResult().getOutput().getText();
    }

    /** Puts `tokens` of usage on the conversation, as a finished model call would. */
    private static void useTokens(TokenUsageAuditAdvisor audit, String conversationId, int tokens) {
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(any())).thenReturn(reply("ok", tokens, 0));
        audit.adviseCall(request(conversationId), chain);
    }

    @Test
    void underLimitsPassesThroughOnCallAndStream() {
        BudgetAdvisor advisor = new BudgetAdvisor(new TokenUsageAuditAdvisor(), settings(true, 1000, 20), null);
        CallAdvisorChain callChain = mock(CallAdvisorChain.class);
        when(callChain.nextCall(any())).thenReturn(reply("call-ok", 1, 1));
        StreamAdvisorChain streamChain = mock(StreamAdvisorChain.class);
        when(streamChain.nextStream(any())).thenReturn(Flux.just(reply("stream-ok", 1, 1)));

        assertEquals("call-ok", text(advisor.adviseCall(request("c1"), callChain)));
        assertEquals("stream-ok", text(advisor.adviseStream(request("c1"), streamChain).blockFirst()));
    }

    @Test
    void overTokenBudgetRefusesWithoutCallingModel() {
        TokenUsageAuditAdvisor audit = new TokenUsageAuditAdvisor();
        useTokens(audit, "c1", 600);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BudgetAdvisor advisor = new BudgetAdvisor(audit, settings(true, 500, 20), registry);
        CallAdvisorChain callChain = mock(CallAdvisorChain.class);
        StreamAdvisorChain streamChain = mock(StreamAdvisorChain.class);

        assertEquals(BudgetAdvisor.BUDGET_MESSAGE, text(advisor.adviseCall(request("c1"), callChain)));
        assertEquals(BudgetAdvisor.BUDGET_MESSAGE, text(advisor.adviseStream(request("c1"), streamChain).blockFirst()));

        verify(callChain, never()).nextCall(any());
        verify(streamChain, never()).nextStream(any());
        assertEquals(2.0, registry.get("ai.limit.blocks").tag("reason", "token_budget").counter().count());
    }

    @Test
    void budgetIsPerConversation() {
        TokenUsageAuditAdvisor audit = new TokenUsageAuditAdvisor();
        useTokens(audit, "heavy", 600);
        BudgetAdvisor advisor = new BudgetAdvisor(audit, settings(true, 500, 20), null);
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(any())).thenReturn(reply("fine", 1, 1));

        assertEquals("fine", text(advisor.adviseCall(request("light"), chain)));
    }

    @Test
    void rateLimitBlocksFourthRequestThenRecoversAfterAMinute() {
        TestClock clock = new TestClock();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BudgetAdvisor advisor = new BudgetAdvisor(new TokenUsageAuditAdvisor(), settings(true, 1000, 3), registry, clock);
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(any())).thenReturn(reply("ok", 1, 1));

        for (int i = 0; i < 3; i++) {
            assertEquals("ok", text(advisor.adviseCall(request("c1"), chain)));
        }
        assertEquals(BudgetAdvisor.RATE_MESSAGE, text(advisor.adviseCall(request("c1"), chain)));
        assertEquals(1.0, registry.get("ai.limit.blocks").tag("reason", "rate_limit").counter().count());

        clock.millis += 61_000;
        assertEquals("ok", text(advisor.adviseCall(request("c1"), chain)));
    }

    @Test
    void disabledLimitsAndMissingConversationIdDoNotBlock() {
        TokenUsageAuditAdvisor audit = new TokenUsageAuditAdvisor();
        useTokens(audit, "c1", 600);
        CallAdvisorChain chain = mock(CallAdvisorChain.class);
        when(chain.nextCall(any())).thenReturn(reply("ok", 1, 1));

        BudgetAdvisor disabled = new BudgetAdvisor(audit, settings(false, 500, 1), null);
        assertEquals("ok", text(disabled.adviseCall(request("c1"), chain)));
        assertEquals("ok", text(disabled.adviseCall(request("c1"), chain)));

        BudgetAdvisor enabled = new BudgetAdvisor(audit, settings(true, 500, 1), null);
        assertEquals("ok", text(enabled.adviseCall(request(null), chain)));
        assertEquals("ok", text(enabled.adviseCall(request(null), chain)));
    }

    @Test
    void worksInARealChatClientForCallAndStream() {
        AtomicInteger modelCalls = new AtomicInteger();
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                modelCalls.incrementAndGet();
                return reply("answer", 40, 20).chatResponse();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                modelCalls.incrementAndGet();
                return Flux.just(reply("answer", 40, 20).chatResponse());
            }
        };
        TokenUsageAuditAdvisor audit = new TokenUsageAuditAdvisor();
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(new BudgetAdvisor(audit, settings(true, 50, 20), null), audit)
                .build();

        // First request uses 60 tokens, which is over the 50-token budget.
        assertEquals("answer", client.prompt().advisors(a -> a.param(CONVERSATION_ID, "s1"))
                .user("hello").call().content());
        assertEquals(1, modelCalls.get());

        // The next request is refused on both paths, and the model is not called again.
        assertEquals(BudgetAdvisor.BUDGET_MESSAGE, client.prompt().advisors(a -> a.param(CONVERSATION_ID, "s1"))
                .user("hello again").call().content());
        String streamed = String.join("", client.prompt().advisors(a -> a.param(CONVERSATION_ID, "s1"))
                .user("and again").stream().content().collectList().block());
        assertTrue(streamed.contains("usage limit"), streamed);
        assertEquals(1, modelCalls.get());
    }
}
