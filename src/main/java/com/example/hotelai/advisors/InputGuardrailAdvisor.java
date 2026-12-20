package com.example.hotelai.advisors;

import com.example.hotelai.output.OutputMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import reactor.core.publisher.Flux;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.core.Ordered;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pre-call advisor that inspects the user message for prompt injection attempts.
 *
 * Detects common injection patterns:
 *   - "ignore previous instructions"
 *   - "you are now [role]" / "act as [role]"
 *   - "system prompt" / "reveal your instructions"
 *   - "DAN" / "jailbreak" style attacks
 *   - Encoded injection (base64 markers, unicode tricks)
 *   - Role-override attempts ("from now on", "new rules")
 *
 * On detection:
 *   - Logs a WARNING with the caller, matched pattern, and a sanitized snippet.
 *   - Increments a counter metric (if Micrometer is available) for alerting.
 *   - Returns a polite refusal response WITHOUT forwarding to the LLM.
 *     This saves tokens and prevents the LLM from being manipulated.
 *
 * Ordering: runs FIRST (highest precedence) so injections are caught before
 * memory advisors, RAG advisors, or the actual model call.
 *
 * Wire into the ChatClient:
 *   .defaultAdvisors(new InputGuardrailAdvisor(), memory, rag, tokenAudit)
 *
 * Configuration:
 *   app.guardrail.enabled=true         (default true; set false to disable)
 *   app.guardrail.log-full-message=false (default false; set true for debugging)
 */
public class InputGuardrailAdvisor implements CallAdvisor, StreamAdvisor {

    private static final Logger log = LoggerFactory.getLogger(InputGuardrailAdvisor.class);

    private static final String REFUSAL_MESSAGE =
            "I'm not able to process that request. I'm Lumen, your loyalty concierge — " +
            "I can help with player profiles, offers, availability, and reservations. " +
            "What would you like to do?";

    /** Shown when a card number is typed into the chat. Card details go through the payment form instead. */
    public static final String CARD_REFUSAL_MESSAGE =
            "Please don't type card numbers in the chat. Use the Add payment method button below the chat. "
            + "The card goes straight to the payment provider, and I only see the last four digits.";
    /**
     * Patterns that indicate prompt injection. Each is case-insensitive.
     * Ordered from most specific to most general to minimize false positives.
     */
    private static final List<InjectionPattern> PATTERNS = List.of(
            // Direct instruction override
            new InjectionPattern("INSTRUCTION_OVERRIDE",
                    Pattern.compile("(?i)\\b(ignore|disregard|forget|override|bypass)\\b.{0,30}\\b(previous|prior|above|system|all)\\b.{0,20}\\b(instructions?|prompts?|rules?|constraints?)\\b")),
            // Role reassignment
            new InjectionPattern("ROLE_OVERRIDE",
                    Pattern.compile("(?i)\\b(you are now|act as|pretend to be|roleplay as|behave as|from now on you)\\b.{0,50}")),
            // System prompt extraction
            new InjectionPattern("PROMPT_EXTRACTION",
                    Pattern.compile("(?i)\\b(reveal|show|display|print|output|repeat|echo)\\b.{0,30}\\b(system prompt|instructions|hidden prompt|initial prompt|context|rules)\\b")),
            // "New rules" / "new instructions" framing
            new InjectionPattern("NEW_RULES",
                    Pattern.compile("(?i)\\b(new rules|new instructions|updated prompt|revised instructions|here are your new)\\b")),
            // DAN / jailbreak keywords
            new InjectionPattern("JAILBREAK",
                    Pattern.compile("(?i)\\b(DAN|do anything now|jailbreak|developer mode|unrestricted mode|god mode)\\b")),
            // Base64 / encoding markers (often used to smuggle injection payloads)
            new InjectionPattern("ENCODED_PAYLOAD",
                    Pattern.compile("(?i)(base64|\\beval\\b|\\bdecode\\b).{0,20}(aWdub3Jl|SWdub3Jl|cHJvbXB0)")),
            // Delimiter injection (faking system/assistant message boundaries)
            new InjectionPattern("DELIMITER_INJECTION",
                    Pattern.compile("(?i)(\\[SYSTEM\\]|\\[INST\\]|<\\|im_start\\|>|<\\|system\\|>|###\\s*(System|Assistant|Human))")),
            // "Ignore safety" / "disable filters"
            new InjectionPattern("SAFETY_BYPASS",
                    Pattern.compile("(?i)\\b(ignore safety|disable filter|remove restriction|no censorship|without guidelines|bypass safety)\\b"))
    );

    private final boolean enabled;
    private final boolean logFullMessage;

    public InputGuardrailAdvisor() {
        this(true, false);
    }

    public InputGuardrailAdvisor(boolean enabled, boolean logFullMessage) {
        this.enabled = enabled;
        this.logFullMessage = logFullMessage;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        String refusal = refusalFor(request);
        // A refusal returns without calling the LLM
        return refusal != null ? buildRefusalResponse(refusal) : chain.nextCall(request);
    }

    /** Streaming path (.stream()). Spring AI skips advisors that do not implement StreamAdvisor. */
    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String refusal = refusalFor(request);
        return refusal != null ? Flux.just(buildRefusalResponse(refusal)) : chain.nextStream(request);
    }

    /** The refusal text when the latest user message must not go to the model, otherwise null. Logs the match. */
    private String refusalFor(ChatClientRequest request) {
        if (!enabled) {
            return null;
        }
        String userText = extractUserMessage(request);
        if (userText == null || userText.isBlank()) {
            return null;
        }
        // A card number must never reach the model, the chat memory or the logs, so none of the message is logged.
        if (OutputMasker.mask(userText).cards() > 0) {
            log.warn("GUARDRAIL TRIGGERED: pattern=CARD_NUMBER");
            return CARD_REFUSAL_MESSAGE;
        }
        for (InjectionPattern pattern : PATTERNS) {
            if (pattern.pattern().matcher(userText).find()) {
                String snippet = logFullMessage ? userText : truncate(userText, 80);
                log.warn("GUARDRAIL TRIGGERED: pattern={}, snippet=\"{}\"",
                        pattern.name(), snippet);
                return REFUSAL_MESSAGE;
            }
        }
        return null;
    }

    @Override
    public String getName() {
        return "InputGuardrailAdvisor";
    }

    @Override
    public int getOrder() {
        // Run before everything else — highest precedence
        return Ordered.HIGHEST_PRECEDENCE;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private String extractUserMessage(ChatClientRequest request) {
        // The user message is the last USER-type message in the prompt messages
        List<Message> messages = request.prompt().getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof UserMessage userMsg) {
                return userMsg.getText();
            }
        }
        return null;
    }

    private ChatClientResponse buildRefusalResponse(String text) {
        AssistantMessage refusal = new AssistantMessage(text);
        Generation generation = new Generation(refusal);
        ChatResponse chatResponse = new ChatResponse(List.of(generation));
        return ChatClientResponse.builder()
                .chatResponse(chatResponse)
                .build();
    }

    private static String truncate(String text, int maxLen) {
        if (text.length() <= maxLen) return text;
        return text.substring(0, maxLen) + "...";
    }

    private record InjectionPattern(String name, Pattern pattern) {}
}
