package com.example.hotelai.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The system prompts are StringTemplate files: a stray brace breaks every chat request at runtime.
 * Render them with the same parameters the controllers pass.
 */
class PromptTemplateRenderTest {

    private static String render(String file, Map<String, Object> params) throws Exception {
        String text = new ClassPathResource("promptTemplates/" + file).getContentAsString(StandardCharsets.UTF_8);
        return new PromptTemplate(text).render(params);
    }

    @Test
    void playerdataPromptRendersAndRoutesEngineeringQuestionsToTheTool() throws Exception {
        String out = render("playerdataConciergeTemplate.st",
                Map.of("today", "2026-05-10", "dbEnv", "LOCAL", "propCodesContext", ""));
        assertTrue(out.contains("Today is 2026-05-10"));
        assertTrue(out.contains("you MUST call searchEngineeringDocs"));
        assertTrue(out.contains("kb-answer"));
        assertTrue(out.contains("flowchart TD"));
    }

    @Test
    void loyaltyPromptRenders() throws Exception {
        String out = render("loyaltyConciergeTemplate.st",
                Map.of("today", "2026-05-10", "callerId", "c1", "propCodesContext", ""));
        assertTrue(out.contains("you MUST call searchKnowledgeBase"));
    }
}
