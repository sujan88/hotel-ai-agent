package com.example.hotelai.rag.engineering;

import com.example.hotelai.rag.Bm25Index;
import com.example.hotelai.rag.RagAdvisorFactory;
import com.example.hotelai.rag.RagHybridSettings;
import com.example.hotelai.rag.RagSearchSettings;
import com.example.hotelai.rag.load.KnowledgeBaseLoader;
import com.example.hotelai.rag.rerank.CohereReranker;
import com.example.hotelai.rag.rerank.RagRerankSettings;
import com.example.hotelai.rag.rerank.Reranker;
import com.example.hotelai.rag.tool.EngineeringDocsTool;
import io.qdrant.client.QdrantClient;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * The second knowledge base: engineering documents in their own Qdrant collection with their own
 * keyword index. It reuses the Qdrant client and embedding model of the main knowledge base.
 *
 * It is deliberately NOT exposed as a VectorStore bean. A second VectorStore bean would switch off
 * Spring AI's auto-configured store (it is @ConditionalOnMissingBean) and break the policy knowledge base.
 *
 * Anything missing (no Qdrant, no embedding key, switched off) leaves the tool absent and the app running.
 */
@Component
public class EngineeringKnowledgeBase {

    private static final Logger log = LoggerFactory.getLogger(EngineeringKnowledgeBase.class);

    private final ObjectProvider<QdrantClient> qdrantClient;
    private final ObjectProvider<EmbeddingModel> embeddingModel;
    private final RagSearchSettings search;
    private final RagHybridSettings hybrid;
    private final RagRerankSettings rerank;

    @Value("${app.rag.engineering.enabled:true}")
    private boolean enabled;

    @Value("${app.rag.engineering.collection-name:engineering-knowledge-base}")
    private String collectionName;

    @Value("${app.rag.engineering.docs-pattern:classpath*:/docs/engineering/*.md}")
    private String docsPattern;

    @Value("${app.rag.force-reload:false}")
    private boolean forceReload;

    @Value("${OPENAI_EMBEDDING_KEY:}")
    private String embeddingKey;

    @Value("${COHERE_API_KEY:}")
    private String cohereKey;

    private EngineeringDocsTool tool;

    public EngineeringKnowledgeBase(ObjectProvider<QdrantClient> qdrantClient, ObjectProvider<EmbeddingModel> embeddingModel,
                                    RagSearchSettings search, RagHybridSettings hybrid, RagRerankSettings rerank) {
        this.qdrantClient = qdrantClient;
        this.embeddingModel = embeddingModel;
        this.search = search;
        this.hybrid = hybrid;
        this.rerank = rerank;
    }

    @PostConstruct
    void init() {
        QdrantClient client = qdrantClient.getIfAvailable();
        EmbeddingModel embeddings = embeddingModel.getIfUnique();
        boolean keyMissing = embeddingKey == null || embeddingKey.isBlank();
        if (!enabled || client == null || embeddings == null || keyMissing) {
            log.info("Engineering knowledge base OFF (enabled={}, qdrant={}, embeddings={}, OPENAI_EMBEDDING_KEY {}).",
                    enabled, client != null, embeddings != null, keyMissing ? "not set" : "present");
            return;
        }
        try {
            QdrantVectorStore store = QdrantVectorStore.builder(client, embeddings)
                    .collectionName(collectionName)
                    .initializeSchema(true)
                    .build();
            store.afterPropertiesSet();   // creates the collection on first start
            Bm25Index keywordIndex = new Bm25Index();
            new KnowledgeBaseLoader(store, keywordIndex, docsPattern, forceReload, "ENGINEERING",
                    "EngineeringKnowledgeBase").load();
            Reranker reranker = rerank.enabled() && cohereKey != null && !cohereKey.isBlank()
                    ? new CohereReranker(rerank, cohereKey) : null;
            if (rerank.enabled() && reranker == null) {
                log.warn("Engineering knowledge base: app.rag.rerank.enabled=true but COHERE_API_KEY is not set; reranking is OFF.");
            }
            tool = new EngineeringDocsTool(RagAdvisorFactory.retriever(store, search, hybrid, keywordIndex, reranker, rerank));
            log.info("Engineering knowledge base ON: collection {}, {} chunks in the keyword index, {}.",
                    collectionName, keywordIndex.size(), RagAdvisorFactory.describe(hybrid, rerank, reranker != null));
        } catch (Exception e) {
            log.warn("Engineering knowledge base OFF: could not start ({}). The chats are unaffected.", e.getMessage());
            tool = null;
        }
    }

    /** The search tool, when the engineering knowledge base started. */
    public Optional<EngineeringDocsTool> tool() {
        return Optional.ofNullable(tool);
    }
}
