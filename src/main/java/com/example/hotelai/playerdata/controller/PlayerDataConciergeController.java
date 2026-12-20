package com.example.hotelai.playerdata.controller;

import com.example.hotelai.rag.RagSourceCollector;
import com.example.hotelai.rag.RagSourcesEvent;
import com.example.hotelai.playerdata.config.PlayerDataDbEnvSelector;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.Map;

import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

/**
 * PlayerData Concierge endpoint — lightweight AI agent for player database analytics.
 *
 * Uses ONLY the PlayerPreferenceTools (PlayerData MySQL queries). No loyalty API calls,
 * no reservation booking, no CRS session management. This is the token-efficient
 * alternative for pure database analytics conversations.
 *
 * Use cases:
 *   - Player preference lookups
 *   - Stay history and patterns
 *   - Comp night analysis and eligibility
 *   - Addon affinity and booking history
 *   - Player persona / behavioral segmentation
 *
 * Example:
 *   /api/playerdata?session=ops1&message=What are the preferences for account 1111?
 *   /api/playerdata?session=ops1&message=Show comp night usage for the last 6 months
 *   /api/playerdata?session=ops1&dbEnv=LOCAL&message=Get stay profile for account 5678
 */
@RestController
public class PlayerDataConciergeController {

    private final ChatClient playerdata;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public PlayerDataConciergeController(@Qualifier("playerdataChatClient") ChatClient playerdata,
                                        PlayerDataDbEnvSelector dbEnvSelector) {
        this.playerdata = playerdata;
        this.dbEnvSelector = dbEnvSelector;
    }

    private record TokenDelta(String t) {}

    @GetMapping(value = "/api/playerdata", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<Object> chat(
            @RequestParam(defaultValue = "default") String session,
            @RequestParam(required = false) String propertyCodes,
            @RequestParam(defaultValue = "LOCAL") String dbEnv,
            @RequestParam String message) {

        dbEnvSelector.set(dbEnv);
        String today = java.time.LocalDate.now().toString();
        boolean hasProps = propertyCodes != null && !propertyCodes.isBlank();

        String propCodesContext = hasProps
                ? " Property codes in session: " + propertyCodes
                        + " — these are SHORT CODES, NOT numeric propertyIds."
                        + " ALWAYS call resolvePropertyId(code) to get the numeric propertyId"
                        + " before calling any comp restriction or database tool."
                : "";

        Map<String, Object> toolContext = new HashMap<>();
        RagSourceCollector ragSources = new RagSourceCollector();
        toolContext.put(RagSourceCollector.CONTEXT_KEY, ragSources);
        toolContext.put("dbEnv", dbEnv);
        toolContext.put("auditScope", "sg-" + session);
        if (hasProps) toolContext.put("propertyCodes", propertyCodes);

        return playerdata.prompt()
                .advisors(a -> a.param(CONVERSATION_ID, "sg-" + session))
                .toolContext(toolContext)
                .system(s -> s
                        .param("today", today)
                        .param("dbEnv", dbEnv)
                        .param("propCodesContext", propCodesContext))
                .user(message)
                .stream()
                .content()
                .map(text -> (Object) new TokenDelta(text))
                // When searchEngineeringDocs ran, the chunks it returned follow the last token as one "sources" event.
                .concatWith(Flux.defer(() -> RagSourcesEvent.after(ragSources)))
                .doFinally(signal -> dbEnvSelector.clear());
    }
}
