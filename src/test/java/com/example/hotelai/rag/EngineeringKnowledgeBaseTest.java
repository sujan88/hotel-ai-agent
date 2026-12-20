package com.example.hotelai.rag;

import com.example.hotelai.rag.engineering.EngineeringKnowledgeBase;
import com.example.hotelai.rag.load.KnowledgeBaseLoader;
import com.example.hotelai.rag.rerank.RagRerankSettings;
import com.example.hotelai.rag.tool.EngineeringDocsTool;
import com.example.hotelai.rag.tool.KnowledgeBaseTool.KnowledgeBaseResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import reactor.core.publisher.Flux;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** The engineering knowledge base: its own folder, its own tool, and the shared sources event. */
class EngineeringKnowledgeBaseTest {

    private static Set<String> filesIn(String pattern) throws Exception {
        return Arrays.stream(new PathMatchingResourcePatternResolver().getResources(pattern))
                .map(r -> r.getFilename()).collect(Collectors.toSet());
    }

    @Test
    void engineeringAndPolicyFoldersHoldDifferentFiles() throws Exception {
        Set<String> policy = filesIn("classpath*:/docs/kb/*.md");
        Set<String> engineering = filesIn("classpath*:/docs/engineering/*.md");
        assertFalse(policy.isEmpty());
        assertFalse(engineering.isEmpty());
        assertTrue(engineering.contains("playerdata-schema.md"));
        assertTrue(policy.stream().noneMatch(engineering::contains), "a file is in both knowledge bases: " + policy);
    }

    @Test
    void engineeringLoaderWritesItsOwnFolderWithComponentEngineering() throws Exception {
        VectorStore store = mock(VectorStore.class);
        when(store.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        Bm25Index index = new Bm25Index();

        new KnowledgeBaseLoader(store, index, "classpath*:/docs/engineering/*.md", false, "ENGINEERING", "test").load();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> written = ArgumentCaptor.forClass(List.class);
        verify(store, times(filesIn("classpath*:/docs/engineering/*.md").size())).add(written.capture());
        List<Document> chunks = written.getAllValues().stream().flatMap(List::stream).toList();
        assertTrue(chunks.stream().allMatch(d -> "ENGINEERING".equals(d.getMetadata().get("component"))));
        assertTrue(chunks.stream().noneMatch(d -> "comp-restrictions.md".equals(d.getMetadata().get("source"))));
        assertEquals(chunks.size(), index.size());
    }

    @Test
    void toolReturnsChunksRecordsSourcesAndHasItsOwnNoMatchMessage() {
        DocumentRetriever retriever = mock(DocumentRetriever.class);
        when(retriever.retrieve(any())).thenReturn(List.of(
                Document.builder().id("1").text("comp_nights table").metadata(Map.of("source", "playerdata-schema.md")).build()));
        RagSourceCollector sources = new RagSourceCollector();

        KnowledgeBaseResult hit = new EngineeringDocsTool(retriever)
                .searchEngineeringDocs("which table holds comp nights", new ToolContext(Map.of(RagSourceCollector.CONTEXT_KEY, sources)));
        assertTrue(hit.found());
        assertEquals("playerdata-schema.md", hit.chunks().get(0).source());
        assertEquals(1, sources.documents().size());

        when(retriever.retrieve(any())).thenReturn(List.of());
        KnowledgeBaseResult miss = new EngineeringDocsTool(retriever).searchEngineeringDocs("weather", new ToolContext(Map.of()));
        assertFalse(miss.found());
        assertTrue(miss.message().contains("engineering documents"));
    }

    @Test
    void sourcesEventIsSentOnlyWhenSomethingWasRetrieved() {
        assertEquals(0, RagSourcesEvent.after(new RagSourceCollector()).count().block());

        RagSourceCollector collector = new RagSourceCollector();
        collector.addAll(List.of(Document.builder().id("1").text("a  b\n c")
                .metadata(Map.of("source", "x.md", "rerankScore", 0.876, "denseScore", 0.61, "retrievedBy", "vector+bm25")).build()));
        Flux<Object> event = RagSourcesEvent.after(collector);
        RagSourcesEvent.SourcesEvent body = (RagSourcesEvent.SourcesEvent) event.blockFirst();
        RagSourcesEvent.Source s = body.sources().get(0);
        assertEquals("x.md", s.source());
        assertEquals(0.88, s.score());           // the rerank score wins over the vector score
        assertEquals("a b c", s.snippet());
        assertEquals("vector+bm25", s.retrievedBy());
    }

    @Test
    void withoutQdrantTheEngineeringKnowledgeBaseIsOffAndTheAppStillStarts() {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(RagSearchSettings.class, RagHybridSettings.class, RagRerankSettings.class, EngineeringKnowledgeBase.class);
            ctx.refresh();
            assertTrue(ctx.getBean(EngineeringKnowledgeBase.class).tool().isEmpty());
        }
    }
}
