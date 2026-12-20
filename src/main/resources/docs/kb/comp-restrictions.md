# Player-Based Comp Restrictions — Knowledge Base

## What Are Player-Based Comp Restrictions?

Player-based comp restrictions allow casino hotels to control how many complimentary (comp) nights a loyalty guest can book. Rather than relying entirely on the PMS to enforce comp limits after a reservation is created, the CRS evaluates comp restrictions upfront — before quoting rates — so ineligible guests never receive a comp confirmation they cannot honour.

Comp restrictions are configured per **Control Segment** by a hotel admin user in the CRS admin screens. Each control segment can have at most one set of restriction rules. The restrictions are additive and evaluated in a defined hierarchy.

---

## Why Comp Restrictions Exist

Without CRS-level comp restrictions, the reservation flow works like this:

1. Guest receives a comp rate quote and confirmation on the booking engine.
2. The PMS (e.g. Agilysys LMS) is contacted to check comp eligibility.
3. If the guest has exhausted their comp allotment, the PMS rejects the reservation and it is cancelled.

This creates two problems:
- **Comp abuse**: the guest already has a confirmation number and can argue at the hotel for the comp rate.
- **PMS lock-in**: the comp eligibility logic is owned by the PMS vendor (e.g. Agilysys LMS / Resnet), making it difficult to switch PMS providers.

CRS-level comp restrictions solve both by enforcing limits before the guest ever receives a confirmation.

---

## How Comp Restrictions Are Evaluated

### What triggers evaluation
Comp restrictions are evaluated whenever a loyalty guest searches for availability. The system determines how many comp nights the guest has already used (completed + future reservations with a loyalty ID attached) and compares this against the restriction rules for their control segment.

### What counts toward comp night usage
- Reservations with status **Completed** or **Future** are counted.
- **Cancelled** reservations are excluded.
- **No-Show** reservations can optionally be included — there is a per-rule "Include No Shows" checkbox.
- Both comp offers and control segment comp rates count toward the restriction. Comp restrictions consider offers **and** control segments together (not independently).

### What happens when restrictions are met
When a guest has used all their allotted comps or the search dates fall outside the allowed lead time:
- If the control segment has a BAR rate available, the guest sees the **control segment BAR rate**.
- If no control segment BAR rate is available, the guest sees the **public BAR rate**.
- No error message is shown to the guest on the IBE — the comp rate simply does not appear.

### Segment continuity rule
A player's comp usage follows them across control segment changes. For example: a guest with 3 comp nights already booked at Control Segment 2 who is re-evaluated as a Control Segment 5 player (which also has a 3-night max) would not qualify for additional comps because the prior bookings still count.

---

## The Five Restriction Rules (Applied in Hierarchy Order)

Restrictions can be used in any combination. When multiple rules apply, they are evaluated in the order below — a guest must pass all applicable rules to qualify for a comp rate.

### Rule 1 — Minimum and Maximum Lead Time

Restricts how far in advance (or how soon) a comp night can be booked.

- **Min lead time**: the guest must book at least N days before arrival.
- **Max lead time**: the guest cannot book more than N days before arrival.

**Example** — Control Segment has min lead time = 2, max lead time = 90. Today is April 20.

| Search dates | Result |
|---|---|
| April 20 (today) | Does not qualify — within min lead time of 2 days. Guest sees control segment BAR. |
| April 25 (5 days out) | Qualifies — within the 2–90 day lead time window. |
| August 1 (103 days out) | Does not qualify — exceeds max lead time of 90 days. Guest sees control segment BAR. |

---

### Rule 2 — Maximum Comp Nights Per Month

Limits how many comp nights a guest can book within a single **calendar month**.

**Example** — Control Segment has min lead 2, max lead 90, and **10 comp nights per month**. Today is April 20.

| Scenario | Result |
|---|---|
| Search April 25 for 2 nights; guest has no current April comps | Qualifies for 2 comp nights. |
| Search April 25 for 2 nights; guest already has 9 comp nights in April | Qualifies for 1 comp night; second night shows control segment BAR. |
| Search April 25 for 2 nights; guest already has 10 comp nights in April | Does not qualify for any comp nights. Both nights show control segment BAR. |
| Search August 1 for 1 night; no August comps on books | Does not qualify — exceeds max lead time of 90 days. Guest sees control segment BAR. |

---

### Rule 3 — Maximum Comp Nights Per Week

Limits how many comp nights a guest can book within a single **calendar week**. The week start day is configured in Portal Settings → Calendar Start Date.

**Example** — Control Segment has min lead 2, max lead 90, 10 per month, **3 comp nights per week**. Week begins Sunday. Today is April 20.

| Scenario | Result |
|---|---|
| Search April 25 (Mon) for 2 nights; no other comps in April | Qualifies for 2 comp nights. |
| Search April 25 for 2 nights; guest has 10 comp nights already in April | Does not qualify. Guest sees control segment BAR (monthly rule hit first). |
| Search Tuesday April 25 for 2 nights; guest has Sun Apr 23 (1 night) + Thu Apr 27 (2 nights) already booked this week | 3 comp nights already used this week. Does not qualify for any comp nights. |

---

### Rule 4 — Maximum Rooms Per Day

Limits how many comp **rooms** (not just nights) a guest can have on a single date.

**Example** — Control Segment has all prior rules plus **max 2 rooms per day**.

| Scenario | Result |
|---|---|
| Search April 25 for 2 rooms, 1 night each; no other April comps | Qualifies for 2 comp rooms. |
| Search April 25 for 5 rooms, 1 night each; no other reservations | Only 2 rooms qualify for comp. The other 3 rooms show control segment rates. |
| Search April 25 for 2 rooms; guest already has 10 comp nights in April | Does not qualify due to monthly limit — guest sees control segment BAR. |

---

### Rule 5 — Gap Night Restrictions (Back-to-Back Comps)

Prevents guests from booking comp nights in consecutive or near-consecutive stays without a required gap between them.

Restrictions apply to completed and future reservations. Cancelled reservations are excluded. A "No Shows" checkbox can optionally include no-show reservations in the count.

---

## IBE Calendar — How Comp Restrictions Affect Date Availability

The IBE availability calendar evaluates restrictions in the following hierarchy for each date:

1. Property-level restrictions
2. Rate plan-level restrictions
3. Room / rate / date-level restrictions
4. Comp restrictions (in the order: lead time → monthly max → weekly max → daily rooms max → gap nights)

If a date fails comp restrictions, the comp rate is suppressed for that date and the guest sees the control segment BAR rate instead. Comp restrictions on the calendar apply to control segment comps only.

---

## Comp Restrictions by Rate Plan (Offers)

By default, comp restrictions apply to both control segment comp rates **and** loyalty offers. Hotels can configure individual rate plans (offers) to be **excluded** from comp restriction evaluation — this is used for guaranteed comp offers where the hotel always honours the comp regardless of the player's restriction status.

A flag on the rate plan determines whether it is subject to comp restriction checks.

---

## Per-Stay Maximum Comp Nights

A maximum nights-per-stay rule limits the total number of comp nights within a single reservation stay. This is evaluated against the selected stay dates.

**Example** — Control Segment has a max stay of 4 comp nights. A comp offer is available for max LOS 3 nights.

| Scenario | Result |
|---|---|
| Guest selects the offer and searches for 6 nights | Offer applies for nights 1–3 (offer LOS limit). Segment comp applies for night 4. Nights 5–6 show segment BAR (per-stay max of 4 hit). |

---

## Key Configuration Rules for Admins

- All restriction fields are optional — leaving a field blank means that rule has no restriction for that segment.
- Deleting a value and saving removes the rule.
- Only one set of restriction rules can be defined per control segment. Once a rule exists for a control segment, a second rule cannot be added.
- The feature must be explicitly enabled on the Loyalty Settings page; it is disabled by default.
- Restrictions are per-property. Brand-level (chain) comp restrictions are a future consideration.

---

## What Is Out of Scope (Not Supported)

The following features were considered but are **not** currently supported:

- Restricting total loyalty reservations (comp or cash) by segment — only comp nights are restricted.
- Rolling month comp restrictions (currently only calendar month is supported).
- Comp restrictions by loyalty tier (currently only by control segment).
- Comp restrictions across multiple date ranges per segment.
- Showing the guest the next available comp date when their selected dates are restricted.
- Displaying redeemed offers on the IBE.
- Showing guests how many comp nights they have remaining in the month or week.
- Displaying to a Call Center agent why a guest does not qualify for comp nights.
- Preventing back-to-back bookings that include a DM offer adjacent to a comp stay.
- Partial availability when a comp rate plan has exceeded its restriction (today the entire rate plan is suppressed — there is no concept of "2 nights comp, 1 night BAR" within a single rate plan).
