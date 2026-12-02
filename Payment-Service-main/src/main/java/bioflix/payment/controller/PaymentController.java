package bioflix.payment.controller;

import bioflix.payment.dto.PaymentResponse;
import bioflix.payment.entity.PaymentStatus;
import bioflix.payment.exception.ForbiddenException;
import bioflix.payment.exception.NotFoundException;
import bioflix.payment.service.PaymentService;
import bioflix.payment.stripe.StripeGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * REST API, version 1 ({@code /api/v1/payments}). A breaking change gets a new {@code /api/v2} path while v1 keeps
 * running for a while, so clients can move over in their own time.
 * <p>
 * The old unversioned path {@code /api/payments} still works (same handlers) until the gateway and the frontend
 * have moved to v1. It is left out of the OpenAPI spec (springdoc.paths-to-match) – new clients should use v1.
 * <p>
 * X-User-Id (UUID) and X-User-Role are set by the API gateway after it has validated the token; the gateway removes
 * any X-User-* headers the client sent itself. When testing locally without the gateway, send the headers yourself.
 * <p>
 * Swagger UI: {@code /swagger-ui.html}, OpenAPI spec: {@code /v3/api-docs}.
 */
@RestController
@RequestMapping({PaymentController.BASE_PATH, PaymentController.LEGACY_PATH})
@Tag(name = "Payments", description = "Stripe Checkout links, payment status and receipts")
public class PaymentController {

    static final String BASE_PATH = "/api/v1/payments";
    /** Deprecated – kept until the gateway and the frontend use /api/v1/payments. */
    static final String LEGACY_PATH = "/api/payments";
    static final String USER_ID = "X-User-Id";
    static final String USER_ROLE = "X-User-Role";

    private final PaymentService paymentService;
    private final StripeGateway stripeGateway;

    public PaymentController(PaymentService paymentService, StripeGateway stripeGateway) {
        this.paymentService = paymentService;
        this.stripeGateway = stripeGateway;
    }

    /**
     * The client calls this after POST /api/v1/bookings and redirects to checkoutUrl.
     * Creates the Stripe Checkout link the first time. 404 if the payment isn't created yet (booking.created is
     * on its way) – retry after a moment – or if it belongs to another user.
     */
    @GetMapping("/booking/{bookingId}")
    @Operation(summary = "Payment for a booking (creates the Stripe Checkout link)",
            description = "Returns the payment and, while it is PENDING, a Stripe Checkout URL to redirect the "
                    + "customer to. The link is created on the first call and reused while it is valid. "
                    + "404 right after the booking means booking.created has not arrived yet – retry shortly. "
                    + "Another user's payment also gives 404. Amounts are in øre.")
    public PaymentResponse getByBooking(
            @Parameter(description = "Set by the gateway") @RequestHeader(USER_ID) UUID userId,
            @Parameter(description = "Set by the gateway; ADMIN may see every payment")
            @RequestHeader(value = USER_ROLE, required = false) String role,
            @PathVariable UUID bookingId) {
        return paymentService.getOrCreateCheckout(bookingId, userId, isAdmin(role));
    }

    @GetMapping("/me")
    @Operation(summary = "My payments", description = "All payments of the calling user, newest first.")
    public List<PaymentResponse> myPayments(
            @Parameter(description = "Set by the gateway") @RequestHeader(USER_ID) UUID userId) {
        return paymentService.getByUser(userId);
    }

    /** Admin: all payments, newest first, optionally filtered by status. */
    @GetMapping
    @Operation(summary = "All payments (admin)",
            description = "Newest first, optionally filtered by status. limit is clamped to 1–500. Needs X-User-Role: ADMIN.")
    public List<PaymentResponse> list(
            @Parameter(description = "Set by the gateway") @RequestHeader(value = USER_ROLE, required = false) String role,
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(defaultValue = "100") int limit) {
        if (!isAdmin(role)) {
            throw new ForbiddenException("Only admins can list all payments");
        }
        return paymentService.list(status, limit);
    }

    // ---- Dev mode only (STRIPE_ENABLED=false): simulate the Stripe result ----

    @PostMapping("/dev/{bookingId}/succeed")
    @Operation(summary = "Dev mode: simulate a successful payment",
            description = "Only when STRIPE_ENABLED=false – otherwise 404. Publishes payment.completed like Stripe would.")
    public PaymentResponse simulateSuccess(@PathVariable UUID bookingId) {
        requireDevMode();
        return paymentService.simulate(bookingId, true);
    }

    @PostMapping("/dev/{bookingId}/fail")
    @Operation(summary = "Dev mode: simulate a failed payment",
            description = "Only when STRIPE_ENABLED=false – otherwise 404. Publishes payment.failed.")
    public PaymentResponse simulateFailure(@PathVariable UUID bookingId) {
        requireDevMode();
        return paymentService.simulate(bookingId, false);
    }

    private void requireDevMode() {
        if (stripeGateway.isEnabled()) {
            throw new NotFoundException("Dev endpoints are disabled when Stripe is enabled");
        }
    }

    private static boolean isAdmin(String role) {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
