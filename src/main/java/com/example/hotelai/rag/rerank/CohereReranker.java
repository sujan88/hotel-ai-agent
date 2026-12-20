package com.example.hotelai.rag.rerank;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Cohere Rerank v2: POST /v2/rerank with the question and the candidate texts. */
public class CohereReranker implements Reranker {

    private final RestClient http;
    private final String model;

    public CohereReranker(RagRerankSettings settings, String apiKey) {
        this(settings, apiKey, RestClient.builder().requestFactory(timeouts(settings.timeoutMs())));
    }

    /** For tests: a builder bound to a mock server. */
    public CohereReranker(RagRerankSettings settings, String apiKey, RestClient.Builder builder) {
        this.model = settings.model();
        this.http = builder
                .baseUrl(settings.baseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .defaultHeader("X-Client-Name", "hotel-ai-agent")
                .build();
    }

    private static SimpleClientHttpRequestFactory timeouts(int timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        return factory;
    }

    @Override
    public List<Scored> rerank(String query, List<String> texts, int topN) {
        JsonNode root = http.post()
                .uri("/v2/rerank")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", model, "query", query, "documents", texts, "top_n", Math.min(topN, texts.size())))
                .retrieve()
                .body(JsonNode.class);
        List<Scored> scored = new ArrayList<>();
        if (root == null || !root.path("results").isArray()) {
            throw new IllegalStateException("Cohere rerank returned no results array");
        }
        for (JsonNode r : root.path("results")) {
            int index = r.path("index").asInt(-1);
            if (index < 0 || index >= texts.size()) {
                throw new IllegalStateException("Cohere rerank returned an index outside the request: " + index);
            }
            scored.add(new Scored(index, r.path("relevance_score").asDouble()));
        }
        return scored;
    }
}
