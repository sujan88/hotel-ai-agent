package com.example.hotelai.advisors;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A card number typed into the chat must be refused before the model, the chat memory or the logs see it. */
class CardNumberGuardrailTest {

    private static ChatClientRequest request(String text) {
        return ChatClientRequest.builder().prompt(new Prompt(text)).context(Map.of()).build();
    }

    private static ChatClientResponse reply(String text) {
        return ChatClientResponse.builder()
                .chatResponse(new ChatResponse(List.of(new Generation(new AssistantMessage(text))))).build();
    }

    private static String text(ChatClientResponse r) {
        return r.chatResponse().getResult().getOutput().getText();
    }

    @Test
    void refusesACardNumberOnTheCallAndStreamPathsWithoutCallingTheModel() {
        InputGuardrailAdvisor advisor = new InputGuardrailAdvisor(true, true);
        for (String message : new String[]{
                "My card is 4111 1111 1111 1111, please book it",
                "card 4111-1111-1111-1111",
                "4111111111111111",
                "amex 378282246310005"}) {
            CallAdvisorChain callChain = mock(CallAdvisorChain.class);
            StreamAdvisorChain streamChain = mock(StreamAdvisorChain.class);

            assertEquals(InputGuardrailAdvisor.CARD_REFUSAL_MESSAGE, text(advisor.adviseCall(request(message), callChain)), message);
            assertEquals(InputGuardrailAdvisor.CARD_REFUSAL_MESSAGE,
                    text(advisor.adviseStream(request(message), streamChain).blockFirst()), message);

            verify(callChain, never()).nextCall(any());
            verify(streamChain, never()).nextStream(any());
        }
    }

    @Test
    void theRefusalPointsToThePaymentButtonAndRepeatsNothing() {
        String refusal = InputGuardrailAdvisor.CARD_REFUSAL_MESSAGE;

        assertTrue(refusal.contains("Add payment method"), refusal);
        assertFalse(refusal.matches(".*\\d{4}.*"), refusal);
    }

    @Test
    void doesNotLogAnyPartOfTheMessageEvenWhenFullMessageLoggingIsOn() {
        Logger logger = (Logger) LoggerFactory.getLogger(InputGuardrailAdvisor.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new InputGuardrailAdvisor(true, true)
                    .adviseCall(request("my card is 4111 1111 1111 1111"), mock(CallAdvisorChain.class));

            assertEquals(1, appender.list.size());
            String logged = appender.list.get(0).getFormattedMessage();
            assertTrue(logged.contains("CARD_NUMBER"), logged);
            assertFalse(logged.contains("4111"), logged);
            assertFalse(logged.contains("my card"), logged);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void leavesOrdinaryNumbersAlone() {
        InputGuardrailAdvisor advisor = new InputGuardrailAdvisor(true, false);
        for (String message : new String[]{
                "Show offers for player 1111",
                "my order is 48213",
                "stay 2026-12-05 to 2026-12-08",
                "call 702-555-0100",
                "4111 1111 1111 1112"}) {   // 16 digits that fail the Luhn check
            CallAdvisorChain chain = mock(CallAdvisorChain.class);
            when(chain.nextCall(any())).thenReturn(reply("answer"));

            assertEquals("answer", text(advisor.adviseCall(request(message), chain)), message);
        }
    }

    @Test
    void aDisabledGuardrailPassesEverythingThrough() {
        StreamAdvisorChain chain = mock(StreamAdvisorChain.class);
        when(chain.nextStream(any())).thenReturn(Flux.just(reply("answer")));

        String out = text(new InputGuardrailAdvisor(false, false)
                .adviseStream(request("4111 1111 1111 1111"), chain).blockFirst());

        assertEquals("answer", out);
    }
}
