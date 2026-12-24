package dev.tkachuk.adnet.campaigns;

/** A request that is not done. The reason is a code that stays the same; the message is for a person. */
final class RefusedException extends RuntimeException {

    private static final long serialVersionUID = 1;

    enum Reason {
        /** There is no such thing, or it belongs to somebody else. The caller cannot tell the two apart. */
        NOT_FOUND,
        /** Somebody was faster, or it is there already. */
        CONFLICT,
        INVALID,
        /** A system behind this one does not answer. */
        UNAVAILABLE
    }

    private final Reason reason;

    RefusedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    RefusedException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
