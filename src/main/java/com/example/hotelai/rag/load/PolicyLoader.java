package com.example.hotelai.rag.load;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;

import java.util.List;

/**
 * Ingests the sample policy document into Qdrant on startup.
 *
 * Idempotency guard: probes the vector store first and skips ingestion if it
 * already has documents, unless app.rag.force-reload=true. This is the same
 * pattern you used in the BRG Agent's PDFLoader, trimmed for one source.
 */
//@Component
public class PolicyLoader {

    private static final Logger log = LoggerFactory.getLogger(PolicyLoader.class);

    private final VectorStore vectorStore;

    @Value("classpath:/docs/hotel-policies.md")
    private Resource policyDoc;

    @Value("${app.rag.force-reload:false}")
    private boolean forceReload;

    public PolicyLoader(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    @PostConstruct
    public void load() {
        if (!forceReload && alreadyIngested()) {
            log.info("PolicyLoader: vector store already populated; skipping ingestion. " +
                    "Set app.rag.force-reload=true to re-embed.");
            return;
        }
        TikaDocumentReader reader = new TikaDocumentReader(policyDoc);
        List<Document> chunks = new TokenTextSplitter().apply(reader.read());
        chunks.forEach(c -> c.getMetadata().put("source", "hotel-policies.md"));
        vectorStore.add(chunks);
        log.info("PolicyLoader: ingested {} chunks from hotel-policies.md", chunks.size());
    }

    private boolean alreadyIngested() {
        try {
            return !vectorStore.similaritySearch(
                    SearchRequest.builder().query("policy").topK(1).build()).isEmpty();
        } catch (Exception e) {
            log.warn("PolicyLoader: probe failed ({}); proceeding with ingestion.", e.getMessage());
            return false;
        }
    }
}
