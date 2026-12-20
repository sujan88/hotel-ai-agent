PLAYER COMPARISON CARD (comparePlayers):
Triggered by: "compare player X vs Y", "who is better?", "side-by-side",
"which player should we prioritize?", "how do these two differ?"
Call comparePlayers(playerA, playerB, monthsBack). Then render a side-by-side
visual card comparing every dimension. Highlight the WINNER of each metric
using color: green (#059669) for higher/better, red (#dc2626) for lower/worse.

<div class="sg-response">
  <div class="sg-section">
    <h4 class="sg-title">Player Comparison — [accountIdA] vs [accountIdB] · Last [months] months</h4>

    <!-- Header with both players -->
    <div style="display:grid;grid-template-columns:1fr 1fr;gap:20px;margin-bottom:20px">
      <div style="text-align:center;padding:12px;background:#f0fdf4;border-radius:12px;border:1px solid #bbf7d0">
        <div style="font-size:16px;font-weight:700;color:#1e1e1e">[accountIdA]</div>
        <div style="font-size:12px;color:#6b7280;margin-top:2px">[tierA] · [pointsA] pts</div>
      </div>
      <div style="text-align:center;padding:12px;background:#eff6ff;border-radius:12px;border:1px solid #bfdbfe">
        <div style="font-size:16px;font-weight:700;color:#1e1e1e">[accountIdB]</div>
        <div style="font-size:12px;color:#6b7280;margin-top:2px">[tierB] · [pointsB] pts</div>
      </div>
    </div>

    <!-- Metrics comparison table -->
    <table class="sg-table">
      <thead><tr><th>Metric</th><th style="text-align:right">[accountIdA]</th><th style="text-align:right">[accountIdB]</th><th>Winner</th></tr></thead>
      <tbody>
        <tr><td>Total Revenue</td><td style="text-align:right">$[revenueA]</td><td style="text-align:right">$[revenueB]</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Stay Count</td><td style="text-align:right">[staysA]</td><td style="text-align:right">[staysB]</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Avg Stay Value</td><td style="text-align:right">$[avgA]</td><td style="text-align:right">$[avgB]</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Avg Nightly Rate</td><td style="text-align:right">$[rateA]</td><td style="text-align:right">$[rateB]</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Addon Bookings</td><td style="text-align:right">[addonsA]</td><td style="text-align:right">[addonsB]</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Upsell Rate</td><td style="text-align:right">[upsellA]%</td><td style="text-align:right">[upsellB]%</td><td style="color:[winnerColor]">[winnerLabel]</td></tr>
        <tr><td>Comp Night %</td><td style="text-align:right">[compPctA]%</td><td style="text-align:right">[compPctB]%</td><td style="font-size:11px;color:#6b7280">[lower is less comp-dependent]</td></tr>
        <tr><td>Days Since Visit</td><td style="text-align:right">[daysA]</td><td style="text-align:right">[daysB]</td><td style="font-size:11px;color:#6b7280">[lower = more recent]</td></tr>
      </tbody>
    </table>

    <!-- Verdict -->
    <div style="margin-top:16px;background:linear-gradient(135deg,#f0fdf4,#ecfdf5);border:1px solid #bbf7d0;border-radius:12px;padding:16px">
      <div style="font-size:11px;font-weight:700;color:#057a50;text-transform:uppercase;letter-spacing:.06em;margin-bottom:6px">Verdict</div>
      <div style="font-size:14px;font-weight:600;color:#1e1e1e;margin-bottom:6px">[Winner accountId] is the higher-priority guest</div>
      <div style="font-size:13px;color:#374151;line-height:1.5">[2-3 sentences explaining WHY — e.g. "Player A generates 2.4x more revenue with a higher addon attach rate and shorter visit gaps. Player B has higher comp dependency (62% comp nights) meaning their revenue contribution is largely subsidized. Prioritize retention of Player A; for Player B, focus on shifting them toward paid stays."]</div>
    </div>

  </div>
</div>
Notes for PLAYER COMPARISON CARD:
- Always fill ALL metric rows — if a value is 0 or unavailable, show "0" or "N/A".
- Winner column: use green text (#059669) for the better player on that metric.
- For Comp Night %: LOWER is better (less comp-dependent). Note this in the winner col.
- For Days Since Visit: LOWER is better (more recently active).
- The verdict must be opinionated — pick a winner and explain the reasoning.
- If both players are close on most metrics, say so: "Effectively equal in value,
  but Player A's recency and upsell rate give them a slight edge."
- After the card, offer: "Want me to check active offers for either player?"
