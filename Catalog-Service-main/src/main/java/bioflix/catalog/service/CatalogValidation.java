package bioflix.catalog.service;

import bioflix.catalog.entity.Hall;
import bioflix.catalog.entity.SeatType;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class CatalogValidation {

    public static final int SLUG_MAX = 80;
    public static final int DURATION_MIN = 30;
    public static final int DURATION_MAX = 300;
    public static final int AD_MINUTES = 25;
    /** booking-service accepts seat numbers 1-999, so a hall may not have higher ones. */
    public static final int SEAT_NUMBER_MAX = 999;
    /**
     * Lowercase letters and digits, parts joined by single hyphens ("neon-harbor"). Possessive quantifiers (++, *+)
     * never backtrack, so a very long input cannot make the regex engine recurse into a StackOverflowError.
     * The result is the same as with greedy ones, because [a-z0-9] can never match the "-" that ends a part.
     */
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9]++(?:-[a-z0-9]++)*+$");
    /**
     * Row labels are 1-2 uppercase letters (A-Z, AA-ZZ). booking-service only accepts seats in rows like that
     * (it upper-cases the customer's input and looks the label up in catalog's seat map), so any other label
     * would create seats that can never be booked.
     */
    private static final Pattern ROW_LABEL = Pattern.compile("^[A-Z]{1,2}$");

    public List<String> validateSlug(String slug) {
        List<String> errors = new ArrayList<>();
        if (slug == null || slug.isEmpty()) {
            errors.add("Slug is required");
            return errors;
        }
        if (slug.length() > SLUG_MAX) {
            errors.add("Slug must be at most " + SLUG_MAX + " characters");
        }
        if (!SLUG.matcher(slug).matches()) {
            errors.add("Slug may only contain lowercase letters, digits and single hyphens between parts");
        }
        return errors;
    }

    public List<String> validateDuration(int minutes) {
        List<String> errors = new ArrayList<>();
        if (minutes < DURATION_MIN || minutes > DURATION_MAX) {
            errors.add("Duration must be between " + DURATION_MIN + " and " + DURATION_MAX + " minutes");
        }
        return errors;
    }

    /** Every seat type the hall contains needs a positive price. */
    public List<String> validatePrices(Map<SeatType, Integer> prices, Set<SeatType> requiredTypes) {
        List<String> errors = new ArrayList<>();
        if (prices == null || prices.isEmpty()) {
            errors.add("Prices are required");
            return errors;
        }
        for (SeatType type : requiredTypes) {
            if (!prices.containsKey(type)) {
                errors.add("Missing price for " + type);
            }
        }
        prices.forEach((type, price) -> {
            if (price == null || price <= 0) {
                errors.add("Price for " + type + " must be positive");
            }
        });
        return errors;
    }

    /** Seat positions (row label + seat number) must be unique inside a hall. */
    public List<String> validateSeatLayout(List<Hall.SeatRow> rows) {
        List<String> errors = new ArrayList<>();
        if (rows == null || rows.isEmpty()) {
            errors.add("A hall needs at least one row");
            return errors;
        }
        Set<String> labels = new HashSet<>();
        for (Hall.SeatRow row : rows) {
            validateRow(row, labels, errors);
        }
        return errors;
    }

    /** One row: its label (present, A-ZZ, not used twice), then its seats. Adds every problem to errors. */
    private void validateRow(Hall.SeatRow row, Set<String> labels, List<String> errors) {
        String label = row.getLabel();
        if (label == null || label.isBlank()) {
            errors.add("Row label is required");
            return;
        }
        if (!ROW_LABEL.matcher(label).matches()) {
            errors.add("Row label must be 1-2 uppercase letters (A-Z, AA-ZZ): " + label);
        }
        if (!labels.add(label)) {
            errors.add("Duplicate row label: " + label);
        }
        validateSeats(label, row.getSeats(), errors);
    }

    /** The seats of one row: at least one, numbers 1-999, no number twice. Adds every problem to errors. */
    private void validateSeats(String label, List<Hall.Seat> seats, List<String> errors) {
        if (seats == null || seats.isEmpty()) {
            errors.add("Row " + label + " needs at least one seat");
            return;
        }
        Set<Integer> numbers = new HashSet<>();
        for (Hall.Seat seat : seats) {
            if (seat.getNumber() < 1 || seat.getNumber() > SEAT_NUMBER_MAX) {
                errors.add("Seat number must be between 1 and " + SEAT_NUMBER_MAX + " in row " + label);
            } else if (!numbers.add(seat.getNumber())) {
                errors.add("Duplicate seat " + label + seat.getNumber());
            }
        }
    }

    /** End = start + movie duration + ads. */
    public Instant calculateEnd(Instant startsAt, int durationMinutes) {
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("Duration must be positive: " + durationMinutes);
        }
        return startsAt.plus(Duration.ofMinutes((long) durationMinutes + AD_MINUTES));
    }
}