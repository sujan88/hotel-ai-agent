# Sample Loyalty Program — Policies and Rules

## Loyalty Tiers
The program has three tiers based on rolling 12-month points earned:
- **Silver**: 0 – 9,999 points
- **Gold**: 10,000 – 29,999 points
- **Platinum**: 30,000+ points

Tier status is re-evaluated every 12 months on the member's enrollment anniversary.
Casino comps are tracked separately and do not count toward tier qualification.

## Points Earning
- Room nights: 10 points per USD spent on eligible room charges
- Dining at resort outlets: 5 points per USD
- Spa services: 5 points per USD
- Casino play: points earned per casino host agreement, varies by property
- Points expire after 24 months of account inactivity

## Offer Eligibility
- Offers are property-specific. An offer issued at DEMO1 can only be redeemed at DEMO1.
- Each offer has an offerStatus: Active, Redeemed, Expired, or Inactive.
- Only Active offers can be redeemed.
- Redeemed offers cannot be re-used. Once an offer is redeemed it permanently shows as Redeemed.
- Offer validity dates (stayStartDate / stayEndDate) must bracket the intended stay dates.
- Tier-gated offers (e.g. Platinum-only) cannot be redeemed by lower-tier members.

## Comp Night Rules
- Comp nights are tracked weekly (Monday–Sunday) per property per segment.
- A player's segment determines the maximum comp nights per week (maxNightWeek).
- Comp nights already booked in the current week count against the weekly cap.
- Comp eligibility is evaluated at the time of booking, not at check-in.
- A player cannot book comp nights beyond the weekly cap regardless of host override at this level.

## Availability and Booking
- Availability is checked per property, per offer, per arrival/departure date range.
- A valid playerTokenId is required to check loyalty availability. Public rates do not need a token.
- If the playerTokenId is expired, checkAvailability will return success=false with an expired session message. The fix is to call getPlayerInfo again to refresh the token.
- Room rates shown are nightly rates. Total is nightly rate × number of nights.
- numberOfAdults and numberOfChildren default to 1 and 0 respectively if not specified.

## Offer Rate Plans
- Rate plans linked to a player's offer are retrieved via getOfferRatePlans.
- These show which room categories and rate codes are eligible under the offer.
- An offer may have multiple rate plan codes (e.g. COMP, COMP1, LOYALTY_RATE).

## Cancellation Policy
- Standard reservations: free cancellation up to 48 hours before check-in.
- Cancellations within 48 hours: one night room and tax is charged.
- Comp night reservations: cancellation policy is set per property comp rules.
- Non-refundable promotional rates cannot be cancelled or modified.

## Check-in and Check-out
- Check-in: 4:00 PM local hotel time (property local time, not UTC).
- Check-out: 11:00 AM local hotel time.
- Late check-out until 2:00 PM is complimentary for Gold and Platinum, subject to availability.
- Post-midnight check-in (arriving after midnight for a previous-day reservation) is supported at select properties.

## Player Profile
- A player's profile includes: accountId, playerTokenId, tier, points balance, home property, previous tier, segment, and host.
- The playerTokenId is session-based and may expire. Always re-fetch if an API call returns an expired session error.
- Player names are masked in the system (first name + last initial) for PII safety.
- To look up a player by name, use searchPlayers with firstName and/or lastName.

## Resort and Property Fees
- A daily resort fee of $35 covers Wi-Fi, fitness center, and pool access.
- Platinum members have the resort fee waived.
- Pet fee: $75 per stay for up to two pets under 40 lbs. Service animals exempt.

## Supported Properties
Properties are identified by a short propertyCode (e.g. DEMO1, DEMO2) and a numeric propertyId.
Always resolve the propertyCode to a numeric propertyId before calling database tools.
The resolvePropertyId tool accepts the short code and returns the numeric id.
