# PlayerData Database Schema — AI Query Reference

This document describes the key tables in the PlayerData MySQL database (hotel_demo)
that are available for natural-language reporting queries. Use this schema to
generate accurate SELECT queries.

---

## Core Tables

### reservation
The top-level booking record. One reservation may contain one or more room stays (roomres).

| Column | Type | Description |
|--------|------|-------------|
| reservationId | BIGINT PK | Unique reservation ID |
| propertyId | BIGINT FK | Property where the reservation was made |
| confirmationCode | VARCHAR | Guest-facing confirmation number |
| guestAccountId | VARCHAR | Loyalty account ID of the guest |
| reservationDateTime | DATETIME | When the booking was created |
| loyaltySolutionCode | VARCHAR | Which loyalty provider (e.g. 'CRS', 'ELOYALTY') |
| isCancelled | TINYINT | 1 = cancelled |
| cancellationDateTime | DATETIME | When cancelled (NULL if active) |

### roomres
One room stay within a reservation. The primary transactional record.

| Column | Type | Description |
|--------|------|-------------|
| roomResId | BIGINT PK | Unique room-stay ID |
| reservationId | BIGINT FK → reservation | Parent reservation |
| propertyId | BIGINT FK → property | Property of this stay |
| confirmationCode | VARCHAR | Room-level confirmation code |
| guestAccountId | VARCHAR | Loyalty account ID |
| firstName | VARCHAR | Guest first name |
| lastName | VARCHAR | Guest last name |
| email | VARCHAR | Guest email |
| arrivalDate | DATE | Check-in date |
| departureDate | DATE | Check-out date |
| created | DATETIME | When the roomres was created in system |
| total | DECIMAL | Total room charge (pre-tax) |
| tax | DECIMAL | Total tax amount |
| resStatus | VARCHAR | Status: 'ACTIVE', 'MODIFIED', 'CANCELLED' |
| isCancelled | TINYINT | 1 = cancelled |
| smokingPreference | VARCHAR | 'NS' (non-smoking) or 'S' (smoking) |
| specialRequests | TEXT | Guest special requests (free-text) |
| loyaltyOfferCode | VARCHAR | Offer code applied (NULL if none) |
| loyaltyOfferOrAccessCode | VARCHAR | Offer or access code used |
| isLoyaltyRatePlan | TINYINT | 1 = booked on a loyalty rate plan |
| bookingSource | VARCHAR | 'IBE', 'CALL_CENTER', 'OTA', 'DIRECT', 'POLYAI' |
| sourceTool | VARCHAR | 'WEB', 'GDS', 'MOBILE' etc. |
| ratePlanId | BIGINT FK | Rate plan used |
| roomTypeId | BIGINT FK | Room type booked |

**Key joins:**
- `roomres.reservationId = reservation.reservationId`
- `roomres.propertyId = property.propertyId`
- `roomres.roomResId = dayres.roomResId`
- `roomres.roomResId = addonres.roomResId` (stay-level addons)

### dayres
Per-night breakdown of a room stay. One row per night of the stay.

| Column | Type | Description |
|--------|------|-------------|
| dayResId | BIGINT PK | Unique day-stay ID |
| roomResId | BIGINT FK → roomres | Parent room stay |
| date | DATE | The calendar date of this night (serverDate) |
| dayOfStay | INT | 1-indexed night number (1, 2, 3...) |
| total | DECIMAL | Nightly rate for this date |
| isComplimentary | TINYINT | 1 = comp night (no charge) |
| lmsRateCode | VARCHAR | Loyalty provider rate code (loyaltyProviderRateCode) |

**Key joins:**
- `dayres.roomResId = roomres.roomResId`
- `dayres.dayResId = addonres.dayResId` (day-level addons)

### addonres
Addon/service bookings attached to a room stay or a specific night.

| Column | Type | Description |
|--------|------|-------------|
| addOnResId | BIGINT PK | Unique addon booking ID |
| roomResId | BIGINT FK → roomres | Parent room stay (stay-level addons) |
| dayResId | BIGINT FK → dayres | Parent night (day-level addons, NULL for stay-level) |
| name | VARCHAR | Addon name (e.g. 'Spa Pass', 'Breakfast Buffet') |
| isDayLevel | TINYINT | 0 = stay-level, 1 = day-level |
| quantity | INT | Number booked |
| total | DECIMAL | Total charge for this addon |
| isUpSellRes | TINYINT | 1 = this was an upsell/upgrade |
| addOnSource | VARCHAR | Channel that created it ('IBE', 'CALL_CENTER', etc.) |
| effectiveDate | DATE | When the addon applies |

**Key joins:**
- `addonres.roomResId = roomres.roomResId` (stay-level)
- `addonres.dayResId = dayres.dayResId` (day-level)

---

## Loyalty Tables

### controlsegment_compnight
Tracks individual complimentary (comp) night allocations per player.
Only populated for properties with `loyalty_program_setting.enableCompRestrictions = 1`.

| Column | Type | Description |
|--------|------|-------------|
| compNightId | BIGINT PK | Unique comp night ID |
| roomResId | BIGINT FK → roomres | Linked room stay |
| accountId | VARCHAR | Player loyalty account ID |
| controlSegment | VARCHAR | Control segment name (e.g. 'FREE_PLAY') |
| property_id | VARCHAR | Property ID |
| status | VARCHAR | 'PENDING', 'COMMITTED', 'CANCELLED' |
| comp_night | DATE | The calendar date of the comp night |
| isCancelled | TINYINT | 1 = cancelled |
| isCompRestrictionRuleAllowed | TINYINT | 0 = blocked by a restriction rule |
| createdOn | DATETIME | When the comp night was allocated |
| lastUpdatedOn | DATETIME | Last modification |

### comp_restrictions_rules
Defines limits on comp night allocation per player segment per property.

| Column | Type | Description |
|--------|------|-------------|
| compResRuleId | BIGINT PK | Rule ID |
| segmentId | BIGINT FK → control_segment | Player segment |
| propertyId | BIGINT FK → property | Property these rules apply to |
| maxNightMonth | INT | Max comp nights per calendar month (NULL = unlimited) |
| maxNightWeek | INT | Max comp nights per calendar week (NULL = unlimited) |
| maxNightPerStay | INT | Max comp nights per single stay |
| maxRoomsDay | INT | Max simultaneous comp rooms per day |
| gapNights | INT | Minimum days between consecutive comp stays |
| minLeadTime | INT | Earliest booking window (days before arrival) |
| maxLeadTime | INT | Latest booking window (days before arrival) |
| countNoShow | TINYINT | Whether no-shows count against limits |

### control_segment
Defines the control segments (player classifications for comp allocation).

| Column | Type | Description |
|--------|------|-------------|
| controlSegmentId | BIGINT PK | Numeric segment ID |
| controlSegmentName | VARCHAR | Segment name (matches controlsegment_compnight.controlSegment) |
| propertyId | BIGINT FK | Property |

### roomres_loyalty_offer
Tracks loyalty offer redemptions applied to specific room stays.

| Column | Type | Description |
|--------|------|-------------|
| id | BIGINT PK | Record ID |
| roomresId | BIGINT FK → roomres | Room stay the offer was applied to |
| accountId | VARCHAR | Player account ID |
| offerId | VARCHAR | Offer code |
| ratePlanId | VARCHAR | Rate plan associated with the offer |
| offerStatus | VARCHAR | 'AVAILABLE', 'REDEEMED', 'VOIDED', 'EXPIRED' |
| redeemedOn | DATETIME | When the offer was redeemed |
| redeemedStatusCode | CHAR(1) | 'Y' = success, 'N' = failure, 'P' = pending |
| redeemStartDate | DATE | Offer valid-from date |
| redeemEndDate | DATE | Offer valid-to date |
| pointsRedeemed | INT | Loyalty points spent on redemption |
| redeemableCash | DECIMAL | Cash value of points redeemed |
| voidOn | DATETIME | When voided (NULL if not voided) |
| voidStatusCode | CHAR(1) | 'Y' = voided, NULL = active |

### loyalty_program_setting
Property-level loyalty program configuration.

| Column | Type | Description |
|--------|------|-------------|
| loyaltyProgramSettingId | BIGINT PK | Setting ID |
| propertyId | BIGINT FK | Property |
| enableCompRestrictions | TINYINT | 1 = comp restriction tracking enabled |
| baseSegment | VARCHAR | Default control segment for the property |
| showCompAvailabilityOnCalendar | TINYINT | 1 = show comp availability on IBE calendar |
| allowPointRedemption | TINYINT | 1 = points can be redeemed at this property |
| isLoyaltyTierEnabled | TINYINT | 1 = tier-based features active |

---

## Guest & Preference Tables

### guest_info
Guest details linked to a specific room stay.

| Column | Type | Description |
|--------|------|-------------|
| guestInfoId | BIGINT PK | Record ID |
| roomResId | BIGINT FK → roomres | Linked room stay |
| firstName | VARCHAR | Guest first name |
| lastName | VARCHAR | Guest last name |
| emailAddress | VARCHAR | Guest email |
| loyaltyNumber | VARCHAR | Generic loyalty member number |
| tRNumber | VARCHAR | Loyalty program member number |
| clientTierAG | VARCHAR | Tier code at time of booking |

### guest_reservation_pref
Guest preferences recorded during a reservation.

| Column | Type | Description |
|--------|------|-------------|
| id | BIGINT PK | Record ID |
| reservation_id | BIGINT FK → reservation | Parent reservation |
| roomres_id | BIGINT FK → roomres | Specific room stay |
| question_id | BIGINT FK → guest_pref_question | Which preference question |
| option_ids | VARCHAR | Selected option IDs |
| option_text | VARCHAR | Selected option text |
| guest_option_label | VARCHAR | Display label of selected answer |
| guest_option_text | VARCHAR | Full text of selected answer |
| created_dt | DATETIME | When recorded |

### guest_pref_question
Preference question definitions per property.

| Column | Type | Description |
|--------|------|-------------|
| question_id | BIGINT PK | Question ID |
| property_id | BIGINT FK | Property |
| question_text | VARCHAR | The question text shown to guests |
| question_category | VARCHAR | Category: 'BED_TYPE', 'ROOM', 'DINING', 'SMOKING', 'AMENITY' |
| code | VARCHAR | Short code for the question |
| is_deleted | TINYINT | 1 = soft-deleted |

---

## Reference Tables

### property
Property (hotel/casino) master data.

| Column | Type | Description |
|--------|------|-------------|
| propertyId | BIGINT PK | Numeric property ID |
| propertyCode | VARCHAR | Short code (e.g. 'DEMO1', 'DEMO2', 'DEMO3') |
| propertyName | VARCHAR | Display name |
| timezone | VARCHAR | Property timezone |

### roomtype
Room type definitions per property.

| Column | Type | Description |
|--------|------|-------------|
| roomTypeId | BIGINT PK | Room type ID |
| propertyId | BIGINT FK | Property |
| name | VARCHAR | Room type name (e.g. 'Casino Tower King') |
| code | VARCHAR | Short code (e.g. 'CTK') |
| maxOccupancy | INT | Maximum guest count |

### rateplan
Rate plan definitions.

| Column | Type | Description |
|--------|------|-------------|
| ratePlanId | BIGINT PK | Rate plan ID |
| propertyId | BIGINT FK | Property |
| ratePlanName | VARCHAR | Display name |
| ratePlanCode | VARCHAR | Short code (e.g. 'BAR', 'LOYALTY') |
| isCOMPRatePlan | TINYINT | 1 = complimentary rate plan |

---

## Common Query Patterns

### Player revenue (last N months)
```sql
SELECT guestAccountId, COUNT(*) as stays, SUM(total) as revenue
FROM roomres
WHERE guestAccountId = '1111'
  AND isCancelled = 0
  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
GROUP BY guestAccountId
```

### Top players by revenue at a property
```sql
SELECT guestAccountId, COUNT(*) as stays, SUM(total) as revenue
FROM roomres
WHERE propertyId = 33
  AND isCancelled = 0
  AND arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 12 MONTH)
GROUP BY guestAccountId
ORDER BY revenue DESC
LIMIT 20
```

### Comp night usage by segment
```sql
SELECT controlSegment, COUNT(*) as comp_nights,
       SUM(isCancelled) as cancelled, SUM(1 - isCompRestrictionRuleAllowed) as blocked
FROM controlsegment_compnight
WHERE property_id = '33'
  AND comp_night >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
GROUP BY controlSegment
ORDER BY comp_nights DESC
```

### Addon popularity
```sql
SELECT a.name, COUNT(*) as bookings, SUM(a.total) as revenue,
       SUM(a.isUpSellRes) as upsells
FROM addonres a
JOIN roomres r ON a.roomResId = r.roomResId
WHERE r.propertyId = 33
  AND r.isCancelled = 0
  AND r.arrivalDate >= DATE_SUB(CURDATE(), INTERVAL 6 MONTH)
GROUP BY a.name
ORDER BY bookings DESC
LIMIT 20
```

### Offer redemption rates
```sql
SELECT offerId, offerStatus, COUNT(*) as count
FROM roomres_loyalty_offer
WHERE accountId = '1111'
GROUP BY offerId, offerStatus
```

---

## Important Notes for Query Generation

1. **Always filter cancelled stays**: Use `isCancelled = 0` or `resStatus != 'CANCELLED'`
   unless the user specifically asks about cancellations.

2. **Date functions**: Use MySQL syntax — `DATE_SUB(CURDATE(), INTERVAL N MONTH)`,
   `DATEDIFF(departureDate, arrivalDate)`, `DATE_FORMAT(date, '%Y-%m')`.

3. **Property lookup**: If the user says "DEMO1", resolve to propertyId first:
   `SELECT propertyId FROM property WHERE propertyCode = 'DEMO1'`
   Or use a subquery: `WHERE propertyId = (SELECT propertyId FROM property WHERE propertyCode = 'DEMO1')`

4. **PII safety**: NEVER return raw email addresses, full names, or phone numbers in
   results. Use `CONCAT(LEFT(firstName, 1), '. ', LEFT(lastName, 1), '.') as maskedName`
   or aggregate instead of listing individuals.

5. **Join paths**:
   - reservation → roomres: `reservation.reservationId = roomres.reservationId`
   - roomres → dayres: `roomres.roomResId = dayres.roomResId`
   - roomres → addonres: `roomres.roomResId = addonres.roomResId` (stay-level)
   - dayres → addonres: `dayres.dayResId = addonres.dayResId` (day-level)
   - roomres → guest_info: `roomres.roomResId = guest_info.roomResId`
   - roomres → controlsegment_compnight: `roomres.roomResId = controlsegment_compnight.roomResId`
   - roomres → roomres_loyalty_offer: `roomres.roomResId = roomres_loyalty_offer.roomresId`

6. **Row limits**: All queries are auto-limited to 200 rows. If the user needs more,
   they should refine their question. Never use `LIMIT` above 500.
