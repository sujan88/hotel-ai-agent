package com.example.hotelai.config;

import com.example.hotelai.loyalty.service.BookingRequestIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HotelAiChatMemoryRepositoryTest {
    private JdbcTemplate database() {
        return new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
    }

    private String scopedConversationId() {
        var request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "agent-A");
        return new BookingRequestIdentity(false).scope(request, "conversation-1", "QA1", "HOTEL");
    }

    @Test
    void freshSchemaStoresServerScopedConversationId() {
        var repository = new HotelAiChatMemoryRepository(database());
        repository.initSchema();
        String id = scopedConversationId();
        repository.saveAll(id, List.of(new UserMessage("Find a room")));
        assertEquals("Find a room", repository.findByConversationId(id).get(0).getText());
    }

    @Test
    void startupMigratesExistingSchemaWithoutLosingHistory() {
        var jdbc = database();
        jdbc.execute("""
                CREATE TABLE HOTEL_AI_CHAT_MEMORY (
                    conversation_id VARCHAR(36) NOT NULL,
                    content LONGVARCHAR NOT NULL,
                    type VARCHAR(10) NOT NULL,
                    "timestamp" TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
                )""");
        var repository = new HotelAiChatMemoryRepository(jdbc);
        String oldId = UUID.randomUUID().toString();
        repository.saveAll(oldId, List.of(new UserMessage("Existing history")));

        repository.initSchema();
        repository.initSchema(); // A subsequent application restart must remain safe.
        String newId = scopedConversationId();
        repository.saveAll(newId, List.of(new UserMessage("New scoped conversation")));

        assertEquals("Existing history", repository.findByConversationId(oldId).get(0).getText());
        assertEquals("New scoped conversation", repository.findByConversationId(newId).get(0).getText());
        assertEquals(2, repository.findConversationIds().size());
    }
}
