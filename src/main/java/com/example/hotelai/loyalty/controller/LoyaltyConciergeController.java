package com.example.hotelai.loyalty.controller;

import com.example.hotelai.limits.LimitedToolCallingManager;
import com.example.hotelai.loyalty.service.LoyaltyEnvSelector;
import com.example.hotelai.loyalty.service.BookingRequestIdentity;
import jakarta.servlet.http.HttpServletRequest;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import com.example.hotelai.rag.RagSourceCollector;
import com.example.hotelai.rag.RagSourcesEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

/**
 * Loyalty Concierge endpoint — tool-calling agent with memory over the CRS
 * loyalty operations (mock or live QA, per app.loyalty.gateway).
 *
 * The "caller" param is an untrusted conversation selector, scoped to the server session.
 * Authentication is supplied by the hosting application (or explicit local demo mode).
 * The server derives a scope from the principal, HTTP session, conversation and environment.
 * This scope keys tool state and chat memory; it is never a player accountId.
 * Supply a loyalty accountId in the message or identify the player with searchPlayers.
 * Example (authenticated session, or explicit local demo mode):
 *   /api/loyalty?caller=conversation-1&message=Show offers for player 1111

 */
@RestController
public class LoyaltyConciergeController {

    private static final Logger log = LoggerFactory.getLogger(LoyaltyConciergeController.class);

    private final ChatClient lumen;
    private final BookingRequestIdentity identity;
    private final LoyaltyEnvSelector envSelector;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public LoyaltyConciergeController(@Qualifier("loyaltyConciergeChatClient") ChatClient lumen,
                                      LoyaltyEnvSelector envSelector,
                                      PlayerDataDbEnvSelector dbEnvSelector, BookingRequestIdentity identity) {
        this.lumen = lumen;
        this.identity = identity;
        this.envSelector = envSelector;
        this.dbEnvSelector = dbEnvSelector;
    }

    /**
     * One streamed token wrapped in JSON so leading whitespace survives SSE parsing.
     * SSE strips ONE leading space after "data:" — wrapping in {"t":"..."} keeps
     * spaces safely inside the string value (same pattern OpenAI's own stream uses).
     */
    private record TokenDelta(String t) {}

    @GetMapping(value = "/api/loyalty", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<Object> chat(HttpServletRequest request, @RequestParam String caller,
                                 @RequestParam(required = false) String propertyCodes,
                                 @RequestParam(required = false) String env,
                                 @RequestParam(required = false, defaultValue = "LOCAL") String dbEnv,
                                 @RequestParam String message) {
        env = identity.environment(env);
        caller = identity.scope(request, caller, env, propertyCodes);
        final String conversationScope = caller;
        boolean hasProps = propertyCodes != null && !propertyCodes.isBlank();
        envSelector.set(env);
        dbEnvSelector.set(dbEnv);

        String today = java.time.LocalDate.now().toString();
        // Session context goes into system-prompt params — NOT the user message.
        // This prevents MessageChatMemoryAdvisor storing and replaying the prefix
        // on every subsequent turn (causing the user message to appear 3× in logs).
        String propCodesContext = hasProps
                ? " Property codes in session: " + propertyCodes
                        + " — these are SHORT CODES, NOT numeric propertyIds."
                        + " ALWAYS call resolvePropertyId(code) to get the numeric propertyId"
                        + " before calling any comp restriction, comp eligibility, or database tool."
                : "";

        Map<String, Object> toolContext = new HashMap<>();
        RagSourceCollector ragSources = new RagSourceCollector();
        toolContext.put(RagSourceCollector.CONTEXT_KEY, ragSources);
        toolContext.put("callerId", caller);
        // Counts rounds of tool calls for this one message; LimitedToolCallingManager enforces the cap.
        toolContext.put(LimitedToolCallingManager.ROUNDS_KEY,
                new AtomicInteger());
        // What the tools return this turn; the output guardrail checks the reply against it.
        com.example.hotelai.tools.ToolResultCollector toolResults = new com.example.hotelai.tools.ToolResultCollector();
        toolContext.put(com.example.hotelai.tools.ToolResultCollector.KEY, toolResults);
        if (hasProps) toolContext.put("propertyCodes", propertyCodes);
        // env + dbEnv go into toolContext so they propagate to tool execution threads
        // (ThreadLocal.set on the request thread does NOT reach Reactor worker threads).
        toolContext.put("env",   env   != null ? env   : "LOCAL");
        toolContext.put("dbEnv", dbEnv != null ? dbEnv : "LOCAL");

        // Stream tokens as they arrive; wrap in TokenDelta so JSON encoding preserves spaces in SSE.
        // When the model called searchKnowledgeBase, the chunks it got are sent once, after the
        // last token, as a "sources" event. Turns that never searched send none.
        return Flux.defer(() -> lumen.prompt()
                        .advisors(a -> a
                                .param(CONVERSATION_ID, conversationScope)
                                .param(com.example.hotelai.tools.ToolResultCollector.KEY, toolResults))
                        .toolContext(toolContext)
                        .system(s -> s
                                .param("today", today)
                                .param("callerId", conversationScope)
                                .param("propCodesContext", propCodesContext))
                        .user(message)
                        .stream()
                        .content()
                        .map(text -> (Object) new TokenDelta(text))
                        .concatWith(Flux.defer(() -> RagSourcesEvent.after(ragSources))))
                .doFinally(signal -> {
                    envSelector.clear();
                    dbEnvSelector.clear();
                });
    }
}
