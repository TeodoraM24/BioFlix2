package bioflix.catalog.exception;

public class NotFoundException extends RuntimeException {
    public NotFoundException(String what, String id) {
        super(what + " not found: " + id);
    }

    /** Without the id, for ids that are not even well-formed (see Ids). */
    public NotFoundException(String what) {
        super(what + " not found");
    }
}
