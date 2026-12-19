package at.optit.jrrender;

/**
 * A failure that maps to an HTTP status. The message goes to the caller, so it
 * must never carry internals (paths, SQL, stack traces); those go to the log.
 */
final class HttpError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    HttpError(int status, String message) {
        super(message);
        this.status = status;
    }

    HttpError(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    int status() {
        return status;
    }
}
