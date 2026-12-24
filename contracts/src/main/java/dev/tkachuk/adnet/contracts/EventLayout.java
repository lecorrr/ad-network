package dev.tkachuk.adnet.contracts;

/**
 * Where each field of an event lies in its 64 bytes, in little-endian order. All events have the same size, so a ring
 * and a block can hold them side by side without a length, and one event fills one cache line.
 */
public final class EventLayout {

    public static final int BYTES = 64;

    public static final int KIND = 0;
    public static final int VERDICT = 1;
    public static final int COUNTRY = 2;
    public static final int CAMPAIGN = 4;
    public static final int TIME = 8;
    public static final int IMPRESSION = 16;
    public static final int USER = 24;
    public static final int KEYWORD = 32;
    public static final int PRICE = 40;
    public static final int SLOT = 48;
    public static final int CLICK_CHANCE = 52;
    public static final int DEVICE = 56;

    private EventLayout() {}
}
