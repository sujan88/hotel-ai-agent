package com.example.hotelai.payment;

import com.example.hotelai.loyalty.service.BookingRequestIdentity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.Locale;

/**
 * Where the browser hands over the payment method, outside the chat.
 *
 * The page sends the token its payment provider returned, never a card number. The scope comes from
 * the server (principal, session, conversation, env), the same as the booking endpoints, and a custom
 * header makes cross-origin requests go through a preflight. Responses never contain the token.
 */
@RestController
@RequestMapping("/api/payment-methods")
public class PaymentMethodController {

    static final String ACTION_HEADER = "X-Booking-Action";
    static final String ACTION_VALUE = "payment-method";

    public record PaymentMethodRequest(String token, String last4, String expMonth, String expYear) {
        @Override
        public String toString() {
            return "PaymentMethodRequest[card ending " + last4 + "]";
        }
    }

    /** What the browser may read back: never the token. */
    public record PaymentMethodView(String last4, String expMonth, String expYear) {
    }

    public record Config(String tokenizer) {
    }

    public record ErrorView(String error) {
    }

    private final PaymentMethodStore store;
    private final BookingRequestIdentity identity;
    private final String tokenizer;
    private final Clock clock;

    @Autowired
    public PaymentMethodController(PaymentMethodStore store, BookingRequestIdentity identity,
                                   @Value("${app.payment.tokenizer:none}") String tokenizer) {
        this(store, identity, tokenizer, Clock.systemUTC());
    }

    PaymentMethodController(PaymentMethodStore store, BookingRequestIdentity identity, String tokenizer, Clock clock) {
        this.store = store;
        this.identity = identity;
        this.tokenizer = tokenizer == null ? "none" : tokenizer.strip().toLowerCase(Locale.ROOT);
        this.clock = clock;
    }

    /** Tells the page which tokenizer to use. "none" means payment capture is not set up. */
    @GetMapping("/config")
    public ResponseEntity<Config> config() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Config(tokenizer));
    }

    @GetMapping("/current")
    public ResponseEntity<PaymentMethodView> current(HttpServletRequest request, @RequestParam String caller,
            @RequestParam(required = false) String env, @RequestParam(required = false) String propertyCodes) {
        String scope = identity.scope(request, caller, env, propertyCodes);
        return store.get(scope)
                .map(m -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(m)))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @PostMapping
    public ResponseEntity<?> save(HttpServletRequest request, @RequestParam String caller,
            @RequestParam(required = false) String env, @RequestParam(required = false) String propertyCodes,
            @RequestBody PaymentMethodRequest body) {
        requireBrowserAction(request);
        if ("none".equals(tokenizer)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Payment capture is not set up. Set app.payment.tokenizer.");
        }
        String scope = identity.scope(request, caller, env, propertyCodes);
        PaymentMethod method;
        try {
            method = PaymentMethodValidator.validate(
                    new PaymentMethod(body.token(), body.last4(), body.expMonth(), body.expYear()), tokenizer, clock);
        } catch (IllegalArgumentException e) {
            // The messages are fixed texts from the validator and never echo the input. Spring Boot hides
            // the message of a thrown error by default, so the page would not learn why the card was refused.
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(new ErrorView(e.getMessage()));
        }
        store.put(scope, method);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(method));
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(HttpServletRequest request, @RequestParam String caller,
            @RequestParam(required = false) String env, @RequestParam(required = false) String propertyCodes) {
        requireBrowserAction(request);
        store.clear(identity.scope(request, caller, env, propertyCodes));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static void requireBrowserAction(HttpServletRequest request) {
        if (!ACTION_VALUE.equals(request.getHeader(ACTION_HEADER))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Payment methods must be added from the page");
        }
    }

    private static PaymentMethodView view(PaymentMethod m) {
        return new PaymentMethodView(m.last4(), m.expMonth(), m.expYear());
    }
}
