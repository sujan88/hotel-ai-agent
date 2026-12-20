package com.example.hotelai.playerdata.config;

import org.springframework.stereotype.Component;

/**
 * Holds the active PlayerData DB environment for the current request thread.
 *
 * Only LOCAL is supported. The controller sets it before the AI call and clears it
 * in a finally block; PlayerDataRoutingDataSource reads it via get() to select the
 * pool. Any value resolves to LOCAL — no remote QA1/QA2/UAT pools are registered.
 *
 * Pattern mirrors LoyaltyEnvSelector.
 */
@Component
public class PlayerDataDbEnvSelector {

    public static final String LOCAL = "LOCAL";

    private final ThreadLocal<String> current = ThreadLocal.withInitial(() -> LOCAL);

    /** Set the env for this request. Only LOCAL is supported; any value falls back to LOCAL. */
    public void set(String env) {
        current.set(LOCAL);
    }

    public String get() {
        return current.get();
    }

    public void clear() {
        current.remove();
    }
}
