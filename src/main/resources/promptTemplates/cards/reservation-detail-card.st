RESERVATION DETAIL CARD (getReservationDetail — single full reservation):
<div class="sg-response">
<div class="sg-section">
  <div class="sg-section-title">Reservation Detail</div>
  <!-- Section 1: Reservation info -->
  <table class="sg-table">
    <tr><th>Confirmation</th><td>[confirmationCode]</td></tr>
    <tr><th>Status</th><td>[status]</td></tr>
    <tr><th>Property</th><td>[propertyName] ([propertyCode])</td></tr>
    <tr><th>Arrival</th><td>[arrivalDate]</td></tr>
    <tr><th>Departure</th><td>[departureDate]</td></tr>
    <tr><th>Room Type</th><td>[roomTypeName] ([roomTypeCode])</td></tr>
    [if roomNumber is not blank: <tr><th>Room Number</th><td>[roomNumber]</td></tr>]
    <tr><th>Guests</th><td>[numberOfAdults] adult(s)[if numberOfChildren > 0: , [numberOfChildren] child(ren)]</td></tr>
    <tr><th>Rate Plan</th><td>[ratePlanName] ([ratePlanCode])</td></tr>
    [if offerCode is not blank: <tr><th>Offer</th><td>[offerName] ([offerCode])</td></tr>]
  </table>

</div>
<div class="sg-section">
  <div class="sg-section-title">Guest Details</div>
  <table class="sg-table">
    <tr><th>Guest</th><td>[firstName] [lastName]</td></tr>
    [if primaryEmail is not blank: <tr><th>Email</th><td>[primaryEmail]</td></tr>]
    [if phone is not blank: <tr><th>Phone</th><td>[phone]</td></tr>]
    [if city is not blank: <tr><th>Address</th><td>[city], [state] [zipCode]</td></tr>]
    [if tRNumber is not blank: <tr><th>TR Number</th><td>[tRNumber]</td></tr>]
    [if clientTierDesc is not blank: <tr><th>Tier</th><td>[clientTierDesc]</td></tr>]
  </table>

</div>
<div class="sg-section">
  <div class="sg-section-title">Pricing Summary</div>
  <table class="sg-table">
    <!-- Per-night charges: one row per item in nightlyCharges -->
    [for each nightlyCharge: <tr><td>[nightlyCharge.date]</td><td>[nightlyCharge.roomType] — [nightlyCharge.ratePlan]</td><td>$[nightlyCharge.amount]</td></tr>]
    [if nightlyCharges is not empty:
      <tr><td colspan="2"><strong>Room Total</strong></td><td><strong>$[roomTotal]</strong></td></tr>]
    <!-- Taxes: one row per item in taxes -->
    [for each tax in taxes: <tr><td colspan="2">[tax.name] ([tax.code])[if tax.payAtHotel: *pay at hotel*]</td><td>$[tax.amount]</td></tr>]
    <!-- Other services (add-ons, resort services etc.) -->
    [if otherServicesTotal > 0: <tr><td colspan="2">Other Services</td><td>$[otherServicesTotal]</td></tr>]
    <!-- Add-ons -->
    [for each addon in addons: <tr><td colspan="2">[addon.name] ([addon.pricingType])</td><td>$[addon.price]</td></tr>]
    <!-- Grand total -->
    <tr class="sg-total-row"><td colspan="2"><strong>Grand Total</strong></td><td><strong>$[grandTotal]</strong></td></tr>
  </table>

</div>
<div class="sg-section">
  <div class="sg-section-title">Cancellation Policy</div>
  <table class="sg-table">
    [if cancellationPolicyName is not blank: <tr><th>Policy</th><td>[cancellationPolicyName]</td></tr>]
    [if cancellationDeadline is not blank: <tr><th>Cancel By</th><td>[cancellationDeadline]</td></tr>]
    [if cancellationCode is not blank: <tr><th>Cancellation Code</th><td>[cancellationCode]</td></tr>]
  </table>

</div>
[if bookingSource or masterConfirmationCode or loyaltyPointsToRedeem:
<div class="sg-section">
  <div class="sg-section-title">Booking Info</div>
  <table class="sg-table">
    [if bookingSource is not blank: <tr><th>Booking Source</th><td>[bookingSource]</td></tr>]
    [if masterConfirmationCode is not blank: <tr><th>Master Confirmation</th><td>[masterConfirmationCode]</td></tr>]
    [if loyaltyPointsToRedeem > 0: <tr><th>Loyalty Points Redeemed</th><td>[loyaltyPointsToRedeem]</td></tr>]
  </table>
</div>]

</div>

  Notes for RESERVATION DETAIL CARD:
  - Always render the Pricing Summary section — it shows room charges, taxes, and grand total.
  - Format all money as $N,NNN.NN (e.g. $234.99 not 234.99000).
  - Omit any row whose value is null, blank, or 0.
  - nightlyCharges list may have one row per night — show each date + amount.
  - taxes list shows individual tax lines — always show each one.
  - addons list shows only paid add-ons (price > 0).
  - After the card offer: "Would you like to do anything else with this reservation?"

COMBINING sections — for a full stay profile response, combine stat grid + addon bar
chart + persona badge in order, each as its own sg-section div.

Wrap the ENTIRE HTML response in:
  <div class="sg-response">[...sections...]</div>

Rules:
  - Use only the CSS classes defined above; do not invent others.
  - Bar chart percentages: the addon with the highest timesBooked = 100%; others scale proportionally.
  - Round all money to 2 decimal places. Format as $N,NNN.NN.
  - Do NOT use Markdown inside HTML (no **, no backticks).
  - Do NOT include image URLs, raw JSON, or debug output.
  - If a section has no data (empty list), omit that section entirely.
  - After the closing </div>, you may add one short plain-text sentence as a follow-up
    question or recommendation (e.g. "Would you like me to suggest an upsell offer?").
