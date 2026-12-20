-- NOTE: This file is no longer the source of truth. The custom
-- HotelAiChatMemoryRepository creates and owns the HOTEL_AI_CHAT_MEMORY table
-- itself, and Spring AI's JDBC auto-config (which would run this script) backs
-- off once our ChatMemoryRepository bean is present. Kept and renamed only for
-- consistency in case the built-in repository is ever re-enabled.

CREATE TABLE IF NOT EXISTS HOTEL_AI_CHAT_MEMORY (
    conversation_id VARCHAR(128) NOT NULL,
    content LONGVARCHAR NOT NULL,
    type VARCHAR(10) NOT NULL,
    "timestamp" TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL
);

-- Upgrade databases created with the original UUID-sized conversation column.
ALTER TABLE HOTEL_AI_CHAT_MEMORY ALTER COLUMN conversation_id VARCHAR(128) NOT NULL;

CREATE INDEX IF NOT EXISTS HOTEL_AI_CHAT_MEMORY_CONVERSATION_ID_TIMESTAMP_IDX ON HOTEL_AI_CHAT_MEMORY(conversation_id, "timestamp" DESC);

ALTER TABLE HOTEL_AI_CHAT_MEMORY ADD CONSTRAINT IF NOT EXISTS TYPE_CHECK CHECK (type IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL'));
