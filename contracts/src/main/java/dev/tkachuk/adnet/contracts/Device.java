package dev.tkachuk.adnet.contracts;

/** What the visitor looks at the page with. */
public enum Device {
    DESKTOP(0),
    MOBILE(1),
    TABLET(2);

    private final int code;

    Device(int code) {
        this.code = code;
    }

    /** The number in events and in the click model. It never changes its meaning, unlike the ordinal. */
    public int code() {
        return code;
    }
}
