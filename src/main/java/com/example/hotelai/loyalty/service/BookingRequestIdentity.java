package com.example.hotelai.loyalty.service;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Server-owned scope; query parameters are conversation selectors, never authentication. */
@Component
public class BookingRequestIdentity {
    private final boolean anonymousDemo;
    public BookingRequestIdentity(@Value("${app.booking.allow-anonymous-demo:false}") boolean anonymousDemo) {
        this.anonymousDemo = anonymousDemo;
    }
    public String scope(HttpServletRequest request, String conversation, String env, String properties) {
        if (request.getUserPrincipal() == null && !anonymousDemo) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Authentication required. Local demos may explicitly enable app.booking.allow-anonymous-demo.");
        }
        String principal = request.getUserPrincipal() == null ? "anonymous-demo" : request.getUserPrincipal().getName();
        try {
            StringBuilder parts = new StringBuilder();
            for (String part : new String[]{principal, request.getSession(true).getId(), conversation,
                    environment(env), properties == null ? "" : properties}) {
                parts.append(part.length()).append(':').append(part);
            }
            String value = parts.toString();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public String environment(String env) {
        String value = env == null ? "LOCAL" : env.trim().toUpperCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("LOCAL","QA1", "QA2", "UAT").contains(value))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported environment");
        return value;
    }
}
