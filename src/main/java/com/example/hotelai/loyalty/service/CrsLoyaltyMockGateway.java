package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import com.example.hotelai.loyalty.model.LoyaltyModels.AvailableRoomSummary;
import com.example.hotelai.loyalty.model.LoyaltyModels.NightlyRateSummary;
import com.example.hotelai.loyalty.model.LoyaltyModels.RatePlanSummary;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory mock implementation of {@link LoyaltyGateway} — the DEFAULT.
 * Active unless app.loyalty.gateway=qa.
 *
 * Method bodies stand in for a real CRS loyalty service.
 * Offer statuses use the real API vocabulary ("Active"/"Inactive"/"Redeemed").
 */
@Service
@ConditionalOnProperty(name = "app.loyalty.gateway", havingValue = "mock", matchIfMissing = true)
public class CrsLoyaltyMockGateway implements LoyaltyGateway {

    private static final Logger log = LoggerFactory.getLogger(CrsLoyaltyMockGateway.class);

    private final List<PlayerInfo> players = new ArrayList<>();
    private final ConcurrentHashMap<String, List<OfferDetail>> offersByToken = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> pointsLedger = new ConcurrentHashMap<>();

    public CrsLoyaltyMockGateway() {
        seed();
        log.info("LoyaltyGateway = MOCK (in-memory). Set app.loyalty.gateway=qa for live QA data.");
    }

    @Override
    public Optional<PlayerInfo> getPlayerInfo(String callerId, String propertyCodes, String playerTokenId) {
        log.info("getPlayerInfo caller={} props={} token={}", callerId, propertyCodes, playerTokenId);
        return players.stream()
                .filter(p -> (playerTokenId != null && p.playerTokenId().equalsIgnoreCase(playerTokenId))
                        || p.accountId().equalsIgnoreCase(callerId)
                        || p.playerTokenId().equalsIgnoreCase(callerId))
                .map(p -> new PlayerInfo(p.accountId(), p.playerTokenId(), p.displayName(), p.tierCode(),
                        pointsLedger.getOrDefault(p.playerTokenId(), p.pointsBalance()), p.homePropertyCode(),
                        p.previousTier(), p.segment(), p.host(), p.email(),
                        p.firstName(), p.lastName(), p.addressLine1(), p.addressLine2(),
                        p.country(), p.state(), p.zipCode(), p.phoneNumber()))
                .findFirst();
    }

    @Override
    public List<PlayerSummary> searchPlayers(String firstName, String lastName, String email,
                                             String dateOfBirth, String propertyCodes) {
        String f = firstName == null ? "" : firstName.trim().toLowerCase();
        log.info("searchPlayers firstName={} lastName={} email={} dob={}", firstName, lastName, email, dateOfBirth);
        // Simple mock match: by first initial of firstName, else return all candidates.
        return players.stream()
                .filter(p -> f.isBlank() || p.displayName().toLowerCase().startsWith(f.substring(0, 1)))
                .map(p -> new PlayerSummary(p.accountId(), p.displayName(), "",
                        p.homePropertyCode(), "", p.tierCode()))
                .toList();
    }

    @Override
    public List<OfferDetail> getOfferInfo(String callerId, String playerTokenId, String propertyCodes) {
        log.info("getOfferInfo caller={} token={} props={}", callerId, playerTokenId, propertyCodes);
        if (playerTokenId == null || playerTokenId.isBlank()) {
            return List.of();
        }
        return offersByToken.getOrDefault(playerTokenId, List.of());
    }

    @Override
    public EligibilityResult checkEligibility(String callerId, String playerTokenId, String propertyCodes, String offerCode) {
        Optional<PlayerInfo> player = players.stream()
                .filter(p -> p.playerTokenId().equalsIgnoreCase(playerTokenId)).findFirst();
        Optional<OfferDetail> offer = getOfferInfo(callerId, playerTokenId, propertyCodes).stream()
                .filter(o -> o.offerCode().equalsIgnoreCase(offerCode)).findFirst();

        if (player.isEmpty()) {
            return new EligibilityResult(offerCode, false, "UNKNOWN_PLAYER", 0, 0);
        }
        long balance = pointsLedger.getOrDefault(playerTokenId, player.get().pointsBalance());
        if (offer.isEmpty()) {
            return new EligibilityResult(offerCode, false, "OFFER_NOT_FOUND", 0, balance);
        }
        OfferDetail o = offer.get();
        if ("Redeemed".equalsIgnoreCase(o.offerStatus())) {
            return new EligibilityResult(offerCode, false, "ALREADY_REDEEMED", o.pointsCost(), balance);
        }
        if (!"Active".equalsIgnoreCase(o.offerStatus())) {
            return new EligibilityResult(offerCode, false, "NOT_ACTIVE", o.pointsCost(), balance);
        }
        if (!"ALL".equalsIgnoreCase(o.eligibleTier()) && !o.eligibleTier().equalsIgnoreCase(player.get().tierCode())) {
            return new EligibilityResult(offerCode, false, "WRONG_TIER", o.pointsCost(), balance);
        }
        if (balance < o.pointsCost()) {
            return new EligibilityResult(offerCode, false, "INSUFFICIENT_POINTS", o.pointsCost(), balance);
        }
        return new EligibilityResult(offerCode, true, "ELIGIBLE", o.pointsCost(), balance);
    }

    @Override
    public AvailabilityResult checkAvailability(String callerId, String playerTokenId, String propertyCode,
                                                String offerCode, String arrivalDate, String departureDate,
                                                int numberOfAdults, int numberOfChildren) {
        String prop = (propertyCode == null || propertyCode.isBlank()) ? "CDZ-LV"
                : (propertyCode.contains(",") ? propertyCode.split(",")[0].trim() : propertyCode.trim());
        // Mock: two rooms, each with a rate plan carrying the requested offerCode.
        List<NightlyRateSummary> nights = mockNights(arrivalDate, departureDate);
        RatePlanSummary plan = new RatePlanSummary("LOYALTY", "Loyalty Offer",
                offerCode, "Loyalty Offer Rate",
                nights.stream().mapToDouble(NightlyRateSummary::rate).sum(),
                nights.stream().mapToDouble(NightlyRateSummary::rate).average().orElse(0),
                "USD", 5, true, false, nights);
        List<AvailableRoomSummary> matched = List.of(
                new AvailableRoomSummary("STD-KNG", "Standard King", "Standard", 4, List.of(plan)),
                new AvailableRoomSummary("TWR-VW", "Casino Tower View", "Tower", 4,
                        List.of(new RatePlanSummary("LOYALTY", "Loyalty Offer",
                                offerCode, "Loyalty Offer Rate",
                                mockNights(arrivalDate, departureDate).stream().mapToDouble(NightlyRateSummary::rate).sum() + 210,
                                mockNights(arrivalDate, departureDate).stream().mapToDouble(NightlyRateSummary::rate).average().orElse(0) + 70,
                                "USD", 3, true, false,
                                mockNights(arrivalDate, departureDate, 70)))));
        log.info("checkAvailability (mock) prop={} offer={} {}->{} adults={} children={}",
                prop, offerCode, arrivalDate, departureDate, numberOfAdults, numberOfChildren);
        return new AvailabilityResult(true, "OK (mock)", prop, offerCode,
                arrivalDate, departureDate, true, matched, List.of());
    }

    @Override
    public AvailabilityResult checkPublicAvailability(String propertyCode, String arrivalDate, String departureDate,
                                                      int numberOfAdults, int numberOfChildren) {
        String prop = (propertyCode == null || propertyCode.isBlank()) ? "CDZ-LV"
                : (propertyCode.contains(",") ? propertyCode.split(",")[0].trim() : propertyCode.trim());
        // Mock: public (BAR) rates — no offerCode.
        List<NightlyRateSummary> nights = mockNights(arrivalDate, departureDate, 30);
        RatePlanSummary bar = new RatePlanSummary("BAR", "Best Available Rate",
                null, null,
                nights.stream().mapToDouble(NightlyRateSummary::rate).sum(),
                nights.stream().mapToDouble(NightlyRateSummary::rate).average().orElse(0),
                "USD", 8, true, false, nights);
        List<AvailableRoomSummary> alts = List.of(
                new AvailableRoomSummary("STD-KNG", "Standard King", "Standard", 4, List.of(bar)),
                new AvailableRoomSummary("TWR-VW", "Casino Tower View", "Tower", 4,
                        List.of(new RatePlanSummary("BAR", "Best Available Rate",
                                null, null,
                                mockNights(arrivalDate, departureDate, 100).stream().mapToDouble(NightlyRateSummary::rate).sum(),
                                mockNights(arrivalDate, departureDate, 100).stream().mapToDouble(NightlyRateSummary::rate).average().orElse(0),
                                "USD", 5, true, false,
                                mockNights(arrivalDate, departureDate, 100)))));
        log.info("checkPublicAvailability (mock) prop={} {}->{} adults={} children={}",
                prop, arrivalDate, departureDate, numberOfAdults, numberOfChildren);
        return new AvailabilityResult(true, "OK (mock, public rates)", prop, null,
                arrivalDate, departureDate, false, List.of(), alts);
    }

    /** Generate mock nightly rates between arrivalDate and departureDate (base + offset). */
    private List<NightlyRateSummary> mockNights(String arrivalDate, String departureDate) {
        return mockNights(arrivalDate, departureDate, 0);
    }

    private List<NightlyRateSummary> mockNights(String arrivalDate, String departureDate, double rateOffset) {
        List<NightlyRateSummary> nights = new ArrayList<>();
        try {
            LocalDate arr = LocalDate.parse(arrivalDate);
            LocalDate dep = LocalDate.parse(departureDate);
            double base = 189.0 + rateOffset;
            for (LocalDate d = arr; d.isBefore(dep); d = d.plusDays(1)) {
                nights.add(new NightlyRateSummary(d.toString(), base, 5, true, true, false));
            }
        } catch (Exception ignored) {
            // Return empty list if dates not parseable.
        }
        return nights;
    }

    @Override
    public OfferRatePlansResult getOfferRatePlans(String playerTokenId, String propertyCodes) {
        String prop = (propertyCodes == null || propertyCodes.isBlank()) ? "CDZ-LV"
                : (propertyCodes.contains(",") ? propertyCodes.split(",")[0].trim() : propertyCodes.trim());
        // Simulated offer→rate-plan mapping (no image links). Replace with real shape after a QA sample.
        String details = "{\"offers\":[" +
                "{\"offerCode\":\"OFF-FREENIGHT\",\"ratePlans\":[{\"ratePlanCode\":\"COMP1\",\"description\":\"Comp Night\",\"nightlyRate\":0.00,\"currency\":\"USD\"}]}," +
                "{\"offerCode\":\"OFF-SPA\",\"ratePlans\":[{\"ratePlanCode\":\"SPAPKG\",\"description\":\"Spa Package\",\"nightlyRate\":75.00,\"currency\":\"USD\"}]}]}";
        log.info("getOfferRatePlans (mock) prop={} token={}", prop, playerTokenId);
        return new OfferRatePlansResult(true, "OK (mock)", prop, details);
    }

    @Override
    public TaxAndPolicyResult getTaxAndPolicyDetails(String propertyCode, String arrivalDate,
                                                     String departureDate, int numberOfAdults,
                                                     List<TaxNightlyRate> nightlyRates,
                                                     String ratePlanCode, String roomCode,
                                                     String playerTokenId, String offerCode) {
        String prop = (propertyCode == null || propertyCode.isBlank()) ? "CDZ-LV"
                : (propertyCode.contains(",") ? propertyCode.split(",")[0].trim() : propertyCode.trim());
        log.info("getTaxAndPolicyDetails (mock) prop={} room={} ratePlan={} {}->{}",
                prop, roomCode, ratePlanCode, arrivalDate, departureDate);

        // Compute base totals from the nightly rates passed in
        double baseTotal  = nightlyRates != null
                ? nightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum()
                : 189.0;
        int nights = nightlyRates != null ? nightlyRates.size() : 1;

        double roomTax    = Math.round(baseTotal * 0.12 * 100.0) / 100.0;
        double resortFee  = Math.round(39.0 * nights * 100.0) / 100.0;
        double totalTax   = roomTax + resortFee;
        double deposit    = Math.round(baseTotal * 0.25 * 100.0) / 100.0;

        List<TaxBreakdownItem> taxes = List.of(
                new TaxBreakdownItem("Room Tax (12%)", "ROOM_TAX",
                        String.format("%.2f", roomTax), false, false),
                new TaxBreakdownItem("Resort Fee", "RESORT_FEE",
                        String.format("%.2f", resortFee), false, false)
        );

        return new TaxAndPolicyResult(
                true, "OK (mock)",
                prop, roomCode, arrivalDate, departureDate,
                deposit, "PERCENT",
                taxes,
                "FLEX24",
                "Free cancellation until 24 hours before arrival. After that, one night's rate is charged.",
                "3:00 PM", "11:00 AM",
                true, totalTax);
    }

    @Override
    public ReservationLookupResult lookupReservations(String propertyCodes,
                                                      String confirmationCode,
                                                      String firstName,
                                                      String lastName,
                                                      String email,
                                                      String arrivalStartDate,
                                                      String arrivalEndDate,
                                                      String departureStartDate,
                                                      String departureEndDate) {
        log.info("lookupReservations (mock) confCode={} name={}/{} arrival={}/{} departure={}/{}",
                confirmationCode, firstName, lastName,
                arrivalStartDate, arrivalEndDate, departureStartDate, departureEndDate);
        String confCode = (confirmationCode != null && !confirmationCode.isBlank())
                ? confirmationCode : "MOCK-RES-001";
        ReservationSummary res = new ReservationSummary(
                "99001",
                confCode,
                null,
                "Confirmed",
                "DEMO1",
                "Example Palace Mock",
                "08-01-26",
                "08-04-26",
                firstName != null ? firstName : "John",
                lastName  != null ? lastName  : "Smith",
                email     != null ? email     : "john.smith@example.com",
                "702-555-0100",
                "Las Vegas",
                "NV",
                "US",
                "KNG",
                "4242",
                "DEMO1AXX",
                "12345678",
                "Gold",
                null);
        return new ReservationLookupResult(true, "1 reservation(s) found (mock)", List.of(res));
    }

    @Override
    public ReservationDetailResult getReservationDetail(String roomResId, String propertyCodes) {
        log.info("getReservationDetail (mock) roomResId={}", roomResId);
        List<ReservationTaxLine> taxes = List.of(
                new ReservationTaxLine("Resort Fee", "RF", 14.99, true),
                new ReservationTaxLine("Occupancy Tax", "OCTX", 10.00, false));
        List<ReservationNightlyCharge> nights = List.of(
                new ReservationNightlyCharge("2026-08-01", "Standard King", "Loyalty Rate", 210.00, 14.99, 10.00),
                new ReservationNightlyCharge("2026-08-02", "Standard King", "Loyalty Rate", 210.00, 14.99, 10.00),
                new ReservationNightlyCharge("2026-08-03", "Standard King", "Loyalty Rate", 210.00, 14.99, 10.00));
        List<ReservationAddon> addons = List.of(
                new ReservationAddon("Breakfast", 10.00, "day_of_week", "PER_PERSON"));
        ReservationDetail detail = new ReservationDetail(
                roomResId != null ? roomResId : "99001",
                "MOCK-CONF-001", null, "Confirmed",
                "DEMO1", "Example Palace Mock",
                "2026-08-01", "2026-08-04",
                2, 0,
                "STD-KNG", "Standard King", "1042",
                "LOYALTY", "Loyalty Rate", "DEMO1AXX", "Example Rewards Offer",
                "John", "Smith",
                "john.smith@example.com", "702-555-0100",
                "Las Vegas", "NV", "89109",
                "12345678", "Gold",
                630.00, 10.00, 745.00,
                taxes, nights,
                "24-Hour Cancellation Policy", "08/01/26 4:00 PM PDT",
                addons,
                "HWEB", "MOCK-MASTER-001", null);
        return new ReservationDetailResult(true, "Reservation detail loaded (mock)", detail);
    }

    @Override
    public NewReservationResult createReservation(
            String propertyCode, String offerCode,
            String arrivalDate, String departureDate,
            int numberOfAdults, int numberOfChildren,
            String policyCode, String roomCode, String ratePlanCode,
            List<TaxNightlyRate> nightlyRates, double taxAmount,
            List<TaxBreakdownItem> taxBreakdown,
            ReservationGuestInfo guestInfo, ReservationBillingDetails billingDetails,
            String primaryEmail, String playerTokenId) {
        String confCode = "MOCK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        double roomTotal = nightlyRates == null ? 0
                : nightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum();
        String fn = guestInfo != null ? guestInfo.firstName() : "Mock";
        String ln = guestInfo != null ? guestInfo.lastName()  : "Guest";
        log.info("createReservation (mock) prop={} room={} {}->{} confCode={}",
                propertyCode, roomCode, arrivalDate, departureDate, confCode);
        double total = roomTotal + taxAmount;
        return new NewReservationResult(true, "Reservation confirmed (mock)",
                confCode, "MOCK-MASTER-" + confCode,
                (long) (Math.random() * 900000 + 100000),
                "Reserved", propertyCode, "Mock Hotel", "Mock Room Type",
                arrivalDate, departureDate, "16:00 pm", "15:00 pm",
                numberOfAdults, numberOfChildren, fn, ln, primaryEmail,
                total, total, "Mock cancellation policy");
    }

    private void flipStatus(String playerTokenId, String offerCode) {
        List<OfferDetail> list = offersByToken.getOrDefault(playerTokenId, List.of());
        List<OfferDetail> updated = list.stream()
                .map(o -> o.offerCode().equalsIgnoreCase(offerCode)
                        ? new OfferDetail(o.offerCode(), o.offerName(), o.offerDescription(), o.startDate(),
                        o.endDate(), "Redeemed", o.propertyCode(), o.pointsCost(), o.eligibleTier())
                        : o)
                .toList();
        offersByToken.put(playerTokenId, new ArrayList<>(updated));
    }

    private void seed() {
        String today = LocalDate.now().toString();
        String later = LocalDate.now().plusMonths(2).toString();

        players.add(new PlayerInfo("1001", "PT-AVA-001",   "Ava R.",   "PLATINUM", 48000, "CDZ-LV", "GOLD",   "4", "Max",  "ava.r@example.com",   "Ava",   "Reynolds", "123 Las Vegas Blvd", "",  "US", "NV", "89101", "702-555-0101"));
        players.add(new PlayerInfo("1002", "PT-MARCO-002", "Marco D.", "GOLD",     15500, "CDZ-AC", "SILVER", "3", "Dana", "marco.d@example.com",  "Marco", "Diaz",    "456 Atlantic Ave",    "",  "US", "NJ", "08401", "609-555-0202"));
        players.add(new PlayerInfo("1003", "PT-PRIYA-003", "Priya N.", "SILVER",    4200, "CDZ-LV", "SILVER", "2", "Lee",  "priya.n@example.com",  "Priya", "Nair",    "789 Fremont St",      "",  "US", "NV", "89101", "702-555-0303"));
        players.forEach(p -> pointsLedger.put(p.playerTokenId(), p.pointsBalance()));

        offersByToken.put("PT-AVA-001", new ArrayList<>(List.of(
                new OfferDetail("OFF-FREENIGHT", "Free Night Stay", "One comp night, Tower category",
                        today, later, "Active", "CDZ-LV", 30000, "PLATINUM"),
                new OfferDetail("OFF-SPA", "Spa Day Pass", "Full-day spa access",
                        today, later, "Active", "CDZ-LV", 5000, "ALL"))));
        offersByToken.put("PT-MARCO-002", new ArrayList<>(List.of(
                new OfferDetail("OFF-DINING", "$100 Dining Credit", "Resort dining credit",
                        today, later, "Active", "CDZ-AC", 8000, "GOLD"),
                new OfferDetail("OFF-FREENIGHT", "Free Night Stay", "Platinum-only comp night",
                        today, later, "Active", "CDZ-AC", 30000, "PLATINUM"))));
        offersByToken.put("PT-PRIYA-003", new ArrayList<>(List.of(
                new OfferDetail("OFF-SPA", "Spa Day Pass", "Full-day spa access",
                        today, later, "Active", "CDZ-LV", 5000, "ALL"))));
        log.info("Seeded {} mock players with offers", players.size());
    }
}
