package com.example.hotelai.mcp;

import com.example.hotelai.tools.ToolGuard;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the MCP-facing loyalty tools with Spring AI's MCP server.
 *
 * The MethodToolCallbackProvider scans McpLoyaltyTools for @Tool-annotated methods
 * and publishes each one as an MCP tool. Any MCP client (Cowork, Claude Desktop,
 * another Spring AI app) connecting to /sse will see:
 *
 *   mcp_searchPlayers            — search loyalty player by name / email / DOB
 *   mcp_getPlayerProfile         — load full profile + establish session token
 *   mcp_listOffers               — list player's available loyalty offers
 *   mcp_checkAvailability        — check room availability for an offer
 *   mcp_getPlayerPreferences     — room/dining preferences from PlayerData DB
 *   mcp_getRecentReservations    — recent stays from PlayerData DB
 *   mcp_buildPlayerFullAnalysis  — full player intelligence report
 *   mcp_checkCompEligibility     — comp night eligibility check
 *
 * All tools are read-only. Booking mutations require an authenticated HTTP
 * session and are intentionally excluded from the MCP surface.
 */
@Configuration
public class McpServerConfig {

    @Bean
    public ToolCallbackProvider mcpLoyaltyToolCallbackProvider(McpLoyaltyTools mcpLoyaltyTools, ToolGuard toolGuard) {
        // Same risk check, audit rows and timings as the chat tools.
        return ToolCallbackProvider.from(toolGuard.wrap(mcpLoyaltyTools));
    }
}
