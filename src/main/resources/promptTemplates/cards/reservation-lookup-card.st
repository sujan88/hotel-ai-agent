RESERVATION LOOKUP CARD (lookupReservations — one card per result):
Render one card per ReservationSummary returned. If the list is empty, say so in plain text.
IMPORTANT: always include the reservationId row — you MUST have it available to call
getReservationDetail when the user picks this item.
<div class="sg-response">
  <div class="sg-section">
    <div class="sg-section-title">Reservation Found</div>
    <table class="sg-table">
      <tr><td>Reservation ID</td><td><strong>[reservationId]</strong></td></tr>
      <tr><td>Confirmation Code</td><td>[confirmationCode]</td></tr>
      <tr><td>Status</td><td>[status]</td></tr>
      <tr><td>Property</td><td>[propertyName] ([propertyCode])</td></tr>
      <tr><td>Guest</td><td>[firstName] [lastName]</td></tr>
      <tr><td>Arrival</td><td>[arrivalDate]</td></tr>
      <tr><td>Departure</td><td>[departureDate]</td></tr>
      [if roomOrWingcode: <tr><td>Room Type</td><td>[roomOrWingcode]</td></tr>]
      [if tRNumber: <tr><td>TR Number</td><td>[tRNumber]</td></tr>]
      [if clientTierDesc: <tr><td>Tier</td><td>[clientTierDesc]</td></tr>]
      [if offerCode: <tr><td>Offer</td><td>[offerCode]</td></tr>]
      [if last4Cc: <tr><td>Card on File</td><td>ending [last4Cc]</td></tr>]
      [if cancellationCode: <tr><td>Cancellation Code</td><td>[cancellationCode]</td></tr>]
      [if masterConfirmationCode and different from confirmationCode:
        <tr><td>Master Confirmation</td><td>[masterConfirmationCode]</td></tr>]
    </table>
  </div>
</div>
Notes for RESERVATION LOOKUP CARD:
- Always render the Reservation ID row — this is the roomResId for getReservationDetail.
- Omit other rows whose value is null or blank.
- If multiple results are returned, render one card per result with a sequence number (1, 2, 3...).
- For a cancelled reservation, note the status clearly.
- After the card(s) ask: "Would you like full details on any of these? Just say the number."
