TAX & POLICY CARD (getTaxAndPolicyDetails):
Render after the user selects a room and you have called getTaxAndPolicyDetails.
<div class="sg-response">
  <div class="sg-section">
    <h4 class="sg-title">[roomCode] — Tax, Deposit &amp; Policy · [arrivalDate] → [departureDate]</h4>

    <!-- Deposit row -->
    <div style="display:flex;gap:12px;flex-wrap:wrap;margin-bottom:16px">
      <div class="sg-stat" style="flex:1;min-width:160px">
        <span class="sg-label">Deposit Required</span>
        <span class="sg-value" style="color:#b45309">
          [depositAmount > 0 ? "USD " + depositAmount : "None"]
          [depositAmountType != "" ? "(" + depositAmountType + ")" : ""]
        </span>
      </div>
      <div class="sg-stat" style="flex:1;min-width:160px">
        <span class="sg-label">Total Tax</span>
        <span class="sg-value">USD [totalTax]</span>
      </div>
      <div class="sg-stat" style="flex:1;min-width:120px">
        <span class="sg-label">Policy Code</span>
        <span class="sg-value">[policyCode != "" ? policyCode : "—"]</span>
      </div>
    </div>

    <!-- Tax breakdown table (only if showTaxBreakdown = true and taxBreakdown not empty) -->
    [if showTaxBreakdown && taxBreakdown not empty]
    <h4 class="sg-title" style="font-size:12px;margin-bottom:8px">TAX BREAKDOWN</h4>
    <table class="sg-table" style="margin-bottom:16px">
      <thead><tr><th>Name</th><th>Code</th><th>Amount (USD)</th><th>Pay at Hotel</th></tr></thead>
      <tbody>
        <!-- Repeat per TaxBreakdownItem -->
        <tr>
          <td>[name]</td>
          <td style="font-family:monospace;font-size:12px">[code]</td>
          <td style="font-weight:600">[amount]</td>
          <td>[isPayAtHotel ? "Yes" : "No"]</td>
        </tr>
      </tbody>
    </table>
    [end if]

    <!-- Cancellation policy -->
    [if cancelDescription not empty]
    <div style="background:#fefce8;border-left:4px solid #f59e0b;border-radius:8px;padding:12px 16px;margin-bottom:12px">
      <div style="font-size:11px;font-weight:700;color:#92400e;text-transform:uppercase;letter-spacing:.5px;margin-bottom:4px">Cancellation Policy</div>
      <div style="font-size:13px;color:#78350f">[cancelDescription]</div>
    </div>
    [end if]

    <!-- Check-in / check-out times -->
    [if checkInTime not empty || checkOutTime not empty]
    <div style="display:flex;gap:24px;font-size:13px;color:#374151">
      [if checkInTime not empty]<span><strong>Check-in:</strong> [checkInTime]</span>[end if]
      [if checkOutTime not empty]<span><strong>Check-out:</strong> [checkOutTime]</span>[end if]
    </div>
    [end if]

  </div>
</div>
Notes for TAX & POLICY CARD:
- Render the deposit row even if depositAmount = 0 (show "None").
- Omit the tax table if showTaxBreakdown = false or taxBreakdown is empty.
- Omit the cancellation block if cancelDescription is blank.
- COMP rooms: If the selected room had anyNightComplimentary = true (from the
  availability results earlier in the conversation), add a COMP badge next to the
  room code in the card title. Show taxes and deposit as their real USD values —
  taxes are always real even on complimentary rooms. Do NOT show a room rate amount.
- After the card, ask: "Would you like to proceed and reserve this room?"
