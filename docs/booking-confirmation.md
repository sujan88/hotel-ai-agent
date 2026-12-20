# Booking confirmation

The AI can call `prepareReservation` to validate guest/payment information and save an immutable five-minute draft. It cannot execute a booking. After the chat stream ends, the browser calls `GET /api/bookings/pending` using the same conversation (`caller`), environment and property selection. This returns a structured review and a 256-bit random token directly to the browser; the tool response contains only a draft ID and status.

The review card displays guest/address/contact details, payment last four digits, property/room/rate, dates, guests, currency, room subtotal, returned taxes/fees, deposit and cancellation terms. The Confirm booking button sends `POST /api/bookings/{draftId}/confirm` with `{"confirmationToken":"..."}` and the header `X-Booking-Action: booking-confirmation`. Tokens never appear in URLs or model messages. Model HTML is restricted to presentation tags with no active content or controls.

The token does not hold inventory or lock hotel prices; CRS must validate the supplied rate/terms when executing the reservation.

The database stores only the confirmation token's SHA-256 hash. The confirmation handler validates session ownership, draft revision, selected player, expiry and token before atomically claiming the draft. It constructs the downstream request entirely from saved data. A new availability quote, room/rate selection, player change, or replacement draft invalidates earlier approval. Environment and property selections have separate scopes. Changing the UI selection removes its review card; another context cannot submit that token.

## Running locally

Authentication is required by default for loyalty chat and booking endpoints. The hosting application must establish `HttpServletRequest.getUserPrincipal()` (for example through a Spring Security/SSO integration). A caller query parameter is only a conversation selector, not an account identity. Player and property entitlements remain the responsibility of that integration; this sandbox does not supply an identity provider or role directory.

For an isolated local mock demo, explicitly set:

```sh
APP_BOOKING_ALLOW_ANONYMOUS_DEMO=true mvn spring-boot:run -Dspring-boot.run.arguments="--app.loyalty.gateway=mock"
```

Demo mode uses a server-created HTTP session to isolate browsers; it is not authentication. The existing application still requires its normal model and other startup configuration. Never enable anonymous demo mode on a shared QA/UAT or production deployment.

## Duplicate submission and unknown outcomes

The `booking_confirmation` table uses the application's primary JDBC datasource. Pending drafts contain guest and tokenized payment/loyalty references needed for the final request. Restrict database access accordingly. Expired pending rows are removed when another draft is prepared. Payloads are cleared when execution is claimed; result records retain reservation details for idempotent responses.

A repeated confirmation of a successful draft returns the saved result without calling CRS again. Concurrent attempts see a conflict while the first is processing. Any downstream failure is conservatively marked `UNKNOWN`, since the existing CRS client combines transport failures and business rejections in the same failure result. An interrupted process can leave `PROCESSING`. Both states block further preparation in that conversation. Check CRS reservations before retrying; no automatic retry occurs.

Reconciliation is an operator task: verify the actual CRS outcome by reservation lookup and the draft's recorded request context from your controlled logs/business records. After verifying and resolving the outcome, an operator can mark that row `RECONCILED` in the database to unblock new drafts. Never reset an uncertain row to `PENDING`; its payment payload has been removed. This change does not add an automatic reconciliation service or claim exactly-once execution across the external CRS system.

Search/player state remains process-local. Pending drafts fail closed after a restart because their current selection/revision no longer exists. Successful confirmation results and processing/unknown records remain durable in the configured file-backed H2 database. Multi-instance operation requires shared search/session state before deployment.

## Validation

Run `mvn test`. Confirmation tests use an isolated in-memory H2 database and a fake gateway, never a live system. They cover server scope isolation, authentication, token validation/expiry, draft changes, immutable payloads, concurrent requests, successful replay, unknown outcomes and restart behavior. Existing mock gateway and tool evaluation tests also run.

## Chat-memory schema compatibility

Server-scoped conversation IDs contain 64 hexadecimal characters. On startup,
`HotelAiChatMemoryRepository.initSchema()` creates or upgrades the chat-memory
`conversation_id` column to `VARCHAR(128)`. This preserves existing messages and
is safe to run on subsequent restarts. Restart the application after updating the
code so the migration runs; deleting the H2 database is unnecessary.

## No pending booking

`GET /api/bookings/pending` returns HTTP 204 when no draft exists. The browser skips JSON parsing for this response and tolerates empty HTTP 200 responses from older server versions. Booking review failures are reported separately from successful chat replies. Run the browser-logic regression tests with `node --test src/test/js/booking-review.test.cjs`.

## Payment method
The card never goes through the chat, and `prepareReservation` no longer takes payment details from the AI model.
1. The page's **Add payment method** button opens a form. The tokenizer named in `app.payment.tokenizer` turns the card into a token in the browser, then the number is wiped.
2. The browser sends only the token, the last four digits and the expiry to `POST /api/payment-methods`. The server keeps them in memory for 15 minutes under the same server-derived scope as the booking session, and never returns the token.
3. `prepareReservation` reads that method from the store. With none, it returns `PAYMENT_METHOD_REQUIRED` and the model tells the user to click the button.
4. A successful confirmation clears the stored method. A second booking needs a new one.

A card number typed into the chat is refused by the input guardrail before it reaches the model, the chat memory or the logs. A token that is itself a valid card number is refused by the endpoint.

`app.payment.tokenizer` values: `none` (default, payment capture off), `mock` (a local test tokenizer in the page that makes fake `mock_` tokens; set `PAYMENT_TOKENIZER=mock`), or the name of a real provider's adapter. The provider adapter is not written yet: it needs the provider's browser SDK (hosted card fields) returning `{token, last4, expMonth, expYear}`. Against a real CRS environment a `mock_` token will be rejected by CRS at confirmation.

## Confirmed booking summary
When the browser's confirm request succeeds, the page replaces the review card with a "Booking confirmed" card built from what CRS returned: confirmation code, status, property, room, stay dates, check-in and check-out times, guests, guest name, email, total, deposit due and policy text, plus the payment card's last four digits from the reviewed draft. Lines CRS left empty are left out. All values are shown as text. The card stays in the chat; the next message does not remove it. Tests: `src/test/js/booking-confirmed.test.cjs` (`node --test src/test/js/booking-review.test.cjs src/test/js/booking-confirmed.test.cjs`).

