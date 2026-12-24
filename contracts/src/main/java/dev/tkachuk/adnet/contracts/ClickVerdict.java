package dev.tkachuk.adnet.contracts;

/** Whether a click is charged, and if not, why. The visitor gets to the advertiser's page in every case. */
public enum ClickVerdict {
    /** Not a click. */
    NONE(0),
    CHARGED(1),
    /** The same ad was clicked before. */
    REPEATED(2),
    /** Sooner after the ad was served than a person can read and click. */
    TOO_FAST(3),
    /** The campaign had no money left on this server. */
    NO_BUDGET(4),
    /** Another server served the ad, and only that one knows whether the click is the first. */
    OTHER_SERVER(5),
    /** Longer after the ad was served than the server remembers clicks. */
    EXPIRED(6),
    /** Nobody can say whether it is the first: the server has restarted since, or had no room to remember the click. */
    NOT_REMEMBERED(7);

    private final int code;

    ClickVerdict(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }
}
