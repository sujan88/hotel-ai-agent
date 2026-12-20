/**
 * Domain models for the Loyalty Concierge module.
 *
 * <h3>ToolOutcome Migration Guide</h3>
 * <p>
 * {@link com.example.hotelai.loyalty.model.ToolOutcome} is the standard envelope
 * for tool responses going forward. When adding new tools or refactoring existing
 * ones, return {@code ToolOutcome<T>} instead of raw domain objects or null.
 *
 * <h4>Before (inconsistent):</h4>
 * <pre>{@code
 * @Tool(name = "getPlayerProfile", ...)
 * public PlayerInfo findPlayer(...) {
 *     PlayerInfo info = gateway.getPlayerInfo(...).orElse(null);
 *     // LLM sees literal "null" on failure — bad
 *     return info;
 * }
 * }</pre>
 *
 * <h4>After (structured):</h4>
 * <pre>{@code
 * @Tool(name = "getPlayerProfile", ...)
 * public ToolOutcome<PlayerInfo> findPlayer(...) {
 *     PlayerInfo info = gateway.getPlayerInfo(...).orElse(null);
 *     if (info == null) {
 *         return ToolOutcome.fail(ToolOutcome.PLAYER_NOT_FOUND,
 *             "No player found for account " + acct + ". Check the account ID.");
 *     }
 *     session.put(callerId, info.accountId(), info.playerTokenId());
 *     return ToolOutcome.ok(info);
 * }
 * }</pre>
 *
 * <h4>Migration priority:</h4>
 * <ol>
 *   <li>findPlayer — currently returns null on miss</li>
 *   <li>checkAvailability — has retry logic and multiple failure modes</li>
 *   <li>createReservation — already partially structured (NewReservationResult.failure)</li>
 *   <li>listOffers / checkEligibility — simpler, lower priority</li>
 * </ol>
 *
 * <p>
 * The LLM's system prompt should mention the ToolOutcome shape once adopted:
 * "All tools return {success, data, errorCode, message}. Branch on success first."
 * </p>
 */
package com.example.hotelai.loyalty.model;
