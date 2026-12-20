# Loyalty Offer Redeem - Architecture Flow

How a loyalty offer is read, cached, and redeemed during reservation, and how a redeem failure rolls back the reservation. Grounded in the CRS loyalty code.

**Key classes:** `GetOfferInfoAPIAdapter` · `CrsLoyaltyResponseS3Cache` · `PlayerDto` / `PlayerMap` · `ReserveOfferHandler` · `ReserveOfferAPIAdapter` · `CreateReservationUtil` · `ReservationService`

---

## Part A — Offer read + cache (getOfferInfo)

```mermaid
flowchart TD
    A["Client calls /getOfferInfo.json"] --> B["CrsLoyaltyController"]
    B --> C["CrsLoyaltyAdapter (route by provider)"]
    C --> D["GetOfferInfoAPIAdapter.execute()"]
    D --> E{"Offers already in<br/>S3 cache?"}
    E -- "Yes" --> F["Load from CrsLoyaltyResponseS3Cache<br/>(API.GET_OFFER)"]
    E -- "No" --> G["getNewGetOfferInfoResponse()<br/>→ getCrsLoyaltyService(cfg).getOfferInfo()"]
    G --> H["External loyalty getOfferInfo API<br/>(LJI / Light & Wonder / eLoyalty / ...)"]
    H --> I["updatePropertyPlayerDtoByOffers()<br/>validate offers by book/stay dates"]
    I --> J["PlayerDto.offerMap<br/>offerRatePlanIds · playerRatePlanIds"]
    J --> K["PlayerMap.updatePlayer()<br/>+ save to CrsLoyaltyResponseS3Cache"]
    F --> L["Return offers to client"]
    K --> L
```

**Notes**
- Two cache layers: **S3** (raw `GetOfferInfoResponse`, keyed by playerTokenId) and **in-memory `PlayerDto`** in `PlayerMap` (offerMap = offerCode → PlayerOffer).
- `getPlayerInfo` auto-fetches offers asynchronously, so offers are usually already cached before booking.

### Which providers use the reserveOffer API

The redeem step routes through `getCrsLoyaltyService(cfg)` (in `AbstractLoyaltyAPIAdapter`), which maps the provider's `LoyaltyProgramType` to a gateway. Not every gateway implements reserveOffer:

| Gateway service | reserveOffer API? | Endpoint / behavior |
|---|---|---|
| `CrsExternalLoyaltyService` (CRS-standard, e.g. LJI) | **Yes** | `POST /reserveOffers` (or a custom path if `isSupportsCustomReserveOffer()`) |
| `AristocratOasisService` | **Yes** | `POST /players/{accountId}/offers/redeem` |
| `LightWonderService` | **Yes** | Light & Wonder redeem endpoint |
| `ELoyaltyService` | **Yes** | eLoyalty redeem endpoint |
| `BoydCRSService` | **No** | logs `"reserveOffers is not supported for BOYD"`, returns `null` |
| `InternalGuestProfileService` | **No** | returns `null // Not supported` |

So the offer redeem flow in Part B applies to `CrsExternalLoyaltyService`, Aristocrat, Light & Wonder, and eLoyalty. **Boyd does not use the reserveOffer API** — Boyd offers are read and cached, but there is no external redeem/void call at reservation time.

---

## Part B — Reserve/redeem during reservation (commit vs rollback)

```mermaid
flowchart TD
    START["User confirms reservation<br/>with selected offer"] --> CTRL["MBS reservation controller"]
    CTRL --> CRU["CreateReservationUtil.createReservation()"]
    CRU --> GATE{"ReserveOfferHandler<br/>.isLoyaltyReserveOfferAPIRequired()?"}

    GATE -- "No (no offer / BRG)" --> PLAIN["reservationService.reserve()"]
    PLAIN --> SAVED["Reservation saved"]

    GATE -- "Yes" --> LOR["createLoyaltyOfferReservation()"]
    LOR --> REDEEM["ReserveOfferHandler.redeemOffer()"]
    REDEEM --> REQ["Build ReserveOffersRequest<br/>(offerId, dates, points)"]
    REQ --> ADP["ReserveOfferAPIAdapter.execute()<br/>→ gateway.reserveOffers()"]
    ADP --> EXT["External reserveOffer API<br/>(redeem the offer)"]
    EXT --> RESULT{"Redeem success?<br/>(all ReserveOffersStatus == success)"}

    RESULT -- "FAIL" --> PERSISTF["persist RoomResLoyaltyOffer<br/>(redeemFailure)"]
    PERSISTF --> COMP1["If partially redeemed →<br/>unReserveOffers() (void)"]
    COMP1 --> THROW["throw RedeemOfferTransactionException"]
    THROW --> NOSAVE["Reservation NOT created<br/>error code → frontend"]

    RESULT -- "SUCCESS" --> PERSISTS["persist RoomResLoyaltyOffer<br/>(redeemSuccess + tranId)"]
    PERSISTS --> RESERVE["reservationService.reserve()"]
    RESERVE --> RESOK{"Reservation<br/>saved OK?"}
    RESOK -- "Yes" --> LINK["updateRoomResLoyaltyOffer(roomResId)<br/>+ update points balance in PlayerMap"]
    LINK --> DONE["Reservation saved & confirmed"]
    RESOK -- "No (exception)" --> COMP2["catch → unReserveOffers()<br/>(compensating void of redeemed offer)"]
    COMP2 --> RETHROW["rethrow → reservation rolled back"]
```

---

## Part C — The saga in words

This is a **manual saga**, not a DB transaction. Order and exceptions are what enforce the "all-or-nothing":

1. **Gate** — `isLoyaltyReserveOfferAPIRequired(...)` decides if a reserveOffer call is needed (offer code present or points redemption; false for BRG).
2. **Redeem first** — `redeemOffer(...)` calls the external `reserveOffer` API **before** the reservation is persisted.
   - **Fail** → throws `RedeemOfferTransactionException`; `reservationService.reserve()` is never called, so the reservation is not created. The failure code is mapped to the frontend response.
   - **Success** → offer redemption is recorded (`RoomResLoyaltyOffer` with `redeemSuccess` + transaction id).
3. **Save reservation** — only after a successful redeem, `reservationService.reserve()` persists the booking.
4. **Link + finalize** — bind the redeemed offers to the new `roomResId` and update the player's points balance in `PlayerMap`.
5. **Compensation (rollback)** — the whole block is wrapped in try/catch. If anything fails **after** a successful redeem (e.g. the reserve step throws), the catch calls `unReserveOffers(...)` to **void the already-redeemed offer**, then rethrows so the reservation does not complete.
6. **Cancellation** — later cancellations call `notifyUnReserveOffers(...)` → `unReserveOffers(...)` to void offers via the external unReserveOffer API.

---

## Call chains (quick reference)

**Read:** `CrsLoyaltyController → CrsLoyaltyAdapter → GetOfferInfoAPIAdapter.execute → getNewGetOfferInfoResponse → gateway.getOfferInfo → external API`; then `updatePropertyPlayerDtoByOffers → PlayerDto + CrsLoyaltyResponseS3Cache`.

**Redeem:** `MBS controller → CreateReservationUtil.createReservation → createLoyaltyOfferReservation → ReserveOfferHandler.redeemOffer → ReserveOfferAPIAdapter.execute → gateway.reserveOffers → external reserveOffer`; then `reservationService.reserve` saves; on failure `RedeemOfferTransactionException` / compensating `unReserveOffers`.

## Success vs failure classification
`ReserveOfferAPIAdapter` marks the response successful only if every `ReserveOffersStatus.success == true` (and point redemption success if requested). Otherwise it maps to internal codes such as `REDEEM_OR_UNREDEEEM_OFFER_FAILED`, `REDEEM_OFFER_AND_POINTS_FAILED`, `REDEEM_POINTS_FAILED`, `RESERVE_OFFER_ID_ALREADY_REDEEMED`, `RESERVE_OFFER_ID_INVALID_EXPIRED`, `RESERVE_OFFER_INSUFFICIENT_POINTS`.
