package com.example.hotelai.loyalty.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import static org.junit.jupiter.api.Assertions.*;

/** Only answers that prove no booking exists may release the hold on a conversation. */
class CrsOutcomeClassificationTest {
    @Test void clientErrorsProveNothingWasBooked() {
        assertTrue(CrsLoyaltyQaClient.definitelyNotBooked(new HttpClientErrorException(HttpStatus.BAD_REQUEST)));
        assertTrue(CrsLoyaltyQaClient.definitelyNotBooked(new HttpClientErrorException(HttpStatus.UNPROCESSABLE_ENTITY)));
    }
    @Test void requestTimeoutStatusStaysUnknown() {
        assertFalse(CrsLoyaltyQaClient.definitelyNotBooked(new HttpClientErrorException(HttpStatus.REQUEST_TIMEOUT)));
    }
    @Test void serverErrorsStayUnknown() {
        assertFalse(CrsLoyaltyQaClient.definitelyNotBooked(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR)));
        assertFalse(CrsLoyaltyQaClient.definitelyNotBooked(new HttpServerErrorException(HttpStatus.BAD_GATEWAY)));
    }
    @Test void connectionNeverOpenedProvesNothingWasSent() {
        assertTrue(CrsLoyaltyQaClient.definitelyNotBooked(new ResourceAccessException("x", new ConnectException("refused"))));
        assertTrue(CrsLoyaltyQaClient.definitelyNotBooked(new ResourceAccessException("x", new UnknownHostException("nohost"))));
    }
    @Test void readTimeoutStaysUnknownBecauseTheRequestMayHaveArrived() {
        assertFalse(CrsLoyaltyQaClient.definitelyNotBooked(new ResourceAccessException("x", new SocketTimeoutException("read timed out"))));
        assertFalse(CrsLoyaltyQaClient.definitelyNotBooked(new RuntimeException("anything else")));
    }
}
