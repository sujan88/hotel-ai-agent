package com.example.hotelai.payment;

import com.example.hotelai.loyalty.service.BookingRequestIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentMethodControllerTest {

    private static final String BODY =
            "{\"token\":\"mock_0123456789abcdef\",\"last4\":\"1111\",\"expMonth\":\"11\",\"expYear\":\"2030\"}";
    private static final Clock DEC_2026 = Clock.fixed(Instant.parse("2026-12-02T12:00:00Z"), ZoneOffset.UTC);

    private PaymentMethodStore store;
    private MockMvc mvc;
    private MockHttpSession session;

    private static MockMvc mvcFor(PaymentMethodStore store, String tokenizer) {
        // anonymous demo mode: the scope still depends on the HTTP session, conversation and environment
        PaymentMethodController controller =
                new PaymentMethodController(store, new BookingRequestIdentity(true), tokenizer, DEC_2026);
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    @BeforeEach
    void setUp() {
        store = new PaymentMethodStore();
        mvc = mvcFor(store, "mock");
        session = new MockHttpSession();
    }

    @Test
    void savesAMethodAndNeverEchoesTheToken() throws Exception {
        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method").contentType("application/json").content(BODY))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.last4").value("1111"))
                .andExpect(jsonPath("$.expMonth").value("11"))
                .andExpect(jsonPath("$.expYear").value("2030"))
                .andExpect(content().string(not(containsString("mock_"))));

        mvc.perform(get("/api/payment-methods/current?caller=c1&env=LOCAL").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.last4").value("1111"))
                .andExpect(content().string(not(containsString("mock_"))));
    }

    @Test
    void theStoredMethodIsOnlyVisibleToTheSameSessionAndConversation() throws Exception {
        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                .header("X-Booking-Action", "payment-method").contentType("application/json").content(BODY));

        mvc.perform(get("/api/payment-methods/current?caller=other&env=LOCAL").session(session))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/payment-methods/current?caller=c1&env=LOCAL").session(new MockHttpSession()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/payment-methods/current?caller=c1&env=UAT").session(session))
                .andExpect(status().isNoContent());
    }

    @Test
    void refusesARequestWithoutTheBrowserActionHeader() throws Exception {
        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .contentType("application/json").content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/payment-methods?caller=c1&env=LOCAL").session(session))
                .andExpect(status().isForbidden());
        assertEquals(0, countMethods());
    }

    @Test
    void refusesACardNumberSentAsTheToken() throws Exception {
        String pan = "{\"token\":\"4111111111111111\",\"last4\":\"1111\",\"expMonth\":\"11\",\"expYear\":\"2030\"}";

        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method").contentType("application/json").content(pan))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("card number")))
                .andExpect(content().string(not(containsString("4111"))));
        mvc.perform(get("/api/payment-methods/current?caller=c1&env=LOCAL").session(session))
                .andExpect(status().isNoContent());
    }

    @Test
    void refusesBadExpiryAndMockTokensWhenTheMockTokenizerIsOff() throws Exception {
        String expired = "{\"token\":\"mock_0123456789abcdef\",\"last4\":\"1111\",\"expMonth\":\"01\",\"expYear\":\"2020\"}";
        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method").contentType("application/json").content(expired))
                .andExpect(status().isBadRequest());

        mvcFor(store, "stripe")
                .perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method").contentType("application/json").content(BODY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void paymentCaptureIsOffWhenNoTokenizerIsConfigured() throws Exception {
        MockMvc off = mvcFor(store, "none");

        off.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method").contentType("application/json").content(BODY))
                .andExpect(status().isConflict());
        off.perform(get("/api/payment-methods/config"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tokenizer").value("none"));
    }

    @Test
    void deleteRemovesTheMethodAndConfigReportsTheTokenizer() throws Exception {
        mvc.perform(post("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                .header("X-Booking-Action", "payment-method").contentType("application/json").content(BODY));

        mvc.perform(delete("/api/payment-methods?caller=c1&env=LOCAL").session(session)
                        .header("X-Booking-Action", "payment-method"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/payment-methods/current?caller=c1&env=LOCAL").session(session))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/payment-methods/config")).andExpect(jsonPath("$.tokenizer").value("mock"));
    }

    /** Count of methods that any scope used in these tests can read. */
    private int countMethods() throws Exception {
        return mvc.perform(get("/api/payment-methods/current?caller=c1&env=LOCAL").session(session))
                .andReturn().getResponse().getStatus() == 200 ? 1 : 0;
    }
}
