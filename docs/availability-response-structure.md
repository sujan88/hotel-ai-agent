# demo/availability.json — Response Structure Reference

Verified against a sample (DEMO2, offer IN0091, 3 nights, 2026-06-20 → 2026-06-23).

## Request

```
GET {baseUrl}/demo/availability.json
  ?propertyCode=DEMO2
  &arrivalDate=2026-06-20
  &departureDate=2026-06-23
  &numberOfAdults=1
  &numberOfChildren=0
  &rateCodes=
  &includeAvailableRoomsOnly=true
  &playerTokenId=18WCBo3uPaBE      ← loyalty session token (omit for public rates)
  &offerCode=IN0091                 ← requested offer (omit for public rates)
```

## Response Tree

```json
{
  "status": {
    "success": true,
    "status_code": 1000
  },
  "data": {
    "pgEnabled": false,
    "availabilityResponseToken": "GjrjJ5hrpR0n",
    "bedTypes": [ { "code": "ROH", "name": "Bed Type Assigned at Check-in" }, ... ],
    "amenities": [ { "code": "19032", "name": "Refrigerators" }, ... ],
    "wings": [],
    "availableRooms": [
      {
        "name": "Bed Type Assigned at Check-in",   ← room display name
        "code": "CTK",                              ← room type code (booking key)
        "shortDescription": "...",
        "longDescription": "...",
        "maxAdultOccupancy": 4,
        "maxChildrenOccupancy": 3,
        "minimulmAdultOccupancy": 1,
        "minimumChildrenOccupancy": 0,
        "maxTotalOccupancy": 4,                     ← use for maxOccupancy
        "bedTypes": [ { "code": "ROH", "name": "..." } ],
        "amenities": [],
        "wings": [],
        "availableRatePlans": [
          {
            "name": "comp night test IN0091",       ← rate plan display name
            "code": "DMB",                          ← rate plan code (booking key)
            "shortDescription": "...",
            "detailDescription": "...",
            "applicableTemplates": [],
            "offerCode": "IN0091",                  ← KEY: match against requested offerCode
            "offerName": "comp night test IN0091",
            "offerDescription": "...",
            "minAvailableRooms": 10,                ← flat field (inventory floor across stay)
            "isFullyComplimentary": false,
            "totalStayPrice": {
              "totalStayPriceByCurrency": {
                "EUR": 1293.72,
                "GBP": 1118.15,
                "USD": 1500.0                       ← total stay cost in USD
              },
              "totalStayPriceWithFeesByCurrency": { ... },
              "totalStayPriceAfterDiscountByCurrency": {},
              "totalStayPriceAfterDiscountWithFeesByCurrency": {}
            },
            "averageNightlyRate": 500.0,            ← flat field (USD average)
            "averageNightlyRateByCurrency": {
              "EUR": 431.24,
              "GBP": 372.72,
              "USD": 500.0
            },
            "discountedAverageNightlyRate": 500.0,
            "totalDiscountRate": 0.0,
            "nightlyRates": [
              {
                "effectiveDate": "2026-06-20",      ← date field (NOT "date")
                "nightlyRate": 500.0,               ← rate for this night (NOT "rate")
                "nightlyRateByCurrency": { "USD": 500.0, ... },
                "discountedNightlyRate": 500.0,
                "dayOfWeek": 7,
                "isAvailable": true,                ← flat (NO dailyAvailability wrapper)
                "isComplimentary": true,            ← flat
                "isMinLosRestriction": false,
                "isMaxLosRestriction": false,
                "isOpen": true,                     ← flat
                "isClosedForArrival": false,
                "isClosedForDeparture": false,
                "minLos": 0,
                "maxLos": 100000,
                "availableRooms": 10,               ← flat
                "ableToBookOnHouse": true,
                "ableToBookOnRoom": true,
                "taxAmount": 0.0,
                "basePrice": 500.0,
                "compRestriction": { "isInvalidCompNight": false },
                "rateCode": "DMB",
                "offerRatePlan": false
              }
            ],
            "ratePlanRestrictions": {
              "bookingDateRestriction": { "restriction": false, "startDate": "2017-10-19" },
              "checkInDateRestriction": { "restriction": false },
              "blockOutDateRestriction": { "restriction": false },
              "minLeadTimeRestriction": { "restriction": false },
              "maxLeadTimeRestriction": { "restriction": false },
              "arrivalDateDowRestriction": { "restriction": false, "validDOW": "Sun, Mon, ..." },
              "stayDateDowRestriction": { "restriction": false, "validDOW": "Sun, Mon, ..." },
              "minLosRestriction": { "restriction": false },
              "maxLosRestriction": { "restriction": false, "value": 4 },
              "channelRestriction": { "restriction": false, "validChannels": "HWEB;CALLC;HMOB;TBLT" },
              "requireOverrideToBook": false
            },
            "isRoomingList": false,
            "unifierCode": "",
            "suppressRateOnLookup": true,
            "complimentary": false,
            "groupRatePlan": false,
            "loyalty": false,
            "available": true
          }
        ],
        "propertyName": "Golden Nugget Las Vegas",
        "propertyCode": "DEMO2",
        "roomImageUrls": [ "https://..." ],
        "isRequireOverrideToBook": false,
        "returnOrder": 1,
        "roomAttributes": {
          "RoomCategory": { "attributeName": "Room Category", "options": ["683"] },
          "BedType": { "attributeName": "Bed Type", "options": ["4957"] }
        },
        "maxNoOfAdultsForDefaultPrice": 3,
        "extraAdultAmount": 30.0,
        "extraChildAmount": 30.0,
        "space": "0 Square Feet",
        "addons": [],
        "adaRoom": false,
        "available": true
      }
    ]
  }
}
```

## How to Identify if the Requested Offer is Available

The response returns **every eligible rate plan per room** — both the requested offer's plans
and any alternative public/other-loyalty rates — in the same `availableRatePlans[]` array.

**Rule:**
```
FOR each room in data.availableRooms[]:
  FOR each plan in room.availableRatePlans[]:
    IF plan.offerCode == requested offerCode  →  this room/plan IS the offer
    ELSE                                      →  this room/plan is an alternative rate
```

**Offer NOT available:** No rate plan in any room has `offerCode == requestedOfferCode`.
Alternative public/BAR rates are still present in the response.

Note: In the sample, even when `offerCode` matches, `loyalty: false` on the rate plan is normal
(the `loyalty` flag reflects plan configuration, not whether it is an offer plan).

## Java Model Mapping

| JSON path | Java field |
|-----------|-----------|
| `availableRooms[].code` | `AvailableRoomSummary.roomCode` |
| `availableRooms[].name` | `AvailableRoomSummary.roomName` |
| `availableRooms[].maxTotalOccupancy` | `AvailableRoomSummary.maxOccupancy` |
| `availableRatePlans[].code` | `RatePlanSummary.ratePlanCode` |
| `availableRatePlans[].name` | `RatePlanSummary.ratePlanName` |
| `availableRatePlans[].offerCode` | `RatePlanSummary.offerCode` |
| `availableRatePlans[].offerName` | `RatePlanSummary.offerName` |
| `availableRatePlans[].totalStayPrice.totalStayPriceByCurrency.USD` | `RatePlanSummary.totalPrice` |
| `availableRatePlans[].averageNightlyRate` | `RatePlanSummary.avgNightlyRate` |
| `availableRatePlans[].minAvailableRooms` | `RatePlanSummary.minAvailableRooms` |
| `nightlyRates[].effectiveDate` | `NightlyRateSummary.date` |
| `nightlyRates[].nightlyRate` | `NightlyRateSummary.rate` |
| `nightlyRates[].availableRooms` | `NightlyRateSummary.availableRooms` |
| `nightlyRates[].isAvailable` | `NightlyRateSummary.isAvailable` |
| `nightlyRates[].isOpen` | `NightlyRateSummary.isOpen` |
| `nightlyRates[].isComplimentary` | `NightlyRateSummary.isComplimentary` |

> **Important:** Nightly rate fields are **flat** on the `nightlyRates[]` element itself —
> there is **no** `dailyAvailability` wrapper object. The date field is `effectiveDate`,
> not `date`.

## Parser Location

`CrsLoyaltyQaClient.parseRooms()` and `parseRatePlan()` — results returned as:
- `AvailabilityResult.matchedRooms` — rooms with a rate plan whose `offerCode` equals the request
- `AvailabilityResult.alternativeRooms` — other rooms/rates

The LLM receives these structured lists, not raw JSON.
