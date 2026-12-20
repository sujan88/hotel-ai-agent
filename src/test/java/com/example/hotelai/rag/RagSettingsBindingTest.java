package com.example.hotelai.rag;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Do the retrieval settings bind from application properties and from environment variables the way
 * the README says? A wrong property name would otherwise be ignored silently, so hybrid would stay off.
 */
class RagSettingsBindingTest {

    private static AnnotationConfigApplicationContext start(org.springframework.core.env.PropertySource<?> source) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        if (source != null) ctx.getEnvironment().getPropertySources().addFirst(source);
        ctx.register(RagSearchSettings.class, RagHybridSettings.class);
        ctx.refresh();
        return ctx;
    }

    @Test
    void withNothingSetTheDefaultsApplyAndHybridIsOff() {
        try (var ctx = start(null)) {
            RagSearchSettings search = ctx.getBean(RagSearchSettings.class);
            RagHybridSettings hybrid = ctx.getBean(RagHybridSettings.class);
            assertEquals(3, search.topK());
            assertEquals(0.55, search.similarityThreshold(), 1e-9);
            assertFalse(hybrid.enabled());
            assertEquals(20, hybrid.candidates());
            assertEquals(60, hybrid.rrfK());
            assertEquals(0.6, hybrid.minTermMatch(), 1e-9);
        }
    }

    @Test
    void propertiesOverrideTheDefaults() {
        var props = new MapPropertySource("test", Map.of(
                "app.rag.top-k", "5", "app.rag.similarity-threshold", "0.7",
                "app.rag.hybrid.enabled", "true", "app.rag.hybrid.candidates", "30",
                "app.rag.hybrid.rrf-k", "10", "app.rag.hybrid.min-term-match", "0.75"));
        try (var ctx = start(props)) {
            assertEquals(5, ctx.getBean(RagSearchSettings.class).topK());
            assertEquals(0.7, ctx.getBean(RagSearchSettings.class).similarityThreshold(), 1e-9);
            RagHybridSettings hybrid = ctx.getBean(RagHybridSettings.class);
            assertTrue(hybrid.enabled());
            assertEquals(30, hybrid.candidates());
            assertEquals(10, hybrid.rrfK());
            assertEquals(0.75, hybrid.minTermMatch(), 1e-9);
        }
    }

    @Test
    void theIntelliJEnvironmentVariableNamesWork() {
        // What you would type in a Run configuration: APP_RAG_HYBRID_ENABLED=true
        var env = new SystemEnvironmentPropertySource("systemEnvironment", Map.of(
                "APP_RAG_HYBRID_ENABLED", "true", "APP_RAG_HYBRID_MIN_TERM_MATCH", "0.7", "APP_RAG_TOP_K", "4"));
        try (var ctx = start(env)) {
            assertTrue(ctx.getBean(RagHybridSettings.class).enabled());
            assertEquals(0.7, ctx.getBean(RagHybridSettings.class).minTermMatch(), 1e-9);
            assertEquals(4, ctx.getBean(RagSearchSettings.class).topK());
        }
    }

    @Test
    void anOutOfRangeValueStopsTheAppFromStartingInsteadOfBeingIgnored() {
        var bad = new MapPropertySource("test", Map.of("app.rag.hybrid.min-term-match", "2"));
        assertThrows(Exception.class, () -> start(bad).close());
        var badThreshold = new MapPropertySource("test", Map.of("app.rag.similarity-threshold", "1.5"));
        assertThrows(Exception.class, () -> start(badThreshold).close());
    }
}
