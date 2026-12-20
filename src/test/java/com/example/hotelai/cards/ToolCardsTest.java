package com.example.hotelai.cards;

import com.example.hotelai.loyalty.intelligence.LoyaltyIntelligenceTools;
import com.example.hotelai.loyalty.tool.LoyaltyConciergeTools;
import com.example.hotelai.tools.ToolGuard;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolCardsTest {

    @Test
    void everyMappedCardFileLoadsAndEveryMappedToolHasACard() {
        ToolCards cards = new ToolCards();   // loads all files; throws if one is missing
        for (String tool : ToolCards.CARD_FILE_BY_TOOL.keySet()) {
            assertTrue(cards.hasCard(tool), tool);
        }
    }

    @Test
    void everyMappedToolIsARealLoyaltyTool() {
        Set<String> real = new HashSet<>();
        real.addAll(ToolGuard.riskByToolName(LoyaltyConciergeTools.class).keySet());
        real.addAll(ToolGuard.riskByToolName(LoyaltyIntelligenceTools.class).keySet());

        Set<String> unknown = new TreeSet<>(ToolCards.CARD_FILE_BY_TOOL.keySet());
        unknown.removeAll(real);

        assertTrue(unknown.isEmpty(), "cards mapped to tools that do not exist (renamed?): " + unknown);
    }

    @Test
    void attachAppendsTheCardAfterTheRawResult() {
        ToolCards cards = ToolCards.of(Map.of("checkAvailability", "<div>CARD</div>"));

        String out = cards.attach("checkAvailability", "{\"rooms\":[1]}");

        assertTrue(out.startsWith("{\"rooms\":[1]}"), out);
        assertTrue(out.contains("RENDER AS HTML CARD"), out);
        assertTrue(out.endsWith("<div>CARD</div>"), out);
        assertEquals(1, out.split("RENDER AS HTML CARD", -1).length - 1);
    }

    @Test
    void attachLeavesUnmappedToolsAndEmptyResultsAlone() {
        ToolCards cards = ToolCards.of(Map.of("checkAvailability", "<div>CARD</div>"));

        assertEquals("{\"a\":1}", cards.attach("listOffers", "{\"a\":1}"));
        for (String empty : new String[]{null, "", "  ", "[]", "{}", "null", "\"\""}) {
            assertSame(empty, cards.attach("checkAvailability", empty));
        }
        assertFalse(ToolCards.none().hasCard("checkAvailability"));
    }

    /**
     * Classes the cards already used before they were split out of htmlCardTemplates.st, which the page has
     * no CSS rule for (so those parts render unstyled). Define them in loyalty-chat.html, then delete them here.
     */
    private static final Set<String> KNOWN_UNDEFINED = Set.of(
            "reservation-detail-card: sg-section-title",
            "reservation-detail-card: sg-total-row",
            "reservation-lookup-card: sg-section-title",
            "tax-and-policy-card: sg-label",
            "tax-and-policy-card: sg-value");

    /**
     * loyalty-chat.html keeps only the class attribute of model HTML (sanitizeModelHtml), so a card that relies on
     * style="..." renders as plain stacked text. These cards still do and are shown unstyled in part. Move their
     * styling into page CSS classes, then delete them here.
     */
    private static final Set<String> KNOWN_INLINE_STYLE = Set.of("tax-and-policy-card", "player-comparison-card");

    @Test
    void cardsDoNotRelyOnInlineStylesBecauseThePageDropsThem() throws Exception {
        Set<String> offenders = new TreeSet<>();
        for (String file : new TreeSet<>(ToolCards.CARD_FILE_BY_TOOL.values())) {
            String card = new ClassPathResource(ToolCards.CARD_DIR + file + ".st").getContentAsString(StandardCharsets.UTF_8);
            if (card.contains("style=") && !KNOWN_INLINE_STYLE.contains(file)) {
                offenders.add(file);
            }
        }
        assertTrue(offenders.isEmpty(), "cards with inline styles, which the page strips: " + offenders);
    }

    @Test
    void publicAvailabilityHasItsOwnCardWithNoOfferWording() throws Exception {
        assertEquals("public-availability-card", ToolCards.CARD_FILE_BY_TOOL.get("checkPublicAvailability"));
        assertEquals("availability-room-cards", ToolCards.CARD_FILE_BY_TOOL.get("checkAvailability"));

        String publicCard = new ClassPathResource(ToolCards.CARD_DIR + "public-availability-card.st")
                .getContentAsString(StandardCharsets.UTF_8);
        assertFalse(publicCard.contains("[offerMatched"), "public rates have no offer to match");
        assertFalse(publicCard.contains("[offerCode]"));
        assertTrue(publicCard.contains("Public rates"));
    }

    @Test
    void availabilityCardPlaceholdersNameRealFieldsOfTheAvailabilityData() throws Exception {
        Set<String> known = new HashSet<>(Set.of("nights", "adults"));   // worked out by the model, not in the data
        for (Class<?> type : new Class<?>[]{
                com.example.hotelai.loyalty.model.LoyaltyModels.AvailabilityResult.class,
                com.example.hotelai.loyalty.model.LoyaltyModels.AvailableRoomSummary.class,
                com.example.hotelai.loyalty.model.LoyaltyModels.RatePlanSummary.class}) {
            for (var component : type.getRecordComponents()) {
                known.add(component.getName());
            }
        }
        Pattern placeholder = Pattern.compile("\\[([a-z][A-Za-z]*)");

        Set<String> unknown = new TreeSet<>();
        for (String file : new String[]{"availability-room-cards", "public-availability-card"}) {
            String card = new ClassPathResource(ToolCards.CARD_DIR + file + ".st").getContentAsString(StandardCharsets.UTF_8);
            Matcher m = placeholder.matcher(card);
            while (m.find()) {
                String name = m.group(1);
                if (!name.equals("if") && !known.contains(name)) {
                    unknown.add(file + ": " + name);
                }
            }
        }
        assertTrue(unknown.isEmpty(), "placeholders that are not fields of the availability result: " + unknown);
    }

    @Test
    void cardsOnlyUseCssClassesThatTheChatPageDefines() throws Exception {
        String page = new ClassPathResource("static/loyalty-chat.html").getContentAsString(StandardCharsets.UTF_8);
        Pattern classAttr = Pattern.compile("class=\"([^\"]+)\"");

        Set<String> missing = new TreeSet<>();
        for (String file : new TreeSet<>(ToolCards.CARD_FILE_BY_TOOL.values())) {
            String card = new ClassPathResource(ToolCards.CARD_DIR + file + ".st").getContentAsString(StandardCharsets.UTF_8);
            Matcher m = classAttr.matcher(card);
            while (m.find()) {
                for (String token : m.group(1).split("\\s+")) {
                    if (token.startsWith("[") || token.isBlank()) {
                        continue;   // a placeholder such as [css-key], not a class
                    }
                    if (!Pattern.compile("\\." + Pattern.quote(token) + "(?![\\w-])").matcher(page).find()) {
                        missing.add(file + ": " + token);
                    }
                }
            }
        }
        missing.removeAll(KNOWN_UNDEFINED);
        assertTrue(missing.isEmpty(), "classes used in cards but not defined in loyalty-chat.html: " + missing);
    }
}
