package com.example.hotelai.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * Collects what the tools returned during one chat turn, so the output guardrail can check the reply
 * against it. The controller creates one per message and puts it in the toolContext (where
 * AuditedToolCallback adds results) and in the advisor params (where the output guardrail reads it).
 * Bounded, so a very large result cannot grow memory.
 */
public final class ToolResultCollector {

    public static final String KEY = "toolResults";

    private static final int MAX_RESULTS = 64;
    private static final int MAX_CHARS_PER_RESULT = 20_000;

    private final List<String> results = new ArrayList<>();

    public synchronized void add(String result) {
        if (result == null || results.size() >= MAX_RESULTS) {
            return;
        }
        results.add(result.length() <= MAX_CHARS_PER_RESULT ? result : result.substring(0, MAX_CHARS_PER_RESULT));
    }

    public synchronized String text() {
        return String.join("\n", results);
    }

    public synchronized boolean isEmpty() {
        return results.isEmpty();
    }
}
