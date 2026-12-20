# Multi-Rate Plan Combination Availability — Knowledge Base

## What Is Multi-Rate Booking?

A multi-rate booking (also called a multi-rate plan combination stay) is a reservation where **different rate plans are applied to different nights of the same stay**. This arises when a single rate plan is only partially available across the requested dates — for example, a loyalty offer that covers 2 of 3 nights. Rather than showing no availability, the system combines the offer rate for the eligible nights with a fallback rate (such as BAR) for the remaining nights, resulting in a bookable multi-rate stay.

Multi-rate bookings allow guests to take advantage of a partially-available offer instead of losing it entirely.

---

## Which Channels Support Multi-Rate Booking?

| Channel | Multi-Rate Support |
|---|---|
| CRS Booking Engine (BE) | Fully supported (original implementation) |
| CRS Call Center (CC) | Supported — extended as part of this feature |
| PolyAI Agent | Supported — extended as part of this feature |

Multi-rate combinations are created **only** when the availability request has `IncludeAvailableRoomsOnly = true`.
- For **CRS Call Center**: this flag is set by the caller.
- For **PolyAI**: this flag is always `true` — it is enforced at the API gateway level.

---

## When Is a Multi-Rate Combination Created?

A multi-rate combination is generated when a rate plan is **partially available** across the stay dates. This can happen in two cases:

1. **Restriction failures on some nights**: a rate plan passes all checks for some dates but fails (e.g. due to day-level or stay-level restrictions like min/max LOS, blackout dates) on others. The qualifying nights use the offer rate; the non-qualifying nights use a support rate (segment BAR or public BAR).

2. **Partial loyalty offer availability**: when the offer is supplied by an external loyalty API and only covers some nights of the stay. The remaining nights are filled with support rate plans to complete the stay.

---

## How Multi-Rate Combinations Are Built

### Rate combination logic

For each night in the stay, the system selects the best applicable rate:
- Nights where the requested rate plan qualifies → use that rate plan's rate.
- Nights where the rate plan does not qualify → use a **support rate** (control segment BAR or public BAR).

The resulting `nightlyRates` array contains one entry per night, where each entry specifies:
- `effectiveDate` — the date this rate applies
- `nightlyRate` — the price for that night
- `rateCode` — the rate plan code **actually applied** for that night (may differ from the parent rate plan code for multi-rate nights)
- `isMultiRatePlan` — boolean flag indicating this night uses a different rate plan from the others

### Multi-rate combination algorithm (illustrative)

For a 4-night stay where offer A is partially available:

| Night | Rate Applied |
|---|---|
| Night 1 | Offer A |
| Night 2 | Comp C1 |
| Night 3 | Segment BAR |
| Night 4 | Segment BAR |

Other valid combinations that may be produced:
- Offer A, Offer A, Comp C1, Segment BAR
- Offer A, Offer A1, Offer A1, Segment BAR

The system generates these combinations in the availability service and returns them as fully priced rate plan objects.

---

## Availability API Response — Multi-Rate Fields

The availability API response (`/demo/availability.json`) includes a `hasMultiRatePlans` boolean on each `availableRatePlans` object (inside `availableRooms → availableRatePlans` and `availableRatePlans → availableRooms`).

- `hasMultiRatePlans: false` — all nights use the same rate plan.
- `hasMultiRatePlans: true` — different rate codes are applied to different nights. The `rateCode` within each `nightlyRates` entry shows which rate plan applies to that specific night.

**Example response — two rate plans for room "RQ" over a 2-night stay:**

```json
{
  "name": "Fixed Inv Rate Plan",
  "code": "FIXI",
  "nightlyRates": [
    { "effectiveDate": "2025-10-01", "nightlyRate": 100.0, "rateCode": "BAR"  },
    { "effectiveDate": "2025-10-02", "nightlyRate": 110.0, "rateCode": "FIXI" }
  ],
  "hasMultiRatePlans": true
}
```

In this example, night 1 falls back to BAR (FIXI was not available for that night) while night 2 uses the FIXI rate. The combined rate plan is still presented as "FIXI" with `hasMultiRatePlans: true`.

---

## Call Center UI — How Partial Availability Is Displayed

- Partial availability (PA) is only displayed in the Call Center UI when the agent has **"Show Unavailable Rooms"** set to **No**.
- Partially available rate plans are marked with a **PA** indicator on the room rate card.
- When the agent selects a PA room rate, a detail window opens showing the per-night rate breakdown — each night's rate plan and price is listed individually.
- Once a multi-rate combination is selected, the nightly rates are **locked** — the agent cannot change individual nights. They can select the entire room-rate combination for the stay, but not mix and match individual nights manually.

This locking behaviour is driven by the `isMultiRatePlan` flag on the `nightlyRate` object: when `true`, the CRS Call Center UI locks that nightly rate from user modification.

---

## taxAndPolicyDetails API — Multi-Rate Request

When the selected availability result has `hasMultiRatePlans: true`, the `taxAndPolicyDetails` POST request must include:
- `isMultiRate: true` at the parent request level.
- `dateRatePlanPairs` array — one entry per night specifying the `date` and `rateCode` actually applied for that night.
- `nightlyRates` array — one entry per night with the `nightlyRate` amount.

**Example request:**

```json
{
  "propertyCode": "DEMO1",
  "arrivalDate": "2025-09-27",
  "departureDate": "2025-09-28",
  "numberOfAdults": 2,
  "isMultiRate": true,
  "nightlyRates": [
    { "effectiveDate": "2025-09-26", "nightlyRate": 120.0, "isComplimentary": false },
    { "effectiveDate": "2025-09-27", "nightlyRate": 100.0, "isComplimentary": false }
  ],
  "dateRatePlanPairs": [
    { "date": "2025-09-26", "rateCode": "RFX" },
    { "date": "2025-09-27", "rateCode": "BAR" }
  ],
  "roomCode": "RQ",
  "accessCode": "",
  "playerTokenId": ""
}
```

The `isMultiRate` value must be taken directly from the `hasMultiRatePlans` field of the selected rate plan in the availability response.

---

## Add-Ons and Multi-Rate Bookings

When a rate plan is returned as a multi-rate combination (`hasMultiRatePlans: true`), **package add-ons are ignored** for that booking. This applies to CRS BE and is consistent across channels.

---

## Error Handling and Resilience

Failures in multi-rate combination creation within the availability service do not block the overall availability search. Each multi-rate combination is built in an isolated process — any error is handled internally and the failed combination is silently skipped, so single-rate results are always returned even if multi-rate generation fails.

A property can disable multi-rate availability at any time via the property settings page, without requiring a deployment.

---

## Data Flow Summary

1. PolyAI or CRS Call Center agent requests availability for an offer code.
2. The CC Availability API prepares the availability service request, including multi-rate support parameters (segment rate plan IDs, player loyalty session data if applicable).
3. The availability service processes both standard and partially-available rate plans, building multi-rate combinations for the latter.
4. The API returns the availability results — each rate plan includes `hasMultiRatePlans` and per-night `rateCode` fields.
5. The agent (or PolyAI) selects a room-rate combination.
6. If `hasMultiRatePlans` is true, the taxAndPolicyDetails request is sent with `isMultiRate: true` and per-night `dateRatePlanPairs`.
7. Booking proceeds normally using the multi-rate nightly breakdown.

---

## Key Differences Between Channels

| Behaviour | CRS BE | CRS Call Center | PolyAI |
|---|---|---|---|
| `IncludeAvailableRoomsOnly` flag | Agent-controlled | Agent-controlled | Always true (enforced at gateway) |
| Multi-rate UI locking | N/A | Nightly rates locked when `isMultiRatePlan: true` | Handled by PolyAI agent logic |
| Package add-ons with multi-rate | Ignored | Ignored | Ignored |
| Authentication | — | API Key | OAuth 2.0 |
