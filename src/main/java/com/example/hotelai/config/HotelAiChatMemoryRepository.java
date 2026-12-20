package com.example.hotelai.config;

import jakarta.annotation.PostConstruct;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

/**
 * Custom JDBC-backed chat memory repository that stores conversation history in
 * the HOTEL_AI_CHAT_MEMORY table.
 *
 * Why this exists: Spring AI's built-in JdbcChatMemoryRepository hardcodes the
 * table name SPRING_AI_CHAT_MEMORY in its SQL, so the table cannot be renamed by
 * editing the schema alone. Providing our own ChatMemoryRepository bean makes
 * Spring AI's JDBC auto-configuration back off (it is @ConditionalOnMissingBean
 * on ChatMemoryRepository), and the framework's MessageWindowChatMemory will use
 * this implementation instead.
 *
 * Note: TOOL-type messages (rare in stored history) are read back as plain
 * assistant text — a small fidelity tradeoff that keeps reconstruction simple.
 */
@Repository
public class HotelAiChatMemoryRepository implements ChatMemoryRepository {

    static final String TABLE = "HOTEL_AI_CHAT_MEMORY";

    private final JdbcTemplate jdbcTemplate;

    public HotelAiChatMemoryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** Create the table ourselves so we don't depend on Spring AI's schema initializer. */
    @PostConstruct
    public void initSchema() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS HOTEL_AI_CHAT_MEMORY (
                    conversation_id VARCHAR(128) NOT NULL,
                    content LONGVARCHAR NOT NULL,
                    type VARCHAR(10) NOT NULL,
                    "timestamp" TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
                )""");
        // CREATE IF NOT EXISTS does not widen existing databases. Scoped booking/chat
        // identities are 64-character SHA-256 hashes, while older schemas allowed 36.
        jdbcTemplate.execute("""
                ALTER TABLE HOTEL_AI_CHAT_MEMORY
                    ALTER COLUMN conversation_id VARCHAR(128) NOT NULL""");
        jdbcTemplate.execute("""
                CREATE INDEX IF NOT EXISTS HOTEL_AI_CHAT_MEMORY_CONV_TS_IDX
                    ON HOTEL_AI_CHAT_MEMORY(conversation_id, "timestamp" DESC)""");
        jdbcTemplate.execute("""
                ALTER TABLE HOTEL_AI_CHAT_MEMORY ADD CONSTRAINT IF NOT EXISTS TYPE_CHECK
                    CHECK (type IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL'))""");
    }

    @Override
    public List<String> findConversationIds() {
        return jdbcTemplate.queryForList(
                "SELECT DISTINCT conversation_id FROM " + TABLE, String.class);
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        return jdbcTemplate.query(
                "SELECT content, type FROM " + TABLE
                        + " WHERE conversation_id = ? ORDER BY \"timestamp\"",
                (rs, rowNum) -> toMessage(rs.getString("type"), rs.getString("content")),
                conversationId);
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        // Replace the whole conversation, matching Spring AI's repository semantics.
        deleteByConversationId(conversationId);
        if (messages == null || messages.isEmpty()) {
            return;
        }
        long base = System.currentTimeMillis();
        List<Object[]> batch = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            Message m = messages.get(i);
            // Explicit, strictly increasing timestamps preserve message order on read.
            batch.add(new Object[]{
                    conversationId,
                    m.getText(),
                    m.getMessageType().name(),
                    new Timestamp(base + i)
            });
        }
        jdbcTemplate.batchUpdate(
                "INSERT INTO " + TABLE + " (conversation_id, content, type, \"timestamp\") VALUES (?, ?, ?, ?)",
                batch);
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        jdbcTemplate.update("DELETE FROM " + TABLE + " WHERE conversation_id = ?", conversationId);
    }

    private Message toMessage(String type, String content) {
        MessageType messageType = MessageType.valueOf(type);
        return switch (messageType) {
            case USER -> new UserMessage(content);
            case SYSTEM -> new SystemMessage(content);
            // ASSISTANT and TOOL both reconstruct as assistant text (see class note).
            default -> new AssistantMessage(content);
        };
    }
}
