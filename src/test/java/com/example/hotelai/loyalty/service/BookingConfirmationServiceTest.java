package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.controller.BookingConfirmationController;
import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BookingConfirmationServiceTest {
    private final BookingSessionStore bookings = new BookingSessionStore();
    private final LoyaltyTokenSession players = new LoyaltyTokenSession();
    // LoyaltyEnvSelector is LOCAL-only (every label resolves to localhost), so the base URL can't show
    // which env a booking ran under. Record the label instead: confirmation must apply the env saved on
    // the draft while it calls the gateway, and clear it afterwards.
    private final ThreadLocal<String> appliedEnv = new ThreadLocal<>();
    private final LoyaltyEnvSelector environments = new LoyaltyEnvSelector() {
        @Override public void set(String envLabel) { appliedEnv.set(envLabel); super.set(envLabel); }
        @Override public void clear() { appliedEnv.remove(); super.clear(); }
    };
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final AtomicInteger calls = new AtomicInteger();
    private final MutableClock clock = new MutableClock();
    private JdbcTemplate jdbc;
    private BookingConfirmationService service;
    private volatile boolean timeout;
    private volatile boolean refuse;
    private volatile boolean lookupFails;
    private final AtomicInteger lookupFailuresLeft = new AtomicInteger();
    private final List<ReservationSummary> existing = new CopyOnWriteArrayList<>();
    private final List<ReservationSummary> appearAfterTimeout = new CopyOnWriteArrayList<>();
    private static ReservationSummary res(String code) {
        return new ReservationSummary("9" + code.length(), code, null, "Confirmed", "HOTEL", "Hotel", "01-01-27", "01-02-27",
                "Ava", "Reynolds", "ava@example.com", null, null, null, null, "KING", null, null, null, null, null);
    }
    private volatile CountDownLatch entered;
    private volatile CountDownLatch release;
    private volatile Object[] submitted;
    private final ReservationGuestInfo guest = new ReservationGuestInfo("Ava", "Reynolds", "US", "NV", "89101", "5550001", "1 Main St", null);
    private final ReservationBillingDetails billing = new ReservationBillingDetails("1234", "payment-reference", "12", "2035");
    private LoyaltyGateway gateway;

    @BeforeEach void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        // A small fake exercises the real persistence/claim path without a live CRS call or agent attachment.
        gateway = (LoyaltyGateway) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{LoyaltyGateway.class}, (proxy, method, args) -> {
            if (method.getName().equals("lookupReservations")) {
                return lookupFails || lookupFailuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? ReservationLookupResult.failure("lookup down")
                        : new ReservationLookupResult(true, "ok", new ArrayList<>(existing));
            }
            if (!method.getName().equals("createReservation")) throw new UnsupportedOperationException(method.getName());
            calls.incrementAndGet(); submitted = args;
            assertEquals("QA2", appliedEnv.get());
            if (entered != null) { entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); }
            if (refuse) return NewReservationResult.rejected("CRS refused the booking");
            if (timeout) { existing.addAll(appearAfterTimeout); return NewReservationResult.failure("API call failed: timeout"); }
            return new NewReservationResult(true,"Booked","CONF123",null,123L,"Reserved","HOTEL","Hotel","King",
                    "2027-01-01","2027-01-02","15:00","11:00",2,0,"Ava","Reynolds","ava@example.com",110,0,"Flexible");
        });
        service = new BookingConfirmationService(jdbc, mapper, bookings, players, gateway, environments, clock);
        selection("owner");
    }
    private void selection(String owner) {
        players.put(owner, "player-A", "loyalty-token");
        bookings.startOrRefresh(owner,"HOTEL",null,"2027-01-01","2027-01-02",2,0);
        bookings.cacheRateMetadata(owner,"KING","BAR","USD",null);
        bookings.selectRoom(owner,"KING","BAR",null, new ArrayList<>(List.of(new TaxNightlyRate("2027-01-01",100,false))),
                new TaxAndPolicyResult(true,"OK","HOTEL","KING","2027-01-01","2027-01-02",0,"AMOUNT",new ArrayList<>(),"FLEX","Flexible","15:00","11:00",true,10));
    }
    private BookingConfirmationService.Review prepare() {
        var prepared = service.prepare("owner","QA2",guest,billing,"ava@example.com");
        assertTrue(prepared.success(), prepared.message());
        assertNull(jdbc.queryForObject("SELECT token_hash FROM booking_confirmation WHERE id = ?", String.class, prepared.draftId()));
        return service.review("owner");
    }
    private void rejected(HttpStatus status, Runnable action) {
        var ex = assertThrows(ResponseStatusException.class, action::run);
        assertEquals(status,ex.getStatusCode());
    }
    @Test void confirmationBooksExactSnapshotAndReplaysSavedResult() {
        var review = prepare();
        assertEquals("USD",review.currency());
        assertNotEquals(review.confirmationToken(),jdbc.queryForObject("SELECT token_hash FROM booking_confirmation",String.class));
        bookings.get("owner").selectedNightlyRates.clear(); // Snapshot is independent of mutable search data.
        var result = service.confirm("owner",review.draftId(),review.confirmationToken());
        assertTrue(result.success());
        assertEquals("KING", submitted[7]);
        assertEquals(List.of(new TaxNightlyRate("2027-01-01",100,false)), submitted[9]);
        assertEquals(result,service.confirm("owner",review.draftId(),review.confirmationToken()));
        assertEquals(1,calls.get());
        assertNull(bookings.get("owner"));
        assertNull(jdbc.queryForObject("SELECT payload FROM booking_confirmation",String.class));
        assertNull(appliedEnv.get());
    }
    @Test void aiToolOnlyPreparesAndNeverReceivesConfirmationToken() throws Exception {
        var payments = new com.example.hotelai.payment.PaymentMethodStore();
        payments.put("owner", new com.example.hotelai.payment.PaymentMethod("payment-reference","1234","12","2035"));
        var tools = new com.example.hotelai.loyalty.tool.LoyaltyConciergeTools(gateway,players,environments,bookings,service,payments);
        var context = new org.springframework.ai.chat.model.ToolContext(Map.of("callerId","owner","env","QA2"));
        var prepared = tools.prepareReservation(guest,"ava@example.com",context);
        assertTrue(prepared.success()); assertEquals(0,calls.get());
        var review = service.review("owner");
        assertFalse(mapper.writeValueAsString(prepared).contains(review.confirmationToken()));
        var names = Arrays.stream(tools.getClass().getMethods())
                .map(m -> m.getAnnotation(org.springframework.ai.tool.annotation.Tool.class)).filter(Objects::nonNull)
                .map(org.springframework.ai.tool.annotation.Tool::name).toList();
        assertTrue(names.contains("prepareReservation")); assertFalse(names.contains("createReservation"));
    }
    @Test void toolAsksForAPaymentMethodWhenNoneWasAddedAndNeverPreparesADraft() {
        selection("owner");
        var payments = new com.example.hotelai.payment.PaymentMethodStore();   // empty
        var tools = new com.example.hotelai.loyalty.tool.LoyaltyConciergeTools(gateway,players,environments,bookings,service,payments);
        var context = new org.springframework.ai.chat.model.ToolContext(Map.of("callerId","owner","env","QA2"));

        var prepared = tools.prepareReservation(guest,"ava@example.com",context);

        assertFalse(prepared.success());
        assertTrue(prepared.message().startsWith("PAYMENT_METHOD_REQUIRED"), prepared.message());
        assertNull(prepared.draftId());
        assertNull(service.review("owner"));
    }
    @Test void aSuccessfulConfirmationClearsTheStoredPaymentMethodButAFailedOneDoesNot() throws Exception {
        var identity = new BookingRequestIdentity(false);
        var request = new MockHttpServletRequest(); request.setUserPrincipal(() -> "agent-A");
        var session = new MockHttpSession(); request.setSession(session);
        String owner = identity.scope(request,"conversation","QA2",null); selection(owner);
        var payments = new com.example.hotelai.payment.PaymentMethodStore();
        payments.put(owner, new com.example.hotelai.payment.PaymentMethod("payment-reference","1234","12","2035"));
        var prepared = service.prepare(owner,"QA2",guest,billing,"ava@example.com");
        var review = service.review(owner);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BookingConfirmationController(service,identity,payments)).build();
        String path = "/api/bookings/" + prepared.draftId() + "/confirm?caller=conversation&env=QA2";

        mvc.perform(post(path).session(session).principal(() -> "agent-A").header("X-Booking-Action","booking-confirmation")
                .contentType("application/json").content("{\"confirmationToken\":\"wrong\"}"))
                .andExpect(status().isForbidden());
        assertTrue(payments.get(owner).isPresent(), "a refused confirmation must keep the payment method");

        mvc.perform(post(path).session(session).principal(() -> "agent-A").header("X-Booking-Action","booking-confirmation")
                .contentType("application/json").content("{\"confirmationToken\":\"" + review.confirmationToken() + "\"}"))
                .andExpect(status().isOk());
        assertTrue(payments.get(owner).isEmpty(), "the payment method belongs to one booking");
    }
    @Test void missingWrongAndOtherOwnersTokensNeverBook() {
        var review = prepare();
        rejected(HttpStatus.FORBIDDEN, () -> service.confirm("owner",review.draftId(),null));
        rejected(HttpStatus.FORBIDDEN, () -> service.confirm("owner",review.draftId(),"invented"));
        rejected(HttpStatus.NOT_FOUND, () -> service.confirm("other-owner",review.draftId(),review.confirmationToken()));
        assertEquals(0,calls.get());
    }
    @Test void expiredTokenNeverBooks() {
        var review = prepare(); clock.instant = clock.instant.plusSeconds(300);
        rejected(HttpStatus.GONE, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
        assertEquals(0,calls.get());
    }
    @Test void newQuoteRoomOrPlayerInvalidatesDraft() {
        var review = prepare(); selection("owner");
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
        var second = prepare(); players.put("owner","player-B","other-token");
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",second.draftId(),second.confirmationToken()));
        assertEquals(0,calls.get());
    }
    @Test void changedGuestOrPaymentRequiresNewDraft() {
        var old = prepare();
        var prepared = service.prepare("owner","QA2",guest,new ReservationBillingDetails("9999","different-reference","12","2035"),"new@example.com");
        assertTrue(prepared.success());
        rejected(HttpStatus.NOT_FOUND, () -> service.confirm("owner",old.draftId(),old.confirmationToken()));
        var latest = service.review("owner");
        assertEquals("9999",latest.cardLastFour()); assertEquals("new@example.com",latest.email());
    }
    @Test void simultaneousConfirmationsOnlyCallGatewayOnce() throws Exception {
        var review = prepare(); entered = new CountDownLatch(1); release = new CountDownLatch(1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> service.confirm("owner",review.draftId(),review.confirmationToken()));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
            release.countDown(); assertTrue(first.get(5,TimeUnit.SECONDS).success());
            assertEquals(1,calls.get());
        } finally { release.countDown(); executor.shutdownNow(); }
    }
    @Test void unknownOutcomeBlocksRetriesEvenAfterServiceRestart() {
        var review = prepare(); timeout = true;
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
        service = new BookingConfirmationService(jdbc,mapper,bookings,players,gateway,environments,clock);
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
        assertFalse(service.prepare("owner","QA2",guest,billing,"ava@example.com").success());
        assertEquals(1,calls.get());
    }
    @Test void pendingDraftCannotBeUsedAfterSearchStateIsLostOnRestart() {
        var review = prepare();
        service = new BookingConfirmationService(jdbc,mapper,new BookingSessionStore(),new LoyaltyTokenSession(),gateway,environments,clock);
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner",review.draftId(),review.confirmationToken()));
        assertEquals(0,calls.get());
    }
    @Test void invalidPaymentAndInconsistentQuoteAreRejectedBeforeIssuingDraft() {
        assertFalse(service.prepare("owner","QA2",guest,new ReservationBillingDetails("4111111111111111","token","12","2035"),"a@b.com").success());
        assertFalse(service.prepare("owner","QA2",guest,new ReservationBillingDetails("1234","token","13","2035"),"a@b.com").success());
        assertFalse(service.prepare("owner","QA2",guest,new ReservationBillingDetails("1234","token","12","2020"),"a@b.com").success());
        bookings.get("owner").arrivalDate = "2027-02-01";
        assertFalse(service.prepare("owner","QA2",guest,billing,"a@b.com").success());
        assertEquals(0,calls.get());
    }
    @Test void noPendingBookingReturnsNoContentInsteadOfAnEmptyJsonResponse() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(
                new BookingConfirmationController(service, new BookingRequestIdentity(false))).build();
        mvc.perform(get("/api/bookings/pending?caller=conversation&env=QA2")
                        .principal(() -> "agent-A").session(new MockHttpSession()))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
        assertEquals(0, calls.get());
    }

    @Test void browserEndpointRequiresIdentityHeaderAndTokenAndIgnoresReplacementPrices() throws Exception {
        var identity = new BookingRequestIdentity(false);
        var request = new MockHttpServletRequest();
        request.setUserPrincipal(() -> "agent-A");
        var session = new MockHttpSession(); request.setSession(session);
        String owner = identity.scope(request,"conversation","QA2",null); selection(owner);
        var prepared = service.prepare(owner,"QA2",guest,billing,"ava@example.com");
        var review = service.review(owner);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BookingConfirmationController(service,identity)).build();
        String path = "/api/bookings/" + prepared.draftId() + "/confirm?caller=conversation&env=QA2";
        mvc.perform(post(path).session(session).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).session(session).header("X-Booking-Action","booking-confirmation").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).session(session).principal(() -> "agent-A").header("X-Booking-Action","booking-confirmation").contentType("application/json")
                .content("{\"confirmationToken\":\"" + review.confirmationToken() + "\",\"totalAmount\":1,\"roomCode\":\"OTHER\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));
        assertEquals("KING",submitted[7]); assertEquals(1,calls.get());
    }
    @Test void identityRequiresAuthenticationAndSeparatesSessionsConversationsAndEnvironments() {
        var identity = new BookingRequestIdentity(false); var a = new MockHttpServletRequest();
        rejected(HttpStatus.UNAUTHORIZED, () -> identity.scope(a,"c","QA2",null));
        a.setUserPrincipal(() -> "agent-A");
        String scope = identity.scope(a,"c","QA2",null);
        assertNotEquals(scope,identity.scope(a,"other","QA2",null));
        assertNotEquals(scope,identity.scope(a,"c","UAT",null));
        var b = new MockHttpServletRequest(); b.setUserPrincipal(() -> "agent-A");
        assertNotEquals(scope,identity.scope(b,"c","QA2",null));
        assertNotNull(new BookingRequestIdentity(true).scope(new MockHttpServletRequest(),"c","QA2",null));
    }
    private static class MutableClock extends Clock {
        Instant instant = Instant.parse("2026-10-20T12:00:00Z");
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return instant; }
    }

    @Test void definiteRefusalReleasesTheHoldAndAllowsANewDraft() {
        var audit = new BookingAuditLog(jdbc, (io.micrometer.core.instrument.MeterRegistry) null);
        service.setAuditLog(audit);
        var review = prepare();
        refuse = true;
        rejected(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.confirm("owner", review.draftId(), review.confirmationToken()));
        assertEquals("FAILED", service.statusOf("owner", review.draftId()));
        assertNotNull(bookings.get("owner"), "the room selection must survive so the guest can retry");
        // The spent draft cannot be replayed, and a new draft can be prepared right away.
        rejected(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.confirm("owner", review.draftId(), review.confirmationToken()));
        refuse = false;
        var again = service.prepare("owner", "QA2", guest, billing, "ava@example.com");
        assertTrue(again.success(), again.message());
        assertEquals(1, calls.get());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM booking_audit WHERE state = 'FAILED' AND http_status = 422", Integer.class));
    }
    @Test void unknownOutcomeBlocksANewDraftWithAStableCode() {
        var review = prepare();
        timeout = true;
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner", review.draftId(), review.confirmationToken()));
        assertEquals("UNKNOWN", service.statusOf("owner", review.draftId()));
        var again = service.prepare("owner", "QA2", guest, billing, "ava@example.com");
        assertFalse(again.success());
        assertTrue(again.message().startsWith("BOOKING_ATTEMPT_UNRESOLVED"), again.message());
    }
    @Test void auditRowsHoldNoTokenOrGuestData() {
        service.setAuditLog(new BookingAuditLog(jdbc, (io.micrometer.core.instrument.MeterRegistry) null));
        var review = prepare();
        service.confirm("owner", review.draftId(), review.confirmationToken());
        rejected(HttpStatus.FORBIDDEN, () -> service.confirm("owner", review.draftId(), "wrong-token"));
        var rows = jdbc.queryForList("SELECT * FROM booking_audit ORDER BY id");
        assertEquals(2, rows.size());
        assertEquals(200, rows.get(0).get("HTTP_STATUS"));
        assertEquals("SUCCEEDED", rows.get(0).get("STATE"));
        assertEquals(403, rows.get(1).get("HTTP_STATUS"));
        String dump = rows.toString();
        assertFalse(dump.contains(review.confirmationToken()));
        assertFalse(dump.contains("Reynolds"));
        assertFalse(dump.contains("payment-reference"));
    }

    private BookingConfirmationService.Review unknownAttempt() {
        var review = prepare();
        timeout = true;
        rejected(HttpStatus.CONFLICT, () -> service.confirm("owner", review.draftId(), review.confirmationToken()));
        return review;
    }
    @Test void reconcileLinksTheSingleNewReservationAndSettlesTheDraft() {
        existing.add(res("OLD"));
        appearAfterTimeout.add(res("CEN9999"));
        var review = unknownAttempt();
        var out = service.reconcile("owner", review.draftId());
        assertEquals("BOOKED", out.outcome());
        assertEquals("CEN9999", out.result().confirmationCode());
        assertEquals("2027-01-01", out.result().arrivalDate());
        assertEquals("SUCCEEDED", service.statusOf("owner", review.draftId()));
        assertNull(bookings.get("owner"), "the room selection is spent once the booking is linked");
        assertNull(jdbc.queryForObject("SELECT recon FROM booking_confirmation WHERE id = ?", String.class, review.draftId()));
        assertEquals("BOOKED", service.reconcile("owner", review.draftId()).outcome()); // idempotent
        assertEquals(1, calls.get());
    }
    @Test void anOlderIdenticalBookingIsNotMistakenForTheAttempt() {
        existing.add(res("OLD"));
        var review = unknownAttempt();
        assertEquals("NOT_FOUND", service.reconcile("owner", review.draftId()).outcome());
        assertEquals("UNKNOWN", service.statusOf("owner", review.draftId()));
    }
    @Test void releaseAfterNothingFoundAllowsANewDraft() {
        var review = unknownAttempt();
        assertEquals("NOT_FOUND", service.reconcile("owner", review.draftId()).outcome());
        assertFalse(service.prepare("owner", "QA2", guest, billing, "ava@example.com").success());
        service.release("owner", review.draftId());
        assertEquals("FAILED", service.statusOf("owner", review.draftId()));
        assertTrue(service.prepare("owner", "QA2", guest, billing, "ava@example.com").success());
        assertNull(jdbc.queryForObject("SELECT recon FROM booking_confirmation WHERE id = ?", String.class, review.draftId()));
        rejected(HttpStatus.CONFLICT, () -> service.release("owner", review.draftId())); // only UNKNOWN can be released
    }
    @Test void severalNewReservationsNeedAPerson() {
        appearAfterTimeout.add(res("A1")); appearAfterTimeout.add(res("B22"));
        var review = unknownAttempt();
        assertEquals("AMBIGUOUS", service.reconcile("owner", review.draftId()).outcome());
        assertEquals("UNKNOWN", service.statusOf("owner", review.draftId()));
    }
    @Test void failedBaselineStillBooksButCannotBeCheckedAutomatically() {
        lookupFails = true;
        var review = unknownAttempt();
        assertEquals(1, calls.get(), "a failed baseline must not stop the booking");
        assertEquals("UNAVAILABLE", service.reconcile("owner", review.draftId()).outcome());
        lookupFails = false;
        assertEquals("UNAVAILABLE", service.reconcile("owner", review.draftId()).outcome());
    }
    @Test void aSlowFirstSearchAfterColdStartIsRetriedSoTheBaselineSurvives() {
        lookupFailuresLeft.set(1); // the first baseline search fails, as a cold CRS can make it
        appearAfterTimeout.add(res("CEN7777"));
        var review = unknownAttempt();
        var out = service.reconcile("owner", review.draftId());
        assertEquals("BOOKED", out.outcome());
        assertEquals("CEN7777", out.result().confirmationCode());
    }
    @Test void aDifferentScopeCannotReconcileOrReleaseADraft() {
        var review = unknownAttempt();
        rejected(HttpStatus.NOT_FOUND, () -> service.reconcile("intruder", review.draftId()));
        rejected(HttpStatus.CONFLICT, () -> service.release("intruder", review.draftId()));
        assertEquals("UNKNOWN", service.statusOf("owner", review.draftId()));
    }
    @Test void reconcileRefusesDraftsThatWereNeverUnknown() {
        var review = prepare();
        rejected(HttpStatus.CONFLICT, () -> service.reconcile("owner", review.draftId()));
    }
}
