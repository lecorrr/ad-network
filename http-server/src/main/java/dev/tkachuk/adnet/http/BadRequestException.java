package dev.tkachuk.adnet.http;

/** A request that is refused before a handler sees it. Has no stack trace: it says something about the client only. */
final class BadRequestException extends Exception {

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String reason;

    BadRequestException(HttpStatus status, String message) {
        super(message, null, false, false);
        this.status = status;
        this.reason = message;
    }

    HttpStatus status() {
        return status;
    }

    /** The message, which an exception of the JDK may not have. */
    String reason() {
        return reason;
    }
}
