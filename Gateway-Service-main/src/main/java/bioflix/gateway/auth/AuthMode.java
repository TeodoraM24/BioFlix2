package bioflix.gateway.auth;

import java.util.Locale;

public enum AuthMode {
    REQUIRED,
    OPTIONAL,
    NONE;

    public static AuthMode from(Object value) {
        if (value == null) {
            return REQUIRED;
        }
        return valueOf(value.toString().trim().toUpperCase(Locale.ROOT));
    }
}
