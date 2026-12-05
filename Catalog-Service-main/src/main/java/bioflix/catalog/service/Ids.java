package bioflix.catalog.service;

import bioflix.catalog.exception.NotFoundException;

import java.util.regex.Pattern;

/**
 * Ids and slugs come from the URL or from booking-service. Only letters, digits, "-" and "_" (max 64) can be a
 * real id or slug, so anything else is answered with 404 straight away – without sending it to the database and
 * without repeating it in the error message or the log (a decoded %0A in the path would otherwise start a fake
 * log line).
 */
public final class Ids {

    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private Ids() {
    }

    public static boolean isSafe(String id) {
        return id != null && SAFE.matcher(id).matches();
    }

    /** Returns the id, or throws 404 ("Movie not found") without the id if it cannot be a real one. */
    public static String require(String id, String what) {
        if (!isSafe(id)) {
            throw new NotFoundException(what);
        }
        return id;
    }
}
