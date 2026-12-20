package com.example.hotelai.advisors;

import com.example.hotelai.output.AmountCheck;
import com.example.hotelai.output.OutputMasker;
import com.example.hotelai.output.StreamingMasker;
import com.example.hotelai.tools.ToolResultCollector;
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
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * Checks what the model says before it reaches the user.
 *
 * 1. Masking (acts on the reply): card numbers and social security numbers are replaced with a
 *    placeholder, including when they are split across streamed pieces.
 * 2. Number check (report only): dollar amounts and ISO dates in the reply that appear in neither the
 *    tool results of this turn nor the user's message are logged and counted. By the time a streamed
 *    reply is complete, most of it has been sent, so this check cannot hold the reply back.
 *
 * Logs and metrics carry counts only, never the matched text.
 * Sits close to the model, below the memory advisor, so the stored chat history is the masked text.
 */
public class OutputGuardrailAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(OutputGuardrailAdvisor.class);

    private final boolean enabled;
    private final MeterRegistry registry;

    public OutputGuardrailAdvisor(boolean enabled, MeterRegistry registry) {
        this.enabled = enabled;
        this.registry = registry;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        ChatClientResponse response = chain.nextCall(request);
        if (!enabled) {
            return response;
        }
        String original = textOf(response);
        if (original == null || original.isEmpty()) {
            return response;
        }
        OutputMasker.Result masked = OutputMasker.mask(original);
        report(request, original, masked.cards(), masked.ssns());
        return masked.changed() ? withText(response, masked.text()) : response;
    }

    /** Streaming path (.stream()). Spring AI skips advisors that do not implement StreamAdvisor. */
    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        if (!enabled) {
            return chain.nextStream(request);
        }
        // defer: the masker and the text buffer belong to one subscription
        return Flux.defer(() -> {
            StreamingMasker masker = new StreamingMasker();
            StringBuilder original = new StringBuilder();
            return chain.nextStream(request)
                    .<ChatClientResponse>handle((chunk, sink) -> {
                        String text = textOf(chunk);
                        if (text == null || text.isEmpty() || hasToolCalls(chunk)) {
                            sink.next(chunk);
                            return;
                        }
                        original.append(text);
                        String safe = masker.push(text);
                        if (!safe.isEmpty()) {
                            sink.next(withText(chunk, safe));
                        }
                    })
                    .concatWith(Flux.defer(() -> {
                        String rest = masker.finish();
                        return rest.isEmpty() ? Flux.<ChatClientResponse>empty() : Flux.just(textOnly(rest));
                    }))
                    .doFinally(signal -> report(request, original.toString(),
                            masker.cardsMasked(), masker.ssnsMasked()));
        });
    }

    @Override
    public String getName() {
        return "OutputGuardrailAdvisor";
    }

    @Override
    public int getOrder() {
        // Below the memory advisor (so memory stores masked text), above the token audit (which needs raw chunks)
        return Ordered.LOWEST_PRECEDENCE - 200;
    }

    private void report(ChatClientRequest request, String reply, int cards, int ssns) {
        flag("card_masked", cards);
        flag("ssn_masked", ssns);

        Object collected = request.context() == null ? null : request.context().get(ToolResultCollector.KEY);
        if (collected instanceof ToolResultCollector results) {
            AmountCheck.Findings findings = AmountCheck.check(reply, results.text() + "\n" + lastUserText(request));
            flag("amount_not_in_tool_results", findings.unsupportedAmounts());
            flag("date_not_in_tool_results", findings.unsupportedDates());
        }
    }

    private void flag(String reason, int count) {
        if (count <= 0) {
            return;
        }
        log.warn("OUTPUT GUARDRAIL: reason={}, count={}", reason, count);
        if (registry != null) {
            Counter.builder("ai.output.flags").tag("reason", reason).register(registry).increment(count);
        }
    }

    private static String lastUserText(ChatClientRequest request) {
        List<Message> messages = request.prompt().getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage user) {
                return user.getText();
            }
        }
        return "";
    }

    private static String textOf(ChatClientResponse response) {
        if (response == null || response.chatResponse() == null || response.chatResponse().getResult() == null) {
            return null;
        }
        return response.chatResponse().getResult().getOutput().getText();
    }

    private static boolean hasToolCalls(ChatClientResponse response) {
        return response.chatResponse().getResult().getOutput().hasToolCalls();
    }

    /** Same response, with the reply text replaced. Keeps metadata such as token usage. */
    private static ChatClientResponse withText(ChatClientResponse response, String text) {
        ChatResponse chat = response.chatResponse();
        Generation generation = chat.getResult();
        AssistantMessage message = new AssistantMessage(text, generation.getOutput().getMetadata());
        ChatResponse replaced = new ChatResponse(
                List.of(new Generation(message, generation.getMetadata())), chat.getMetadata());
        return response.mutate().chatResponse(replaced).build();
    }

    private static ChatClientResponse textOnly(String text) {
        ChatResponse chat = new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
        return ChatClientResponse.builder().chatResponse(chat).build();
    }
}
