package com.example.hotelai.insights;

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
 * PlayerData Insights endpoint — natural language reporting over hotel data.
 *
 * Revenue managers, loyalty program managers, and ops staff ask plain-English
 * questions. The AI translates them to SQL, executes safely against the
 * read-only PlayerData database, and presents results with business context.
 *
 * Examples:
 *   /api/insights?session=rev1&message=Top 10 players by revenue at DEMO1 last 6 months
 *   /api/insights?session=rev1&message=Compare addon spend between comp and paid stays
 *   /api/insights?session=rev1&message=Which offers have the highest redemption rate?
 *   /api/insights?session=rev1&message=Show me booking trends by month for DEMO2
 *   /api/insights?session=rev1&message=How many players upgraded from Gold to Platinum?
 *
 * The "session" param groups messages into a conversation (memory), allowing
 * follow-up questions: "Break that down by property" after an initial query.
 */
@RestController
public class InsightsController {

    private final ChatClient insights;
    private final PlayerDataDbEnvSelector dbEnvSelector;

    public InsightsController(@Qualifier("insightsChatClient") ChatClient insights,
                              PlayerDataDbEnvSelector dbEnvSelector) {
        this.insights = insights;
        this.dbEnvSelector = dbEnvSelector;
    }

    /**
     * SSE-streamed token wrapper — same pattern as the Loyalty Concierge.
     */
    private record TokenDelta(String t) {}

    @GetMapping(value = "/api/insights", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<TokenDelta> query(
            @RequestParam(defaultValue = "default") String session,
            @RequestParam(defaultValue = "LOCAL") String dbEnv,
            @RequestParam String message) {

        dbEnvSelector.set(dbEnv);
        String today = java.time.LocalDate.now().toString();

        Map<String, Object> toolContext = new HashMap<>();
        toolContext.put("dbEnv", dbEnv);
        toolContext.put("auditScope", "insights-" + session);

        return insights.prompt()
                .advisors(a -> a.param(CONVERSATION_ID, "insights-" + session))
                .toolContext(toolContext)
                .system(s -> s
                        .param("today", today)
                        .param("dbEnv", dbEnv))
                .user(message)
                .stream()
                .content()
                .map(TokenDelta::new)
                .doFinally(signal -> dbEnvSelector.clear());
    }
}
