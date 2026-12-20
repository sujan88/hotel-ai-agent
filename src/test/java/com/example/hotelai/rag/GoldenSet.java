package com.example.hotelai.rag;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** The golden question set used to measure retrieval and answer quality. */
record GoldenSet(int version, String description, List<GoldenQuestion> questions) {

    /** One golden question. Out-of-scope questions have answerable=false and no expected sources. */
    record GoldenQuestion(String id,
                          boolean answerable,
                          String question,
                          List<String> expectedSources,
                          List<String> expectedPhrases,
                          String referenceAnswer) {
        GoldenQuestion {
            expectedSources = expectedSources == null ? List.of() : List.copyOf(expectedSources);
            expectedPhrases = expectedPhrases == null ? List.of() : List.copyOf(expectedPhrases);
        }
    }

    static final String RESOURCE = "/rag-eval/golden-questions.json";

    static GoldenSet load() {
        try (InputStream in = GoldenSet.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("Missing test resource " + RESOURCE);
            return new ObjectMapper().readValue(in, GoldenSet.class);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + RESOURCE, e);
        }
    }

    List<GoldenQuestion> answerable() {
        return questions.stream().filter(GoldenQuestion::answerable).toList();
    }

    List<GoldenQuestion> outOfScope() {
        return questions.stream().filter(q -> !q.answerable()).toList();
    }
}
