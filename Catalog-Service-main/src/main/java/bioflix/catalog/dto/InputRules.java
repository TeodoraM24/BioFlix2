package bioflix.catalog.dto;

/**
 * Shared limits for request validation. Every text field has a maximum length, and fields that end up in log
 * lines or headers must be a single line (no control characters such as line breaks), so a caller cannot forge
 * log lines or send huge payloads.
 */
public final class InputRules {

    /** No control characters (line breaks, tabs, ...). */
    public static final String SINGLE_LINE = "^\\P{Cntrl}*$";
    public static final String SINGLE_LINE_MESSAGE = "must be a single line without control characters";

    /** Only https links, without spaces – no javascript: or data: URLs that a client might render. */
    public static final String HTTPS_URL = "^https://\\S+$";

    public static final int NAME_MAX = 100;
    public static final int TITLE_MAX = 200;
    public static final int DESCRIPTION_MAX = 5000;
    public static final int URL_MAX = 500;
    public static final int SHORT_TEXT_MAX = 35;
    public static final int GENRES_MAX = 10;
    public static final int GENRE_MAX = 40;
    public static final int ROWS_MAX = 50;
    public static final int SEATS_PER_ROW_MAX = 100;
    public static final int ID_MAX = 64;
    /** Highest price for one seat, in øre (10,000 kr). Keeps booking's totals far away from int overflow. */
    public static final int PRICE_MAX = 1_000_000;

    private InputRules() {
    }
}
