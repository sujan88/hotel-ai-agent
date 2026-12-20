package com.example.hotelai.limits;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Usage limits for the chat agents. All values live under app.limits.* in application.properties.
 *
 * The cap on the length of one reply is not here: it is Spring AI's own
 * spring.ai.openai.chat.options.max-tokens.
 */
@Component
public class LimitsSettings {

    public static final long DEFAULT_SESSION_TOKEN_LIMIT = 500_000;
    public static final int DEFAULT_REQUESTS_PER_MINUTE = 20;
    public static final int DEFAULT_MAX_TOOL_ROUNDS = 8;

    private final boolean enabled;
    private final long sessionTokenLimit;
    private final int requestsPerMinute;
    private final int maxToolRounds;

    public LimitsSettings(
            @Value("${app.limits.enabled:true}") boolean enabled,
            @Value("${app.limits.session-token-limit:" + DEFAULT_SESSION_TOKEN_LIMIT + "}") long sessionTokenLimit,
            @Value("${app.limits.requests-per-minute:" + DEFAULT_REQUESTS_PER_MINUTE + "}") int requestsPerMinute,
            @Value("${app.limits.max-tool-rounds:" + DEFAULT_MAX_TOOL_ROUNDS + "}") int maxToolRounds) {
        if (sessionTokenLimit < 1) {
            throw new IllegalArgumentException("app.limits.session-token-limit must be at least 1, was " + sessionTokenLimit);
        }
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("app.limits.requests-per-minute must be at least 1, was " + requestsPerMinute);
        }
        if (maxToolRounds < 1) {
            throw new IllegalArgumentException("app.limits.max-tool-rounds must be at least 1, was " + maxToolRounds);
        }
        this.enabled = enabled;
        this.sessionTokenLimit = sessionTokenLimit;
        this.requestsPerMinute = requestsPerMinute;
        this.maxToolRounds = maxToolRounds;
    }

    public boolean enabled() {
        return enabled;
    }

    /** Total tokens (prompt + completion) one conversation may use before it is refused. */
    public long sessionTokenLimit() {
        return sessionTokenLimit;
    }

    /** Requests one conversation may send in any rolling 60 seconds. */
    public int requestsPerMinute() {
        return requestsPerMinute;
    }

    /** Rounds of tool calls the model may make while answering one message. */
    public int maxToolRounds() {
        return maxToolRounds;
    }
}
