package com.example.hotelai.config;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Explicit ChatMemory bean configuration with a sliding window.
 *
 * Without this, Spring AI auto-configures MessageWindowChatMemory with an unlimited
 * or very high default message count. Long conversations bloat the context window,
 * increasing cost and degrading response quality as the LLM struggles to attend to
 * hundreds of turns.
 *
 * The window keeps the most recent N messages (user + assistant pairs). Older messages
 * are dropped from the context sent to the LLM, though they remain persisted in H2
 * (HotelAiChatMemoryRepository stores everything — the window is an LLM-facing trim).
 *
 * Tune via: app.chat.memory.max-messages (default 40 ≈ 20 user/assistant turn pairs)
 */
@Configuration
public class ChatMemoryConfig {

    @Bean
    public ChatMemory chatMemory(HotelAiChatMemoryRepository repository,
                                 @Value("${app.chat.memory.max-messages:20}") int maxMessages) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(maxMessages)
                .build();
    }
}
