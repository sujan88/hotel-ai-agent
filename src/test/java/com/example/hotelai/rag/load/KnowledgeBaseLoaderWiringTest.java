package com.example.hotelai.rag.load;

import com.example.hotelai.rag.Bm25Index;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Guards against the loader silently not being created. It used to carry
 * @ConditionalOnBean(VectorStore.class), which Spring evaluates too early for a scanned
 * component, so the bean was skipped and Qdrant stayed empty with no error in the log.
 */
class KnowledgeBaseLoaderWiringTest {

    @Test
    void loaderIsCreatedAndWritesEveryDocWhenAVectorStoreExists() {
        VectorStore vectorStore = mock(VectorStore.class);
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getBeanFactory().registerSingleton("vectorStore", vectorStore);
            ctx.register(KnowledgeBaseLoader.class);
            ctx.refresh();

            assertNotNull(ctx.getBean(KnowledgeBaseLoader.class));
            verify(vectorStore, times(3)).add(anyList()); // one write per knowledge doc
        }
    }

    @Test
    void loaderFillsTheKeywordIndexFromEveryDoc() {
        VectorStore vectorStore = mock(VectorStore.class);
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getBeanFactory().registerSingleton("vectorStore", vectorStore);
            ctx.register(Bm25Index.class, KnowledgeBaseLoader.class);
            ctx.refresh();

            Bm25Index keywordIndex = ctx.getBean(Bm25Index.class);
            assertTrue(keywordIndex.size() >= 9, "expected the chunks of all three docs, got " + keywordIndex.size());
            assertFalse(keywordIndex.search("IncludeAvailableRoomsOnly", 3).isEmpty());
            assertFalse(keywordIndex.search("RedeemOfferTransactionException", 3).isEmpty());
        }
    }

    @Test
    void contextStillStartsWithoutAVectorStore() {
        // Bedrock profile: the Qdrant auto-configuration is excluded, so there is no VectorStore bean.
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(KnowledgeBaseLoader.class);
            ctx.refresh();
            assertNotNull(ctx.getBean(KnowledgeBaseLoader.class));
        }
    }

    // ── safety of the vector store on start-up ──────────────────────────────

    private static void startLoader(VectorStore vectorStore) {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getBeanFactory().registerSingleton("vectorStore", vectorStore);
            ctx.register(KnowledgeBaseLoader.class);
            ctx.refresh();
        }
    }

    @Test
    void anUnreachableStoreOrEmbeddingServiceLeavesTheStoredChunksAlone() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenThrow(new RuntimeException("embedding service down"));

        startLoader(vectorStore);

        // The check could not run, so nothing may be deleted and nothing written. The data stays as it was.
        verify(vectorStore, never()).delete(anyString());
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void aChangedFileIsWrittenBeforeAnythingIsPruned() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());   // nothing stored yet

        startLoader(vectorStore);

        InOrder order = inOrder(vectorStore);
        for (int doc = 0; doc < 3; doc++) {
            order.verify(vectorStore).add(anyList());
            order.verify(vectorStore).delete(contains("contentHash !="));
        }
    }

    @Test
    void aFailedWriteDeletesNothing() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        doThrow(new RuntimeException("write failed")).when(vectorStore).add(anyList());

        startLoader(vectorStore);   // must not throw: one failing file cannot stop the app starting

        verify(vectorStore, never()).delete(anyString());
    }

    @Test
    void unchangedFilesAreSkippedEntirely() throws Exception {
        VectorStore vectorStore = mock(VectorStore.class);
        // The store reports every file as already ingested with the current content hash.
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(call -> {
            String filter = String.valueOf(((SearchRequest) call.getArgument(0)).getFilterExpression());
            for (String source : List.of("comp-restrictions.md", "multi-rate-bookings.md", "loyalty_redeem_flow.md")) {
                if (filter.contains(source)) {
                    String text = new ClassPathResource("docs/kb/" + source).getContentAsString(StandardCharsets.UTF_8);
                    return List.of(Document.builder().id("x").text("t")
                            .metadata(Map.of("contentHash", KnowledgeBaseLoader.sha256(text))).build());
                }
            }
            return List.of();
        });

        startLoader(vectorStore);

        verify(vectorStore, never()).add(anyList());
        verify(vectorStore, never()).delete(anyString());
    }

    // ── folder scan and deleted files ───────────────────────────────────────
    @Test
    void everyMarkdownFileInTheKbFolderIsLoaded() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        startLoader(vectorStore);
        // One write per file found in classpath:/docs/kb/, and none for docs outside that folder.
        verify(vectorStore, times(3)).add(anyList());
        verify(vectorStore).delete(contains("source == 'comp-restrictions.md'"));
        verify(vectorStore).delete(contains("source == 'multi-rate-bookings.md'"));
        verify(vectorStore).delete(contains("source == 'loyalty_redeem_flow.md'"));
        verify(vectorStore, never()).delete(contains("playerdata-schema.md' &&"));
    }

    @Test
    void chunksOfAFileRemovedFromTheFolderAreDeleted() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(call -> {
            String filter = String.valueOf(((SearchRequest) call.getArgument(0)).getFilterExpression());
            // The orphan lookup finds a chunk of a file that is no longer shipped.
            return filter.contains("NIN") || filter.contains("nin")
                    ? List.of(Document.builder().id("old").text("t").metadata(Map.of("source", "old-guide.md")).build())
                    : List.of();
        });
        startLoader(vectorStore);
        verify(vectorStore).delete("source nin ['comp-restrictions.md', 'loyalty_redeem_flow.md', 'multi-rate-bookings.md']");
    }

    @Test
    void noOrphanFoundMeansNoDelete() {
        VectorStore vectorStore = mock(VectorStore.class);
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        startLoader(vectorStore);
        verify(vectorStore, never()).delete(contains("nin"));
    }

    @Test
    void componentComesFromTheFileName() {
        org.junit.jupiter.api.Assertions.assertEquals("LOYALTY", KnowledgeBaseLoader.componentFor("loyalty_redeem_flow.md"));
        org.junit.jupiter.api.Assertions.assertEquals("AVAILABILITY", KnowledgeBaseLoader.componentFor("comp-restrictions.md"));
    }
}
