package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.PlayerInfo;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds the resolved loyalty identity for a conversation: the playerTokenId
 * returned by getPlayerInfo AND the actual accountId it resolved to.
 *
 * Keyed by the conversation/caller id. The accountId matters because the caller
 * label (e.g. "guest" when the user searched by name) is NOT the account number —
 * once getPlayerInfo resolves a real accountId, every downstream call must use that
 * accountId, not the original label.
 *
 * Process-wide singleton standing in for a real HTTP session.
 */
@Component
public class LoyaltyTokenSession {

    /** Resolved identity for a conversation. */
    public record Entry(String accountId, String playerTokenId) {
    }

    private final Map<String, Entry> byCaller = new ConcurrentHashMap<>();
    /** Account ids from the most recent searchPlayers, per conversation. */
    private final Map<String, java.util.List<String>> lastSearchByCaller = new ConcurrentHashMap<>();
    /** Player email addresses, keyed by callerId — persists across booking sessions. */
    private final Map<String, String> emailByCaller = new ConcurrentHashMap<>();
    /** Full player profile keyed by callerId — used to pre-populate reservation guest info. */
    private final Map<String, PlayerInfo> playerInfoByCaller = new ConcurrentHashMap<>();

    public Entry get(String callerId) {
        return callerId == null ? null : byCaller.get(callerId);
    }

    public void putSearchResults(String callerId, java.util.List<String> accountIds) {
        if (callerId != null && accountIds != null) {
            lastSearchByCaller.put(callerId, java.util.List.copyOf(accountIds));
        }
    }

    /** The single matched accountId from the last search, or null if zero/many. */
    public String getSingleSearchAccountId(String callerId) {
        java.util.List<String> ids = callerId == null ? null : lastSearchByCaller.get(callerId);
        return (ids != null && ids.size() == 1) ? ids.get(0) : null;
    }

    public String getToken(String callerId) {
        Entry e = get(callerId);
        return e == null ? null : e.playerTokenId();
    }

    public String getAccountId(String callerId) {
        Entry e = get(callerId);
        return e == null ? null : e.accountId();
    }

    public void put(String callerId, String accountId, String playerTokenId) {
        if (callerId != null && playerTokenId != null && !playerTokenId.isBlank()) {
            byCaller.put(callerId, new Entry(accountId, playerTokenId));
        }
    }

    public void putEmail(String callerId, String email) {
        if (callerId != null && email != null && !email.isBlank()) {
            emailByCaller.put(callerId, email);
        }
    }

    public String getEmail(String callerId) {
        return callerId == null ? null : emailByCaller.get(callerId);
    }

    public void putPlayerInfo(String callerId, PlayerInfo info) {
        if (callerId != null && info != null) {
            playerInfoByCaller.put(callerId, info);
        }
    }

    public PlayerInfo getPlayerInfo(String callerId) {
        return callerId == null ? null : playerInfoByCaller.get(callerId);
    }

    /**
     * Clears only the token/accountId entry (keeps email and profile).
     * Used internally when a session token expires and needs a re-login.
     */
    public void clear(String callerId) {
        if (callerId != null) {
            byCaller.remove(callerId);
        }
    }

    /**
     * Clears ALL state for a callerId across every map.
     * Call when the same callerId switches to a different player — ensures the old
     * player's token, email, profile, and search results are fully replaced.
     */
    public void clearAll(String callerId) {
        if (callerId != null) {
            byCaller.remove(callerId);
            emailByCaller.remove(callerId);
            playerInfoByCaller.remove(callerId);
            lastSearchByCaller.remove(callerId);
        }
    }
}
