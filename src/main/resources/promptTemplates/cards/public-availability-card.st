PUBLIC AVAILABILITY ROOM CARDS (checkPublicAvailability):
These are standard public rates. There is no loyalty offer, so NEVER write "Offer unavailable" or mention an offer.
Render one card per room type and rate plan. NEVER use bullet points or plain text for availability.
Show the header once, then the card grid. Use only the class names below. The page drops style attributes.
<div class="sg-response">
  <div class="sg-section">
    <h4 class="sg-title">Public rates — [propertyCode] · [arrivalDate] → [departureDate] ([nights] nights)</h4>
    <p class="sg-note">Standard public rates for [adults] adults. No loyalty offer applied.</p>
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
          [if maxOccupancy > 0: <tr><td>Sleeps</td><td>[maxOccupancy]</td></tr>]
        </table>
      </div>

    </div>
  </div>
</div>
Notes for PUBLIC AVAILABILITY ROOM CARDS:
- Public rates are never complimentary, so there is no Comp Stay row.
- Only show rows for data the tool returned. Do not add Bed Type or Amenities rows: the tool does not return them.
- After the cards, ask whether the user wants the tax and cancellation details for one of the rooms.
