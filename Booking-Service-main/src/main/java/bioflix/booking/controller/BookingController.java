package bioflix.booking.controller;

import bioflix.booking.dto.BookingResponse;
import bioflix.booking.dto.CreateBookingRequest;
import bioflix.booking.dto.SeatMapResponse;
import bioflix.booking.entity.BookingStatus;
import bioflix.booking.exception.BadRequestException;
import bioflix.booking.exception.ForbiddenException;
import bioflix.booking.service.BookingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * REST API, version 1 ({@code /api/v1/...}). A breaking change gets a new {@code /api/v2} path while v1 keeps
 * running for a while, so clients can move over in their own time.
 * <p>
 * X-User-Id (UUID) and X-User-Role are set by the API gateway after it has validated the token with
 * user-service ({@code /api/v1/auth/validate}); the gateway removes any X-User-* headers the client sent itself.
 * When testing locally without the gateway, send the headers yourself.
 * <p>
 * Swagger UI: {@code /swagger-ui.html}, OpenAPI spec: {@code /v3/api-docs}.
 */
@RestController
@RequestMapping(BookingController.BASE_PATH)
@Tag(name = "Bookings", description = "Reserve seats, see and cancel bookings")
public class BookingController {

    static final String BASE_PATH = "/api/v1/bookings";
    static final String USER_ID = "X-User-Id";
    static final String USER_ROLE = "X-User-Role";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    /** Body: { "showtimeId": "...", "seats": [ { "row": "F", "number": 7 } ] } */
    @PostMapping
    @Operation(summary = "Reserve seats",
            description = "Creates a booking in PENDING_PAYMENT and holds the seats while the customer pays. "
                    + "Seat types and prices come from catalog-service. Send an Idempotency-Key (e.g. a UUID "
                    + "generated once per 'Book' click): repeating the request with the same key returns the "
                    + "same booking (header Idempotent-Replayed: true) instead of creating a second one.")
    public ResponseEntity<BookingResponse> create(
            @RequestHeader(USER_ID) UUID userId,
            @Parameter(description = "Optional. Same key + same request = same booking. Max 64 characters.")
            @RequestHeader(value = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Valid @RequestBody CreateBookingRequest request) {
        String key = cleanIdempotencyKey(idempotencyKey);

        if (key != null) {
            Optional<BookingResponse> existing = bookingService.findByIdempotencyKey(userId, key, request);
            if (existing.isPresent()) {
                return replayed(existing.get());
            }
        }
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(bookingService.createBooking(userId, key, request));
        } catch (DataIntegrityViolationException ex) {
            // Two requests with the same key at the same moment (double click): the unique index on
            // (user_id, idempotency_key) stopped the second one – answer with the booking the first one made.
            if (key != null) {
                Optional<BookingResponse> existing = bookingService.findByIdempotencyKey(userId, key, request);
                if (existing.isPresent()) {
                    return replayed(existing.get());
                }
            }
            throw ex;   // seats taken by someone else -> 409 (GlobalExceptionHandler)
        }
    }

    @GetMapping("/me")
    @Operation(summary = "My bookings", description = "The caller's bookings, newest first.")
    public List<BookingResponse> myBookings(@RequestHeader(USER_ID) UUID userId) {
        return bookingService.getByUser(userId);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a booking", description = "The owner or an admin can see a booking; "
            + "for anyone else it answers 404, so it doesn't reveal that the booking exists.")
    public BookingResponse getById(@RequestHeader(USER_ID) UUID userId,
                                   @RequestHeader(value = USER_ROLE, required = false) String role,
                                   @PathVariable UUID id) {
        return bookingService.getForUser(id, userId, isAdmin(role));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a booking", description = "Allowed while pending or confirmed and before the "
            + "showtime starts. The seats are released and a paid booking is refunded by payment-service. "
            + "Idempotent: cancelling an already cancelled booking returns it again.")
    public BookingResponse cancel(@RequestHeader(USER_ID) UUID userId, @PathVariable UUID id) {
        return bookingService.cancelByUser(id, userId);
    }

    @GetMapping
    @Operation(summary = "All bookings (admin)", description = "Newest first, optionally filtered by status. "
            + "Requires X-User-Role: ADMIN.")
    public List<BookingResponse> list(@RequestHeader(value = USER_ROLE, required = false) String role,
                                      @RequestParam(required = false) BookingStatus status,
                                      @RequestParam(defaultValue = "100") int limit) {
        if (!isAdmin(role)) {
            throw new ForbiddenException("Only admins can list all bookings");
        }
        return bookingService.list(status, limit);
    }

    @GetMapping("/showtimes/{showtimeId}/seats")
    @Operation(summary = "Seat map (public)", description = "The hall layout from catalog-service with the "
            + "seats held by pending or confirmed bookings marked as taken.")
    public SeatMapResponse seatMap(@PathVariable String showtimeId) {
        return bookingService.getSeatMap(showtimeId);
    }

    private static ResponseEntity<BookingResponse> replayed(BookingResponse booking) {
        return ResponseEntity.status(HttpStatus.CREATED).header(IDEMPOTENT_REPLAYED, "true").body(booking);
    }

    private static String cleanIdempotencyKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String key = value.trim();
        if (key.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new BadRequestException(IDEMPOTENCY_KEY + " can be at most " + MAX_IDEMPOTENCY_KEY_LENGTH
                    + " characters");
        }
        return key;
    }

    private static boolean isAdmin(String role) {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
