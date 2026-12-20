package com.example.hotelai.rag;

import com.example.hotelai.rag.rerank.RagRerankSettings;
import com.example.hotelai.rag.rerank.Reranker;
import com.example.hotelai.rag.rerank.RerankingDocumentRetriever;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

/**
 * Builds the retrieval advisor the chat uses. The chat and the RAG evaluation both call this, so
 * what the evaluation measures is what users get.
 *
 * Vector-only (default): Spring AI's QuestionAnswerAdvisor with the app.rag.* settings.
 * Hybrid (app.rag.hybrid.enabled=true): RetrievalAugmentationAdvisor with HybridDocumentRetriever.
 */
public final class RagAdvisorFactory {

    private RagAdvisorFactory() {
    }

    public static Advisor create(VectorStore vectorStore, RagSearchSettings search,
                                 RagHybridSettings hybrid, Bm25Index keywordIndex) {
        if (!hybrid.enabled()) {
            return QuestionAnswerAdvisor.builder(vectorStore)
                    .searchRequest(search.searchRequest())
                    .build();
        }
        return RetrievalAugmentationAdvisor.builder()
                .documentRetriever(new HybridDocumentRetriever(vectorStore, keywordIndex, search, hybrid))
                // This chat client also handles bookings and tool calls. When nothing is retrieved the
                // user's message must pass through unchanged. The default would replace it with a
                // "you cannot answer" instruction and break every non-policy turn.
                .queryAugmenter(ContextualQueryAugmenter.builder().allowEmptyContext(true).build())
                .build();
    }

    /**
     * The retriever behind the knowledge-base tool: hybrid when enabled, otherwise vector only with
     * the same top-k and threshold as app.rag.*.
     */
    public static DocumentRetriever retriever(VectorStore vectorStore, RagSearchSettings search,
                                              RagHybridSettings hybrid, Bm25Index keywordIndex) {
        return retriever(vectorStore, search, hybrid, keywordIndex, null, RagRerankSettings.defaults());
    }

    /** Same, with an optional second stage: the reranker re-orders a wider candidate list. */
    public static DocumentRetriever retriever(VectorStore vectorStore, RagSearchSettings search,
                                              RagHybridSettings hybrid, Bm25Index keywordIndex,
                                              Reranker reranker, RagRerankSettings rerank) {
        boolean rerankOn = reranker != null && rerank.enabled();
        if (hybrid.enabled()) {
            HybridDocumentRetriever hybridRetriever = new HybridDocumentRetriever(vectorStore, keywordIndex, search, hybrid);
            return rerankOn
                    ? new RerankingDocumentRetriever(hybridRetriever::retrieve, reranker,
                            search.topK(), rerank.candidates(), rerank.minScore())
                    : hybridRetriever;
        }
        if (rerankOn) {
            return new RerankingDocumentRetriever(
                    (text, n) -> vectorStore.similaritySearch(SearchRequest.builder()
                            .query(text).topK(n).similarityThreshold(search.similarityThreshold()).build()),
                    reranker, search.topK(), rerank.candidates(), rerank.minScore());
        }
        return VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(search.topK())
                .similarityThreshold(search.similarityThreshold())
                .build();
    }

    public static String describe(RagHybridSettings hybrid) {
        return hybrid.enabled()
                ? "hybrid: BM25 + vector, fused with RRF (k=" + hybrid.rrfK() + ")"
                : "vector only";
    }

    public static String describe(RagHybridSettings hybrid, RagRerankSettings rerank, boolean rerankerPresent) {
        return describe(hybrid) + (rerank.enabled() && rerankerPresent
                ? ", then rerank " + rerank.candidates() + " candidates with " + rerank.model()
                : "");
    }

    /**
     * The chunks an advisor put in the response context. QuestionAnswerAdvisor and
     * RetrievalAugmentationAdvisor use different keys, so look under both.
     */
    public static List<Document> retrievedDocuments(Map<String, Object> context) {
        Object docs = context.get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        if (docs == null) docs = context.get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        if (docs instanceof List<?> list) {
            return list.stream().filter(Document.class::isInstance).map(Document.class::cast).toList();
        }
        return List.of();
    }
}
