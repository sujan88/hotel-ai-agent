package com.example.hotelai.loyalty.service;

import com.example.hotelai.loyalty.model.LoyaltyModels.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Live {@link LoyaltyGateway} that calls the QA CRS endpoints, e.g.:
 *   GET /loyalty/crs/getPlayerInfo.json?accountId=1111&propertyCodes=DEMO1&playerTokenId=
 *   GET /loyalty/crs/getOfferInfo.json?accountId=1111&propertyCodes=DEMO1&playerTokenId=<token>
 *
 * Activated with: app.loyalty.gateway=qa
 *
 * Responses are parsed as JsonNode (no brittle DTO classes) and mapped onto the
 * lab records. The two-step flow is real: getPlayerInfo returns a playerTokenId
 * which getOfferInfo then consumes.
 *
 * Notes:
 *  - Player display name is masked before it can reach the LLM (PII safety).
 */
@Service
@ConditionalOnProperty(name = "app.loyalty.gateway", havingValue = "qa")
public class CrsLoyaltyQaClient implements LoyaltyGateway {

    private static final Logger log = LoggerFactory.getLogger(CrsLoyaltyQaClient.class);

    private final LoyaltyEnvSelector envSelector;
    private final String accountId;
    private final String defaultPropertyCodes;
    /** Apply to newReservation only. 0 disables the limit. A timeout there leaves the outcome UNKNOWN. */
    private final int connectTimeoutMs;
    private final int bookingReadTimeoutMs;
    /** Reservation search, also used for the before and after checks around a booking. */
    private final int lookupReadTimeoutMs;

    /** Path prefixes on the loyalty API. Override with app.loyalty.qa.loyalty-path and app.loyalty.qa.booking-path. */
    @Value("${app.loyalty.qa.loyalty-path:/loyalty/crs}")
    private String loyaltyPath = "/loyalty/crs";
    @Value("${app.loyalty.qa.booking-path:/demo}")
    private String bookingPath = "/demo";

    public CrsLoyaltyQaClient(
            LoyaltyEnvSelector envSelector,
            @Value("${app.loyalty.qa.account-id:1111}") String accountId,
            @Value("${app.loyalty.qa.property-codes:DEMO1}") String defaultPropertyCodes,
            @Value("${app.loyalty.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${app.loyalty.booking-read-timeout-ms:10000}") int bookingReadTimeoutMs,
            @Value("${app.loyalty.lookup-read-timeout-ms:30000}") int lookupReadTimeoutMs) {
        this.lookupReadTimeoutMs = lookupReadTimeoutMs;
        this.connectTimeoutMs = connectTimeoutMs;
        this.bookingReadTimeoutMs = bookingReadTimeoutMs;
        this.envSelector = envSelector;
        this.accountId = accountId;
        this.defaultPropertyCodes = defaultPropertyCodes;
        log.info("LoyaltyGateway = QA live (env-selectable base URL), accountId={}, propertyCodes={}",
                accountId, defaultPropertyCodes);
    }

    /** A RestClient bound to the base URL selected for the current request (LOCAL → localhost:9091). */
    private RestClient http() {
        return http(null);
    }
    /** Same client with connect and read timeouts; used for the booking call. */
    private RestClient http(Integer readTimeoutMs) {
        var builder = RestClient.builder();
        if (readTimeoutMs != null) {
            var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Math.max(0, connectTimeoutMs));
            factory.setReadTimeout(Math.max(0, readTimeoutMs));
            builder.requestFactory(factory);
        }
        return builder
                .baseUrl(envSelector.currentBaseUrl())
                .requestInterceptor((req, body, exec) -> {
                    log.info("CRS → GET {}", req.getURI());
                    ClientHttpResponse resp = exec.execute(req, body);
                    // Buffer the body so we can both log it and let RestClient parse it.
                    // Wrapped in try/catch so a read failure never silently breaks the call.
                    try {
                        byte[] bytes = resp.getBody().readAllBytes();
                        String preview = Arrays.stream(new String(bytes, StandardCharsets.UTF_8).split("\n", 6))
                                .limit(5).collect(Collectors.joining("\n"));
                        log.info("CRS ← {} (first 5 lines):\n{}", resp.getStatusCode(), preview);
                        return new ClientHttpResponse() {
                            @Override public HttpHeaders getHeaders()  { return resp.getHeaders(); }
                            @Override public InputStream getBody()     { return new ByteArrayInputStream(bytes); }
                            @Override public HttpStatusCode getStatusCode() throws IOException { return resp.getStatusCode(); }
                            @Override public String getStatusText()    throws IOException { return resp.getStatusText(); }
                            @Override public void close()              { resp.close(); }
                        };
                    } catch (IOException e) {
                        log.warn("CRS ← could not buffer response body for logging: {}", e.getMessage());
                        return resp; // pass original response through unchanged
                    }
                })
                .build();
    }

    @Override
    public Optional<PlayerInfo> getPlayerInfo(String callerId, String propertyCodes, String playerTokenId) {
        String acct = (callerId == null || callerId.isBlank()) ? accountId : callerId;
        String props = orDefault(propertyCodes);
        String token = playerTokenId == null ? "" : playerTokenId;   // empty on first call
        JsonNode root = http().get()
                .uri(uri -> uri.path(loyaltyPath + "/getPlayerInfo.json")
                        .queryParam("accountId", acct)
                        .queryParam("propertyCodes", props)
                        .queryParam("playerTokenId", token)
                        .build())
                .retrieve()
                .body(JsonNode.class);

        log.info("CRS ← getPlayerInfo: success={}, acct={}", isSuccess(root), acct);
        if (!isSuccess(root)) {
            return Optional.empty();
        }
        JsonNode data = root.path("data");
        JsonNode p = data.isArray() && data.size() > 0 ? data.get(0) : data;
        if (p.isMissingNode() || p.isNull()) {
            return Optional.empty();
        }
        JsonNode lp = p.path("loyaltyProfile");
        JsonNode pli = lp.path("propertyLoyaltyInfo").isArray() && lp.path("propertyLoyaltyInfo").size() > 0
                ? lp.path("propertyLoyaltyInfo").get(0) : null;
        String home = pli != null ? pli.path("propertyCode").asText(props) : props;

        // Address fields are nested under p.address (not top-level).
        // zip field is "zip" (not "zipCode"). Phone: prefer businessPhone, fall back to cellPhone.
        JsonNode addr = p.path("address");
        String addressLine1  = addr.path("addressLine1").asText("");
        String addressLine2  = addr.path("addressLine2").asText("");
        String country       = addr.path("country").asText("");      // 2-letter ISO, e.g. "US"
        String state         = addr.path("state").asText("");        // 2-letter, e.g. "NV"
        String zipCode       = addr.path("zip").asText("");          // field name is "zip"
        String businessPhone = p.path("businessPhone").asText("");
        String cellPhone     = p.path("cellPhone").asText("");
        String phoneNumber   = !businessPhone.isBlank() ? businessPhone : cellPhone;

        return Optional.of(new PlayerInfo(
                p.path("accountId").asText(acct),
                p.path("playerTokenId").asText(),
                mask(p.path("firstName").asText(""), p.path("lastName").asText("")),
                lp.path("tierCode").asText(""),
                lp.path("pointsBalance").asLong(0),
                home,
                lp.path("previousTier").asText(""),
                pli != null ? pli.path("segment").asText("") : "",
                pli != null ? pli.path("host").asText("") : "",
                p.path("email").asText(""),
                p.path("firstName").asText(""),
                p.path("lastName").asText(""),
                addressLine1,
                addressLine2,
                country,
                state,
                zipCode,
                phoneNumber));
    }

    @Override
    public List<PlayerSummary> searchPlayers(String firstName, String lastName, String email,
                                             String dateOfBirth, String propertyCodes) {
        String props = orDefault(propertyCodes);
        JsonNode root = http().get()
                .uri(uri -> {
                    uri.path(loyaltyPath + "/getPlayerInfo.json").queryParam("propertyCodes", props);
                    if (notBlank(firstName)) uri.queryParam("firstName", firstName);
                    if (notBlank(lastName)) uri.queryParam("lastName", lastName);
                    if (notBlank(email)) uri.queryParam("email", email);
                    if (notBlank(dateOfBirth)) uri.queryParam("dateOfBirth", dateOfBirth);
                    return uri.build();
                })
                .retrieve()
                .body(JsonNode.class);

        List<PlayerSummary> out = new ArrayList<>();
        log.info("CRS ← searchPlayers: success={}", isSuccess(root));
        if (!isSuccess(root)) {
            return out;
        }
        for (JsonNode p : root.path("data")) {
            out.add(new PlayerSummary(
                    p.path("accountId").asText(""),
                    mask(p.path("firstName").asText(""), p.path("lastName").asText("")),
                    p.path("dateOfBirth").asText(""),
                    p.path("address").path("city").asText(""),
                    p.path("address").path("state").asText(""),
                    p.path("loyaltyProfile").path("tierCode").asText("")));
        }
        return out;
    }

    @Override
    public List<OfferDetail> getOfferInfo(String callerId, String playerTokenId, String propertyCodes) {
        String acct = (callerId == null || callerId.isBlank()) ? accountId : callerId;
        String props = orDefault(propertyCodes);
        JsonNode root = http().get()
                .uri(uri -> uri.path(loyaltyPath + "/getOfferInfo.json")
                        .queryParam("accountId", acct)
                        .queryParam("propertyCodes", props)
                        .queryParam("playerTokenId", playerTokenId)
                        .build())
                .retrieve()
                .body(JsonNode.class);

        List<OfferDetail> out = new ArrayList<>();
        if (!isSuccess(root)) {
            return out;
        }
        for (JsonNode group : root.path("data").path("offerDetails")) {
            String propCode = group.path("propertyCode").asText(props);
            for (JsonNode o : group.path("offers")) {
                out.add(new OfferDetail(
                        o.path("offerCode").asText(),
                        o.path("offerName").asText(""),
                        o.path("offerDescription").asText(""),
                        o.path("stayStartDate").asText(""),
                        o.path("stayEndDate").asText(""),
                        o.path("offerStatus").asText(""),
                        propCode,
                        0,            // QA offers have no points cost
                        "ALL"));      // QA offers are not tier-gated in this feed
            }
        }
        return out;
    }

    @Override
    public EligibilityResult checkEligibility(String callerId, String playerTokenId, String propertyCodes, String offerCode) {
        Optional<OfferDetail> offer = getOfferInfo(callerId, playerTokenId, propertyCodes).stream()
                .filter(o -> o.offerCode().equalsIgnoreCase(offerCode)).findFirst();
        if (offer.isEmpty()) {
            return new EligibilityResult(offerCode, false, "OFFER_NOT_FOUND", 0, 0);
        }
        String status = offer.get().offerStatus();
        if ("Redeemed".equalsIgnoreCase(status)) {
            return new EligibilityResult(offerCode, false, "ALREADY_REDEEMED", 0, 0);
        }
        if (!"Active".equalsIgnoreCase(status)) {
            return new EligibilityResult(offerCode, false, "NOT_ACTIVE", 0, 0);
        }
        return new EligibilityResult(offerCode, true, "ELIGIBLE", 0, 0);
    }

    @Override
    public AvailabilityResult checkAvailability(String callerId, String playerTokenId, String propertyCode,
                                                String offerCode, String arrivalDate, String departureDate,
                                                int numberOfAdults, int numberOfChildren) {
        return callAvailability(firstProperty(orDefault(propertyCode)), arrivalDate, departureDate,
                numberOfAdults, numberOfChildren, playerTokenId, offerCode);
    }

    @Override
    public AvailabilityResult checkPublicAvailability(String propertyCode, String arrivalDate, String departureDate,
                                                      int numberOfAdults, int numberOfChildren) {
        // No playerTokenId / offerCode → public rates.
        return callAvailability(firstProperty(orDefault(propertyCode)), arrivalDate, departureDate,
                numberOfAdults, numberOfChildren, null, null);
    }

    /** Shared availability call. When token is blank, offerCode + playerTokenId are omitted (public rates). */
    private AvailabilityResult callAvailability(String prop, String arrivalDate, String departureDate,
                                                int adults, int children, String token, String offerCode) {
        boolean loyalty = token != null && !token.isBlank();
        JsonNode root = http().get()
                .uri(uri -> {
                    uri.path(bookingPath + "/availability.json")
                            .queryParam("propertyCode", prop)
                            .queryParam("arrivalDate", arrivalDate)
                            .queryParam("departureDate", departureDate)
                            .queryParam("numberOfAdults", adults)
                            .queryParam("numberOfChildren", children)
                            .queryParam("rateCodes", "")
                            .queryParam("includeAvailableRoomsOnly", "true");
                    if (loyalty) {
                        uri.queryParam("playerTokenId", token).queryParam("offerCode", offerCode);
                    }
                    return uri.build();
                }).header("Authorization", "Bearer " + 1234)
                .retrieve()
                .body(JsonNode.class);

        boolean success = isSuccess(root);
        String message = root == null ? "No response"
                : root.path("status").path("status_text").asText(success ? "OK" : "Request failed");

        if (!success || root == null) {
            return new AvailabilityResult(success, message, prop,
                    loyalty ? offerCode : null, arrivalDate, departureDate,
                    false, List.of(), List.of());
        }

        // Parse rooms and bucket them by whether they carry the requested offerCode.
        // See docs/availability-response-structure.md for the full field reference.
        List<AvailableRoomSummary> matchedRooms = new ArrayList<>();
        List<AvailableRoomSummary> alternativeRooms = new ArrayList<>();
        parseRooms(root.path("data"), offerCode, matchedRooms, alternativeRooms);

        boolean offerMatched = !matchedRooms.isEmpty();
        return new AvailabilityResult(success, message, prop,
                loyalty ? offerCode : null, arrivalDate, departureDate,
                offerMatched, matchedRooms, alternativeRooms);
    }

    /**
     * Parse availableRooms[] from the data node and bucket each room into
     * matchedRooms (contains the requested offerCode) or alternativeRooms (other rates).
     *
     * Response shape (demo/availability.json → data) — verified against live sample:
     *   availableRooms[]
     *     .code / .name / .maxTotalOccupancy
     *     .availableRatePlans[]
     *       .code / .name / .offerCode / .offerName
     *       .averageNightlyRate (flat double) / .discountedAverageNightlyRate (preferred)
     *       .totalStayPrice.totalStayPriceAfterDiscountByCurrency.USD (preferred)
     *       .totalStayPrice.totalStayPriceByCurrency.USD (fallback)
     *       .minAvailableRooms (flat int)
     *       .nightlyRates[]
     *         .effectiveDate
     *         .nightlyRate / .availableRooms / .isAvailable / .isOpen / .isComplimentary (all flat)
     */
    private void parseRooms(JsonNode data, String requestedOfferCode,
                            List<AvailableRoomSummary> matchedRooms,
                            List<AvailableRoomSummary> alternativeRooms) {
        if (data == null || data.isMissingNode()) return;
        JsonNode rooms = data.path("availableRooms");
        if (!rooms.isArray()) return;

        for (JsonNode room : rooms) {
            String roomCode = room.path("code").asText("");
            String roomName = room.path("name").asText(roomCode);
            String roomType = "";   // not present at room level in the real API
            int maxOcc      = room.path("maxTotalOccupancy").asInt(0);

            JsonNode ratePlansNode = room.path("availableRatePlans");
            if (!ratePlansNode.isArray()) continue;

            List<RatePlanSummary> matchedPlans = new ArrayList<>();
            List<RatePlanSummary> altPlans     = new ArrayList<>();

            for (JsonNode rp : ratePlansNode) {
                RatePlanSummary plan = parseRatePlan(rp);
                boolean isRequestedOffer = requestedOfferCode != null
                        && requestedOfferCode.equalsIgnoreCase(plan.offerCode());
                if (isRequestedOffer) {
                    matchedPlans.add(plan);
                } else {
                    altPlans.add(plan);
                }
            }

            if (!matchedPlans.isEmpty()) {
                matchedRooms.add(new AvailableRoomSummary(roomCode, roomName, roomType, maxOcc, matchedPlans));
            }
            if (!altPlans.isEmpty()) {
                alternativeRooms.add(new AvailableRoomSummary(roomCode, roomName, roomType, maxOcc, altPlans));
            }
        }
    }

    /** Parse a single availableRatePlans[] element into a {@link RatePlanSummary}. */
    private RatePlanSummary parseRatePlan(JsonNode rp) {
        // Real API uses "code"/"name" (not "ratePlanCode"/"ratePlanName").
        String rpCode  = rp.path("code").asText("");
        String rpName  = rp.path("name").asText(rpCode);
        String offer   = rp.path("offerCode").asText(null);
        if (offer != null && offer.isBlank()) offer = null;
        String offerNm = rp.path("offerName").asText("");

        // Pricing: averageNightlyRate is a flat field; total is under totalStayPrice.totalStayPriceByCurrency.USD.
        double avgNight = rp.hasNonNull("discountedAverageNightlyRate")
                ? rp.path("discountedAverageNightlyRate").asDouble(0)
                : rp.path("averageNightlyRate").asDouble(0);

        // Prefer totalStayPriceAfterDiscountByCurrency (nested under totalStayPrice, same as
        // totalStayPriceByCurrency). Fall back to base totalStayPriceByCurrency if absent.
        JsonNode totalStayPrice = rp.path("totalStayPrice");
        JsonNode discountedTotalUsd = totalStayPrice.path("totalStayPriceAfterDiscountByCurrency").path("USD");
        double total = (!discountedTotalUsd.isMissingNode() && !discountedTotalUsd.isNull() && discountedTotalUsd.asDouble(0) > 0)
                ? discountedTotalUsd.asDouble(0)
                : totalStayPrice.path("totalStayPriceByCurrency").path("USD").asDouble(0);
        String currency  = "USD";

        // minAvailableRooms is flat (not nested under ratePlanAvailability).
        int minRooms = rp.path("minAvailableRooms").asInt(0);

        List<NightlyRateSummary> nights = new ArrayList<>();
        boolean allAvailable  = true;
        boolean anyComp       = false;
        double stayAddon = 0.0;

        JsonNode nightlyRates = rp.path("nightlyRates");
        if(rp.path("perStayAddonBundleTotal").asDouble(0)>0d){
            stayAddon = Math.round(rp.path("perStayAddonBundleTotal").asDouble(0) / nightlyRates.size() * 100.0) / 100.0;
        }
        if (nightlyRates.isArray()) {
            for (JsonNode nr : nightlyRates) {
                // Real API: effectiveDate (not "date"), flat fields (no dailyAvailability wrapper).
                String date    = nr.path("effectiveDate").asText("");
                // RT-loyalty: prefer discountedNightlyRate when present; fall back to nightlyRate.
                double rate    = stayAddon + nr.path("additionalGuestPrice").asDouble(0) + ( nr.hasNonNull("discountedNightlyRate")
                        ? nr.path("discountedNightlyRate").asDouble(0)
                        : nr.path("nightlyRate").asDouble(0));
                if(nr.hasNonNull("perNightAddOnBundlePrice")){
                    rate += nr.path("perNightAddOnBundlePrice").asDouble(0);
                }
                int avail      = nr.path("availableRooms").asInt(0);
                boolean isAv   = nr.path("isAvailable").asBoolean(false);
                boolean isOp   = nr.path("isOpen").asBoolean(false);
                boolean isComp = nr.path("isComplimentary").asBoolean(false);
                if (!isAv) allAvailable = false;
                if (isComp) anyComp = true;
                nights.add(new NightlyRateSummary(date, rate, avail, isAv, isOp, isComp));
            }
        }

        return new RatePlanSummary(rpCode, rpName, offer, offerNm, total, avgNight, currency,
                minRooms, allAvailable, anyComp, nights);
    }

    @Override
    public OfferRatePlansResult getOfferRatePlans(String playerTokenId, String propertyCodes) {
        String prop = firstProperty(orDefault(propertyCodes));
        JsonNode root = http().get()
                .uri(uri -> uri.path("/mbs/availableOffers.json")
                        .queryParam("hotel_id", prop)
                        .queryParam("player_token_id", playerTokenId)
                        .build())
                .retrieve()
                .body(JsonNode.class);

        boolean success = root != null && root.path("status").path("success").asBoolean(false);
        String message = success ? "OK" : extractError(root);
        String detailsJson = (root == null || root.path("data").isMissingNode())
                ? "" : stripImages(root.path("data")).toString();
        return new OfferRatePlansResult(success, message, prop, detailsJson);
    }

    // ── Tax & Policy ──────────────────────────────────────────────────────────

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public TaxAndPolicyResult getTaxAndPolicyDetails(String propertyCode, String arrivalDate,
                                                     String departureDate, int numberOfAdults,
                                                     List<TaxNightlyRate> nightlyRates,
                                                     String ratePlanCode, String roomCode,
                                                     String playerTokenId, String offerCode) {
        String prop = firstProperty(orDefault(propertyCode));

        // Build request body
        ObjectNode body = MAPPER.createObjectNode();
        body.put("propertyCode",    prop);
        body.put("arrivalDate",     arrivalDate);
        body.put("departureDate",   departureDate);
        body.put("numberOfAdults",  numberOfAdults);
        body.put("roomCode",        roomCode   != null ? roomCode   : "");
        // accessCode = offerCode when user selected an offer-matched rate plan; empty for alternatives
        body.put("accessCode",      offerCode != null && !offerCode.isBlank() ? offerCode : "");
        body.put("playerTokenId",   playerTokenId != null ? playerTokenId : "");

        // nightlyRates array
        var nightsArr = body.putArray("nightlyRates");
        if (nightlyRates != null) {
            for (TaxNightlyRate n : nightlyRates) {
                nightsArr.addObject()
                        .put("effectiveDate",   n.effectiveDate())
                        .put("nightlyRate",     n.nightlyRate())
                        .put("isComplimentary", n.isComplimentary());
            }
        }

        // dateRatePlanPairs — one entry per night using the selected rate plan code
        var pairsArr = body.putArray("dateRatePlanPairs");
        if (nightlyRates != null && ratePlanCode != null) {
            for (TaxNightlyRate n : nightlyRates) {
                pairsArr.addObject()
                        .put("date",     n.effectiveDate())
                        .put("rateCode", ratePlanCode);
            }
        }

        log.info("taxAndPolicy → POST prop={} room={} ratePlan={} {}->{} nights={}",
                prop, roomCode, ratePlanCode, arrivalDate, departureDate,
                nightlyRates != null ? nightlyRates.size() : 0);

        JsonNode root;
        try {
            root = http().post()
                    .uri(bookingPath + "/taxAndPolicyDetails.json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body).header("Authorization", "Bearer " + 1234)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception ex) {
            log.warn("taxAndPolicyDetails call failed: {}", ex.getMessage());
            return new TaxAndPolicyResult(false, "API call failed: " + ex.getMessage(),
                    prop, roomCode, arrivalDate, departureDate,
                    0, "", List.of(), "", "", "", "", false, 0);
        }

        return parseTaxAndPolicy(root, prop, roomCode, arrivalDate, departureDate);
    }

    private TaxAndPolicyResult parseTaxAndPolicy(JsonNode root, String propertyCode, String roomCode,
                                                  String arrivalDate, String departureDate) {
        boolean success = isSuccess(root);
        String message = root == null ? "No response"
                : root.path("status").path("status_text").asText(success ? "OK" : "Request failed");

        if (!success || root == null) {
            return new TaxAndPolicyResult(false, message, propertyCode, roomCode,
                    arrivalDate, departureDate, 0, "", List.of(), "", "", "", "", false, 0);
        }

        JsonNode data = root.path("data");

        // Deposit — API has a typo "despoitAmount"; also exposes the corrected key
        double depositAmt  = data.path("depositAmount").asDouble(
                             data.path("despoitAmount").asDouble(0));
        String depositType = data.path("depositAmountType").asText(
                             data.path("despoitAmountType").asText(""));

        // Tax breakdown
        List<TaxBreakdownItem> taxes = new ArrayList<>();
        JsonNode taxArr = data.path("taxBreakdown");
        if (taxArr.isArray()) {
            for (JsonNode t : taxArr) {
                taxes.add(new TaxBreakdownItem(
                        t.path("name").asText(""),
                        t.path("code").asText(""),
                        t.path("amount").asText("0"),
                        t.path("isOptionalTax").asBoolean(false),
                        t.path("isPayTaxAtHotel").asBoolean(false)));
            }
        }
        double totalTax = taxes.stream().mapToDouble(tb -> {
            try { return Double.parseDouble(tb.amount()); } catch (Exception e) { return 0; }
        }).sum();

        // Policy details
        JsonNode policy  = data.path("policyDetail");
        String policyCode  = data.path("policyCode").asText("");
        String cancelDesc  = policy.path("cancellationDescription").asText(
                             policy.path("cancelPolicy").asText(""));
        String checkIn     = policy.path("checkInTime").asText("");
        String checkOut    = policy.path("checkOutTime").asText("");
        boolean showTax    = data.path("isShowTaxBreakdown").asBoolean(false);

        log.info("taxAndPolicy ← success={} deposit={}{} taxes={} policy={}",
                success, depositAmt, depositType.isBlank() ? "" : " (" + depositType + ")", taxes.size(), policyCode);
        return new TaxAndPolicyResult(success, message, propertyCode, roomCode,
                arrivalDate, departureDate, depositAmt, depositType,
                taxes, policyCode, cancelDesc, checkIn, checkOut, showTax, totalTax);
    }

    // ── Reservation Lookup ────────────────────────────────────────────────────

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
        String prop = orDefault(propertyCodes);
        log.info("lookupReservations prop={} confCode={} name={}/{} email={} arrival={}/{} departure={}/{}",
                prop, confirmationCode, firstName, lastName, email,
                arrivalStartDate, arrivalEndDate, departureStartDate, departureEndDate);

        JsonNode root;
        try {
            root = http(lookupReadTimeoutMs).get()
                    .uri(uri -> {
                        var b = uri.path(bookingPath + "/reservations.json");
                        if (notBlank(prop))               b = b.queryParam("propertyCode", prop);
                        if (notBlank(confirmationCode))   b = b.queryParam("confirmationCode", confirmationCode);
                        if (notBlank(firstName))          b = b.queryParam("firstName", firstName);
                        if (notBlank(lastName))           b = b.queryParam("lastName", lastName);
                        if (notBlank(email))              b = b.queryParam("email", email);
                        if (notBlank(arrivalStartDate))   b = b.queryParam("arrivalStartDateRange", arrivalStartDate);
                        if (notBlank(arrivalEndDate))     b = b.queryParam("arrivalEndDateRange", arrivalEndDate);
                        if (notBlank(departureStartDate)) b = b.queryParam("departureStartDateRange", departureStartDate);
                        if (notBlank(departureEndDate))   b = b.queryParam("departureEndDateRange", departureEndDate);
                        return b.build();
                    })
                    // CRS answers 401 without it, same as the other demo calls
                    .header("Authorization", "Bearer " + 1234)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception ex) {
            log.warn("lookupReservations call failed: {}", ex.getMessage());
            return ReservationLookupResult.failure("API call failed: " + ex.getMessage());
        }

        if (!isSuccess(root)) {
            String msg = root == null ? "No response"
                    : root.path("status").path("status_text").asText("Lookup failed");
            return ReservationLookupResult.failure(msg);
        }

        JsonNode data = root.path("data");
        if (data.isNull() || data.isMissingNode()) {
            return new ReservationLookupResult(true, "No reservations found", List.of());
        }

        List<ReservationSummary> list = new ArrayList<>();
        Iterable<JsonNode> items = data.isArray() ? data : List.of(data);
        for (JsonNode r : items) {
            list.add(new ReservationSummary(
                    r.path("reservationId").asText(null),
                    r.path("confirmationCode").asText(null),
                    r.path("cancellationCode").asText(null),
                    r.path("status").asText(null),
                    r.path("propertyCode").asText(null),
                    r.path("propertyName").asText(null),
                    r.path("arrivalDate").asText(null),
                    r.path("departureDate").asText(null),
                    r.path("firstName").asText(null),
                    r.path("lastName").asText(null),
                    r.path("email").asText(null),
                    r.path("phone").asText(null),
                    r.path("city").asText(null),
                    r.path("state").asText(null),
                    r.path("country").asText(null),
                    r.path("roomOrWingcode").asText(null),
                    r.path("last4Cc").asText(null),
                    r.path("offerCode").asText(null),
                    r.path("tRNumber").asText(null),
                    r.path("clientTierDesc").asText(null),
                    r.path("masterConfirmationCode").asText(null)));
        }

        return new ReservationLookupResult(true, list.size() + " reservation(s) found", list);
    }

    // ── Reservation Detail ────────────────────────────────────────────────────

    @Override
    public ReservationDetailResult getReservationDetail(String roomResId, String propertyCodes) {
        log.info("getReservationDetail roomResId={} props={}", roomResId, propertyCodes);

        if (roomResId == null || roomResId.isBlank()) {
            return ReservationDetailResult.failure("roomResId is required");
        }

        JsonNode root;
        try {
            root = http().get()
                    .uri(uri -> {
                        var b = uri.path(bookingPath + "/reservations/" + roomResId + ".json");
                        if (notBlank(propertyCodes)) b = b.queryParam("propertyCode", propertyCodes);
                        return b.build();
                    }).header("Authorization", "Bearer " + 1234)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception ex) {
            log.warn("getReservationDetail call failed: {}", ex.getMessage());
            return ReservationDetailResult.failure("API call failed: " + ex.getMessage());
        }

        if (!isSuccess(root)) {
            String msg = root == null ? "No response"
                    : root.path("status").path("status_text").asText("Lookup failed");
            return ReservationDetailResult.failure(msg);
        }

        // API returns data as a list with one element
        JsonNode data = root.path("data");
        JsonNode r = data.isArray() && data.size() > 0 ? data.get(0) : data;
        if (r == null || r.isNull() || r.isMissingNode()) {
            return ReservationDetailResult.failure("No reservation data returned");
        }

        JsonNode res       = r.path("reservationDetails");
        JsonNode guest     = r.path("guestDetails");
        JsonNode settle    = r.path("settlementDetails");
        JsonNode guestResp = settle.path("guestResponsibility");
        JsonNode policy    = settle.path("policy");

        // ── taxes ──────────────────────────────────────────────────────────
        List<ReservationTaxLine> taxes = new ArrayList<>();
        JsonNode taxArr = guestResp.path("taxBreakdown");
        if (taxArr.isArray()) {
            for (JsonNode t : taxArr) {
                double amt = 0;
                try { amt = Double.parseDouble(t.path("amount").asText("0")); } catch (NumberFormatException ignored) {}
                taxes.add(new ReservationTaxLine(
                        t.path("name").asText(null),
                        t.path("code").asText(null),
                        amt,
                        t.path("isPayTaxAtHotel").asBoolean(false)));
            }
        }

        // ── nightly charges ────────────────────────────────────────────────
        List<ReservationNightlyCharge> nightlyCharges = new ArrayList<>();
        JsonNode nightlyArr = r.path("roomChargesBreakdown");
        if (nightlyArr.isArray()) {
            for (JsonNode n : nightlyArr) {
                double amt = 0;
                try { amt = Double.parseDouble(n.path("amount").asText("0")); } catch (NumberFormatException ignored) {}
                nightlyCharges.add(new ReservationNightlyCharge(
                        n.path("date").asText(null),
                        n.path("roomType").asText(null),
                        n.path("ratePlan").asText(null),
                        amt,
                        n.path("perNightTotalFee").asDouble(0),
                        n.path("perNightTotalTax").asDouble(0)));
            }
        }

        // ── add-ons (price > 0 only) ───────────────────────────────────────
        List<ReservationAddon> addons = new ArrayList<>();
        JsonNode addonsArr = r.path("addons");
        if (addonsArr.isArray()) {
            for (JsonNode a : addonsArr) {
                double price = a.path("price").asDouble(0);
                if (price > 0) {
                    addons.add(new ReservationAddon(
                            a.path("addOnName").asText(null),
                            price,
                            a.path("pricingType").asText(null),
                            a.path("priceBasis").asText(null)));
                }
            }
        }

        // ── cancellation deadline from first window ─────────────────────────
        String cancelDeadline = null;
        JsonNode cancelWindows = policy.path("cancellationWindow");
        if (cancelWindows.isArray() && !cancelWindows.isEmpty()) {
            cancelDeadline = cancelWindows.get(0).path("cancelBy").asText(null);
        }

        // ── reservationID: API returns integer field "reservationID" ─────────
        long resIdLong = res.path("reservationID").asLong(0);
        String resolvedResId = resIdLong > 0 ? String.valueOf(resIdLong) : roomResId;

        ReservationDetail detail = new ReservationDetail(
                resolvedResId,
                res.path("confirmation").asText(null),
                res.path("cancellationCode").asText(null),
                res.path("status").asText(null),
                res.path("propertyCode").asText(null),
                res.path("propertyName").asText(null),
                res.path("arrivalDate").asText(null),
                res.path("departureDate").asText(null),
                res.path("numberOfAdults").asInt(0),
                res.path("numberOfChildren").asInt(0),
                res.path("roomTypeCode").asText(null),
                res.path("roomTypeName").asText(null),
                res.path("roomNumber").asText(null),
                res.path("ratePlanCode").asText(null),
                res.path("ratePlanName").asText(null),
                res.path("offerCode").asText(null),
                res.path("offerName").asText(null),
                guest.path("firstName").asText(null),
                guest.path("lastName").asText(null),
                guest.path("primaryEmail").asText(null),
                guest.path("phone").asText(null),
                guest.path("mailingAddressCity").asText(null),
                guest.path("mailingAddressState").asText(null),
                guest.path("mailingAddressZipCode").asText(null),
                guest.path("trnumber").asText(null),      // lowercase in guestDetails
                guest.path("clientTierDesc").asText(null),
                guestResp.path("roomTotalAmount").asDouble(0),
                guestResp.path("otherServices").asDouble(0),
                guestResp.path("totalAmount").asDouble(0),
                taxes,
                nightlyCharges,
                policy.path("name").asText(null),
                cancelDeadline,
                addons,
                res.path("bookingSource").asText(null),
                res.path("masterConfirmationCode").asText(null),
                r.path("loyaltyPointsToRedeem").isNull() ? null : r.path("loyaltyPointsToRedeem").asLong());

        return new ReservationDetailResult(true, "Reservation detail loaded", detail);
    }

    // ── Reservation ───────────────────────────────────────────────────────────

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

        String prop = firstProperty(orDefault(propertyCode));
        double roomTotal = taxAmount + ( nightlyRates == null ? 0
                : nightlyRates.stream().mapToDouble(TaxNightlyRate::nightlyRate).sum());

        // ── Build the request object ────────────────────────────────────────
        ObjectNode req = MAPPER.createObjectNode();
        req.put("propertyCode",     prop);
        req.put("arrivalDate",      arrivalDate);
        req.put("departureDate",    departureDate);
        req.put("numberOfAdults",   (long) numberOfAdults);
        req.put("numberOfChildren", (long) numberOfChildren);
        req.put("username",         "LOYALTY_AI_AGENT");
        req.put("agentID",          "LOYALTY_AI_AGENT");
        // accessCode = offerCode when room was offer-matched; omit/empty for alternative rates (RT-fix)
        if (offerCode != null && !offerCode.isBlank()) req.put("accessCode", offerCode);
        if (policyCode != null && !policyCode.isBlank()) req.put("policyCode", policyCode);
        if (primaryEmail != null && !primaryEmail.isBlank()) req.put("primaryEmail", primaryEmail);
        if (playerTokenId != null && !playerTokenId.isBlank()) req.put("playerTokenId", playerTokenId);

        // guestInfo
        if (guestInfo != null) {
            ObjectNode gi = MAPPER.createObjectNode();
            gi.put("firstName",    guestInfo.firstName());
            gi.put("lastName",     guestInfo.lastName());
            gi.put("country",      guestInfo.country()     != null ? guestInfo.country()     : "US");
            if (notBlank(guestInfo.state()))    gi.put("state",    guestInfo.state());
            gi.put("zipCode",      guestInfo.zipCode()     != null ? guestInfo.zipCode()     : "");
            gi.put("phoneNumber",  guestInfo.phoneNumber() != null ? guestInfo.phoneNumber() : "");
            gi.put("addressLine1", guestInfo.addressLine1()!= null ? guestInfo.addressLine1(): "");
            if (notBlank(guestInfo.addressLine2())) gi.put("addressLine2", guestInfo.addressLine2());
            req.set("guestInfo", gi);
        }

        // amountBreakdown — totalAmount is room cost only (tax separate)
        ObjectNode ab = MAPPER.createObjectNode();
        ab.put("taxAmount",   taxAmount);
        ab.put("totalAmount", roomTotal);
        if (taxBreakdown != null && !taxBreakdown.isEmpty()) {
            ArrayNode taxArr = MAPPER.createArrayNode();
            for (TaxBreakdownItem t : taxBreakdown) {
                ObjectNode tx = MAPPER.createObjectNode();
                tx.put("name",            t.name());
                tx.put("code",            t.code());
                tx.put("amount",          t.amount());
                tx.put("isAddonTax",      false);
                tx.put("isPayTaxAtHotel", t.isPayAtHotel());
                tx.put("taxId",           0);
                taxArr.add(tx);
            }
            ab.set("taxBreakdown", taxArr);
        }
        req.set("amountBreakdown", ab);

        // selectedRoomRates
        ObjectNode srr = MAPPER.createObjectNode();
        srr.put("roomCode", roomCode != null ? roomCode : "");
        ArrayNode rateplans = MAPPER.createArrayNode();
        if (nightlyRates != null) {
            for (TaxNightlyRate nr : nightlyRates) {
                rateplans.addObject()
                        .put("rateCode",        ratePlanCode != null ? ratePlanCode : "")
                        .put("effectiveDate",   nr.effectiveDate())
                        .put("nightlyRate",     nr.nightlyRate())
                        .put("isComplimentary", nr.isComplimentary());
            }
        }
        srr.set("rateplans", rateplans);
        req.set("selectedRoomRates", srr);

        // billingDetails
        if (billingDetails != null) {
            ArrayNode bd = MAPPER.createArrayNode();
            ObjectNode card = MAPPER.createObjectNode();
            card.put("cardNumber",       billingDetails.cardNumber()      != null ? billingDetails.cardNumber()      : "");
            card.put("creditCardToken",  billingDetails.creditCardToken() != null ? billingDetails.creditCardToken() : "");
            card.put("cardExpMonth",     billingDetails.cardExpMonth()    != null ? billingDetails.cardExpMonth()    : "");
            card.put("cardExpYear",      billingDetails.cardExpYear()     != null ? billingDetails.cardExpYear()     : "");
            card.put("cardOrderId",      0);
            card.put("reinstateCount",   0);
            bd.add(card);
            req.set("billingDetails", bd);
        }

        // Wrap in array — newpolyaiReservation expects a JSON array
        ArrayNode body = MAPPER.createArrayNode();
        body.add(req);

        log.info("newReservation → POST prop={} room={} ratePlan={} {}->{} adults={}",
                prop, roomCode, ratePlanCode, arrivalDate, departureDate, numberOfAdults);

        JsonNode root;
        try {
            root = http(bookingReadTimeoutMs).post()
                    .uri(bookingPath + "/newReservation.json")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body).header("Authorization", "Bearer " + 1234)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception ex) {
            log.warn("newReservation call failed: {}", ex.getMessage());
            String msg = "API call failed: " + ex.getMessage();
            return definitelyNotBooked(ex) ? NewReservationResult.rejected(msg) : NewReservationResult.failure(msg);
        }

        // newpolyaiReservation returns a top-level JSON array: [{"status":..,"data":..}].
        // Unwrap the first element so isSuccess/extractError/data reads below see the object.
        if (root != null && root.isArray()) {
            root = root.size() > 0 ? root.get(0) : MAPPER.createObjectNode();
        }

        boolean success = isSuccess(root);
        if (!success) {
            String err = extractError(root);
            log.warn("newpolyaiReservation ← failed: {}", err);
            // An explicit status object saying success=false is CRS refusing the booking.
            boolean refused = root != null && root.isObject() && root.path("status").isObject();
            return refused ? NewReservationResult.rejected(err) : NewReservationResult.failure(err);
        }

        JsonNode data = root.path("data");
        String confCode = data.path("confirmationCode").asText("");
        long resId = data.path("reservationId").asLong(0);
        log.info("newpolyaiReservation ← confirmed={} resId={}", confCode, resId);
        return new NewReservationResult(true, "Reservation confirmed",
                confCode,
                data.path("masterConfirmationCode").asText(null),
                resId > 0 ? resId : null,
                data.path("status").asText(null),
                prop,
                data.path("propertyName").asText(null),
                data.path("roomTypeName").asText(null),
                arrivalDate, departureDate,
                data.path("checkInTime").asText(null),
                data.path("checkOutTime").asText(null),
                data.path("numberOfAdults").asInt(0),
                data.path("numberOfChildren").asInt(0),
                data.path("firstName").asText(""),
                data.path("lastName").asText(""),
                data.path("primaryEmail").asText(null),
                data.path("totalAmount").asDouble(roomTotal),
                data.path("paymentDetails").path("depositDue").asDouble(0),
                data.path("policyDescription").asText(null));
    }

    /**
     * True when the exception proves the request produced no booking: CRS answered with a 4xx
     * (except 408) or the connection could not be opened. Timeouts and 5xx stay unknown because
     * CRS may have saved the reservation before failing.
     */
    static boolean definitelyNotBooked(Exception ex) {
        if (ex instanceof org.springframework.web.client.HttpClientErrorException h)
            return h.getStatusCode().value() != 408;
        if (ex instanceof org.springframework.web.client.ResourceAccessException) {
            for (Throwable t = ex.getCause(); t != null; t = t.getCause()) {
                if (t instanceof java.net.ConnectException || t instanceof java.net.UnknownHostException
                        || t instanceof java.net.NoRouteToHostException) return true;
                if (t.getCause() == t) break;
            }
        }
        return false;
    }
    /** Image fields to drop from any response before it reaches the model. */
    private static final java.util.Set<String> IMAGE_FIELDS = java.util.Set.of(
            "lead_photo_url", "image_info", "images", "image", "photo", "photos",
            "imageUrl", "photoUrl", "thumbnail", "thumbnailUrl");

    /** Recursively remove image links / photo metadata from a JSON tree. */
    private JsonNode stripImages(JsonNode node) {
        if (node != null && node.isObject()) {
            ObjectNode obj = (ObjectNode) node;
            obj.remove(IMAGE_FIELDS);
            obj.fields().forEachRemaining(e -> stripImages(e.getValue()));
        } else if (node != null && node.isArray()) {
            node.forEach(this::stripImages);
        }
        return node;
    }

    /** Pull a human-readable error from the mbs error_info block, else the status text. */
    private String extractError(JsonNode root) {
        if (root == null) {
            return "No response";
        }
        JsonNode details = root.path("data").path("error_info").path("error_details");
        if (details.isArray() && details.size() > 0) {
            return details.get(0).path("error_message").asText("Request failed");
        }
        return root.path("status").path("status_text").asText("Request failed");
    }

    /** True when the API reports an expired loyalty session (status_code 1010). */
    public boolean isSessionExpired(AvailabilityResult r) {
        return r != null && !r.success() && r.message() != null
                && r.message().toLowerCase().contains("expired");
    }

    private String firstProperty(String propertyCodes) {
        if (propertyCodes == null || propertyCodes.isBlank()) {
            return defaultPropertyCodes;
        }
        int comma = propertyCodes.indexOf(',');
        return comma < 0 ? propertyCodes.trim() : propertyCodes.substring(0, comma).trim();
    }

    private boolean isSuccess(JsonNode root) {
        return root != null && root.path("status").path("success").asBoolean(false);
    }

    private String orDefault(String propertyCode) {
        return (propertyCode == null || propertyCode.isBlank()) ? defaultPropertyCodes : propertyCode;
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** Light mask for display: full first name + last initial (e.g. "Ava R."). */
    private String mask(String first, String last) {
        String f = first.isBlank() ? "?" : first.trim();
        String l = last.isBlank() ? "" : " " + last.trim().charAt(0) + ".";
        return f + l;
    }
}
