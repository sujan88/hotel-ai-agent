package com.example.hotelai.loyalty.controller;

import com.example.hotelai.loyalty.service.BookingConfirmationService;
import com.example.hotelai.loyalty.service.BookingRequestIdentity;
import com.example.hotelai.loyalty.model.LoyaltyModels.NewReservationResult;
import com.example.hotelai.payment.PaymentMethodStore;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/bookings")
public class BookingConfirmationController {
    private final BookingConfirmationService confirmations;
    private final BookingRequestIdentity identity;
    private final PaymentMethodStore paymentMethods;
    @Autowired
    public BookingConfirmationController(BookingConfirmationService confirmations, BookingRequestIdentity identity,
            PaymentMethodStore paymentMethods) {
        this.confirmations = confirmations; this.identity = identity; this.paymentMethods = paymentMethods;
    }
    public BookingConfirmationController(BookingConfirmationService confirmations, BookingRequestIdentity identity) {
        this(confirmations, identity, new PaymentMethodStore());
    }
    public record ConfirmRequest(String confirmationToken) {}
    @GetMapping("/pending")
    public ResponseEntity<BookingConfirmationService.Review> pending(HttpServletRequest request,
            @RequestParam String caller, @RequestParam(required=false) String env,
            @RequestParam(required=false) String propertyCodes) {
        var review = confirmations.review(identity.scope(request, caller, env, propertyCodes));
        if (review == null) {
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(review);
    }
    @PostMapping("/{draftId}/confirm")
    public ResponseEntity<NewReservationResult> confirm(HttpServletRequest request, @PathVariable String draftId,
            @RequestParam String caller, @RequestParam(required=false) String env,
            @RequestParam(required=false) String propertyCodes, @RequestBody ConfirmRequest body) {
        // Custom browser header forces cross-origin fetches through a preflight. No CORS access is granted.
        if (!"booking-confirmation".equals(request.getHeader("X-Booking-Action")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Confirmation must come from the booking UI");
        String scope = identity.scope(request, caller, env, propertyCodes);
        NewReservationResult result = confirmations.confirm(scope, draftId, body.confirmationToken());
        // The payment method was for this booking. A second booking needs a fresh one.
        if (result != null && result.success()) paymentMethods.clear(scope);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
    /** Looks in CRS for the booking behind an unknown outcome. Read-only apart from settling the draft. */
    @PostMapping("/{draftId}/reconcile")
    public ResponseEntity<BookingConfirmationService.Reconciliation> reconcile(HttpServletRequest request,
            @PathVariable String draftId, @RequestParam String caller, @RequestParam(required=false) String env,
            @RequestParam(required=false) String propertyCodes) {
        requireBookingUi(request);
        String scope = identity.scope(request, caller, env, propertyCodes);
        var outcome = confirmations.reconcile(scope, draftId);
        if (outcome.result() != null && outcome.result().success()) paymentMethods.clear(scope);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(outcome);
    }
    /** The guest checked and nothing was booked: free the conversation for a new draft. */
    @PostMapping("/{draftId}/release")
    public ResponseEntity<Void> release(HttpServletRequest request, @PathVariable String draftId,
            @RequestParam String caller, @RequestParam(required=false) String env,
            @RequestParam(required=false) String propertyCodes) {
        requireBookingUi(request);
        confirmations.release(identity.scope(request, caller, env, propertyCodes), draftId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    private static void requireBookingUi(HttpServletRequest request) {
        if (!"booking-confirmation".equals(request.getHeader("X-Booking-Action")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This action must come from the booking UI");
    }
}
