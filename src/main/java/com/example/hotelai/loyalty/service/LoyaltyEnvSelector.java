package com.example.hotelai.loyalty.service;

import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Resolves the loyalty API base URL for the current request.
 *
 * LOCAL only — the CrsLoyaltyQaClient calls the local CRS service at localhost:9091.
 * The selection is held per-request in a ThreadLocal: the controller sets it before
 * the (synchronous) chat call and clears it afterwards, so tool/gateway calls on the
 * same request thread see the right base URL. Any label resolves to the local URL.
 */
@Component
public class LoyaltyEnvSelector {

    private static final Map<String, String> ENV_BASE_URLS = Map.of(
            "LOCAL", "http://localhost:9091");

    private static final String DEFAULT_BASE_URL = "http://localhost:9091";

    private final ThreadLocal<String> currentBaseUrl = new ThreadLocal<>();

    /** Set the base URL for this request from an env label. Unknown/absent → local default. */
    public void set(String envLabel) {
        if (envLabel != null) {
            String base = ENV_BASE_URLS.get(envLabel.trim().toUpperCase());
            if (base != null) {
                currentBaseUrl.set(base);
            }
        }
    }

    public String currentBaseUrl() {
        String base = currentBaseUrl.get();
        return base != null ? base : DEFAULT_BASE_URL;
    }

    public void clear() {
        currentBaseUrl.remove();
    }
}
