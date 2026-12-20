package com.example.hotelai.rag;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The advisor the chat uses, in both modes. The important case is hybrid with nothing retrieved:
 * Spring AI's default would rewrite the user's message into "you cannot answer", which would break
 * every booking and tool turn of this chat client. The factory must pass the message through.
 */
class RagAdvisorFactoryTest {

    private VectorStore vectorStore;
    private Bm25Index keywordIndex;
    private final RagSearchSettings search = new RagSearchSettings(3, 0.55);

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        keywordIndex = new Bm25Index();
    }

    private Advisor advisor(boolean hybrid) {
        return RagAdvisorFactory.create(vectorStore, search, new RagHybridSettings(hybrid, 20, 60, 0.6), keywordIndex);
    }

    private static ChatClientRequest request(String userText) {
        return ChatClientRequest.builder().prompt(new Prompt(new UserMessage(userText))).build();
    }

    @Test
    void vectorOnlyModeUsesTheStandardQuestionAnswerAdvisor() {
        assertInstanceOf(QuestionAnswerAdvisor.class, advisor(false));
    }

    @Test
    void hybridModeUsesRetrievalAugmentationAndKeepsTheSameOrderAndStreaming() {
        Advisor hybrid = advisor(true);
        assertInstanceOf(RetrievalAugmentationAdvisor.class, hybrid);
        assertInstanceOf(BaseAdvisor.class, hybrid, "BaseAdvisor covers both call and stream, unlike the call-only custom advisors");
        assertEquals(advisor(false).getOrder(), hybrid.getOrder(), "it must sit in the same place in the advisor chain");
    }

    @Test
    void hybridModePassesTheUserMessageThroughUnchangedWhenNothingIsRetrieved() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());   // vector finds nothing
        // The keyword index is empty too. This is a booking turn: "Book me a room for Friday".

        ChatClientRequest result = ((BaseAdvisor) advisor(true)).before(request("Book me a room for Friday"), null);

        assertEquals("Book me a room for Friday", result.prompt().getUserMessage().getText());
    }

    @Test
    void hybridModeAddsTheRetrievedContextAndExposesItToTheController() {
        Document chunk = Document.builder().id("c1").text("Comp restrictions limit comp nights per month.")
                .metadata("source", "comp-restrictions.md").score(0.8).build();
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(chunk));

        ChatClientRequest result = ((BaseAdvisor) advisor(true)).before(request("How many comp nights per month?"), null);

        String prompt = result.prompt().getUserMessage().getText();
        assertTrue(prompt.contains("Comp restrictions limit comp nights per month."), "the chunk text is in the prompt");
        assertTrue(prompt.contains("How many comp nights per month?"), "the original question is kept");
        List<Document> exposed = RagAdvisorFactory.retrievedDocuments(result.context());
        assertEquals(List.of("c1"), exposed.stream().map(Document::getId).toList());
    }

    @Test
    void retrievedDocumentsReadsEitherAdvisorsContextKey() {
        Document d = Document.builder().id("x").text("t").build();
        assertEquals(1, RagAdvisorFactory.retrievedDocuments(Map.of(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS, List.of(d))).size());
        assertEquals(1, RagAdvisorFactory.retrievedDocuments(Map.of(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, List.of(d))).size());
        assertTrue(RagAdvisorFactory.retrievedDocuments(Map.of()).isEmpty());
        assertTrue(RagAdvisorFactory.retrievedDocuments(Map.of("qa_retrieved_documents", "not a list")).isEmpty());
    }
}
