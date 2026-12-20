package com.example.hotelai.cards;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The HTML card for each tool's result, loaded from {@code promptTemplates/cards/}.
 *
 * The chat UI shows replies as HTML. The model only needs a card's structure at the moment it writes
 * an answer from a tool result, so the matching card is attached to that tool result instead of sending
 * every card in the system prompt on every call. Only the card for the tool that ran is sent, and only
 * on that turn: chat memory stores user and assistant messages, never tool results.
 */
@Component
public class ToolCards {

    static final String CARD_DIR = "promptTemplates/cards/";

    /** Tool name to card file (without .st). A test checks that every tool here exists and every file exists. */
    static final Map<String, String> CARD_FILE_BY_TOOL = Map.of(
            "checkAvailability", "availability-room-cards",
            "checkPublicAvailability", "public-availability-card",
            "getTaxAndPolicyDetails", "tax-and-policy-card",
            "lookupReservations", "reservation-lookup-card",
            "getReservationDetail", "reservation-detail-card",
            "comparePlayers", "player-comparison-card",
            "rankPlayerOffers", "insight-card",
            "assessChurnRisk", "insight-card",
            "recommendNextBestAction", "insight-card");

    static final String INTRO = "\n\nRENDER AS HTML CARD (use this exact structure and class names, "
            + "with the real values in place of the [placeholders]):\n";

    private final Map<String, String> cardByTool;

    /** Loads every card file at startup, so a missing file fails the start and not a chat. */
    public ToolCards() {
        this(load());
    }

    private ToolCards(Map<String, String> cardByTool) {
        this.cardByTool = cardByTool;
    }

    /** For tests: a fixed set of cards. */
    public static ToolCards of(Map<String, String> cardByTool) {
        return new ToolCards(Map.copyOf(cardByTool));
    }

    /** For tests: no cards. */
    public static ToolCards none() {
        return new ToolCards(Map.of());
    }

    public boolean hasCard(String tool) {
        return cardByTool.containsKey(tool);
    }

    /** The tool result with its card appended, or the result unchanged when the tool has no card or returned nothing. */
    public String attach(String tool, String result) {
        String card = cardByTool.get(tool);
        if (card == null || isEmpty(result)) {
            return result;
        }
        return result + INTRO + card;
    }

    private static boolean isEmpty(String result) {
        if (result == null) {
            return true;
        }
        String trimmed = result.strip();
        return trimmed.isEmpty() || trimmed.equals("[]") || trimmed.equals("{}")
                || trimmed.equals("null") || trimmed.equals("\"\"");
    }

    private static Map<String, String> load() {
        Map<String, String> byFile = new HashMap<>();
        Map<String, String> byTool = new HashMap<>();
        for (Map.Entry<String, String> entry : CARD_FILE_BY_TOOL.entrySet()) {
            byTool.put(entry.getKey(), byFile.computeIfAbsent(entry.getValue(), ToolCards::read));
        }
        return Map.copyOf(byTool);
    }

    private static String read(String file) {
        try {
            return new ClassPathResource(CARD_DIR + file + ".st").getContentAsString(StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Missing HTML card file " + CARD_DIR + file + ".st", e);
        }
    }
}
