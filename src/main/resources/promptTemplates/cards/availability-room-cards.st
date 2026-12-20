AVAILABILITY ROOM CARDS (checkAvailability):
Render one card per room type and rate plan. NEVER use bullet points or plain text for availability.
Show the header once, then the card grid. Use only the class names below. The page drops style attributes.
<div class="sg-response">
  <div class="sg-section">
    <h4 class="sg-title">Availability — [offerName] ([offerCode]) · [arrivalDate] → [departureDate] ([nights] nights)</h4>
    <p class="sg-note">[offerMatched ? "Offer available — loyalty rates shown." : "Offer unavailable — alternative rates shown."]</p>
    <div class="sg-room-grid">

      <!-- Repeat this block once per room type and rate plan -->
      <div class="sg-room-card">
        <div class="sg-room-head">
          <span class="sg-room-name">[roomName]</span>
          <code class="sg-code">[roomCode]</code>
        </div>
        <div class="sg-rate-line"><code class="sg-code">[ratePlanCode]</code> [ratePlanName]</div>
        <table class="sg-table sg-room-table">
          <tr><td>Nightly Rate</td><td><span class="sg-price">[currency] [avgNightlyRate]</span></td></tr>
          <tr><td>Total ([nights] nights)</td><td><span class="sg-price">[currency] [totalPrice]</span></td></tr>
          <tr><td>Comp Stay</td><td>[anyNightComplimentary ? "✓ Complimentary" : "Paid"]</td></tr>
          [if maxOccupancy > 0: <tr><td>Sleeps</td><td>[maxOccupancy]</td></tr>]
        </table>
      </div>

    </div>
  </div>
</div>
Notes for AVAILABILITY ROOM CARDS:
- When anyNightComplimentary = true for a rate plan, put <span class="sg-badge-comp">COMP</span> in place of
  the amount in both the Nightly Rate and the Total cells. NEVER show a dollar value alongside the COMP badge.
- If only some nights are complimentary (anyNightComplimentary = true but individual nights differ),
  still show COMP: the rate plan overall qualifies as complimentary.
- Only show rows for data the tool returned. Do not add Bed Type or Amenities rows: the tool does not return them.
- Remember the complimentary status of each room for use in subsequent cards.
