package com.example.hotelai.advisors;

import com.example.hotelai.tools.ToolResultCollector;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Runs the output guardrail inside a real ChatClient, on the streaming path the chat endpoint uses. */
class OutputGuardrailAdvisorTest {

    private static ChatResponse chunk(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatModel modelReplying(String reply, int pieceSize) {
        List<ChatResponse> pieces = new ArrayList<>();
        for (int i = 0; i < reply.length(); i += pieceSize) {
            pieces.add(chunk(reply.substring(i, Math.min(reply.length(), i + pieceSize))));
        }
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return chunk(reply);
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.fromIterable(pieces);
            }
        };
    }

    private static String streamed(ChatClient client, ToolResultCollector results, String user) {
        return String.join("", client.prompt()
                .advisors(a -> a.param(ToolResultCollector.KEY, results))
                .user(user).stream().content().collectList().block());
    }

    @Test
    void masksACardNumberThatArrivesInSmallStreamedPieces() {
        String reply = "Your card on file is 4111 1111 1111 1111 and it expires soon. Anything else I can help with today?";
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatClient client = ChatClient.builder(modelReplying(reply, 4))
                .defaultAdvisors(new OutputGuardrailAdvisor(true, registry)).build();

        String out = streamed(client, new ToolResultCollector(), "what card do I have");

        assertFalse(out.contains("4111"), out);
        assertTrue(out.contains("[card number removed]"), out);
        assertTrue(out.endsWith("Anything else I can help with today?"), out);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() ->
                assertEquals(1.0, registry.get("ai.output.flags").tag("reason", "card_masked").counter().count()));
    }

    @Test
    void masksOnTheNonStreamingPathToo() {
        String reply = "SSN 123-45-6789 is on file.";
        ChatClient client = ChatClient.builder(modelReplying(reply, 100))
                .defaultAdvisors(new OutputGuardrailAdvisor(true, new SimpleMeterRegistry())).build();

        assertEquals("SSN [SSN removed] is on file.", client.prompt().user("hi").call().content());
    }

    @Test
    void flagsAmountsAndDatesNoToolReturnedButLeavesTheReplyUnchanged() {
        String reply = "The Deluxe room is $129.00 per night, but $999.00 is the resort fee, arriving 2026-12-09.";
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatClient client = ChatClient.builder(modelReplying(reply, 6))
                .defaultAdvisors(new OutputGuardrailAdvisor(true, registry)).build();
        ToolResultCollector results = new ToolResultCollector();
        results.add("{\"room\":\"Deluxe\",\"nightlyRate\":129.0,\"arrival\":\"2026-12-05\"}");

        String out = streamed(client, results, "price please");

        assertEquals(reply, out);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(3)).untilAsserted(() -> {
            assertEquals(1.0, registry.get("ai.output.flags").tag("reason", "amount_not_in_tool_results").counter().count());
            assertEquals(1.0, registry.get("ai.output.flags").tag("reason", "date_not_in_tool_results").counter().count());
        });
    }

    @Test
    void doesNotFlagFiguresThatMatchTheToolResultsOrWhenNoCollectorIsPresent() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChatClient client = ChatClient.builder(modelReplying("Rate is $129.00 for 2026-12-05.", 7))
                .defaultAdvisors(new OutputGuardrailAdvisor(true, registry)).build();
        ToolResultCollector results = new ToolResultCollector();
        results.add("nightlyRate 129.0 arrival 2026-12-05");
        streamed(client, results, "price");

        ChatClient noCollector = ChatClient.builder(modelReplying("Rate is $55.00.", 7))
                .defaultAdvisors(new OutputGuardrailAdvisor(true, registry)).build();
        String out = String.join("", noCollector.prompt().user("price").stream().content().collectList().block());

        assertEquals("Rate is $55.00.", out);
        assertTrue(registry.find("ai.output.flags").counters().isEmpty());
    }

    @Test
    void disabledGuardrailPassesEverythingThrough() {
        String reply = "Card 4111 1111 1111 1111";
        ChatClient client = ChatClient.builder(modelReplying(reply, 5))
                .defaultAdvisors(new OutputGuardrailAdvisor(false, null)).build();

        assertEquals(reply, streamed(client, new ToolResultCollector(), "x"));
    }
}
