package dev.tkachuk.adnet.engine;

import dev.tkachuk.adnet.contracts.Device;
import dev.tkachuk.adnet.contracts.Keywords;

/** A page that asks for an ad. One object per loop, filled anew for every request. */
public final class AdRequest {

    /** Further keywords of a page are ignored. */
    public static final int MAX_KEYWORDS = 16;

    /** Two capital letters make 26 * 26 codes; the last one stands for a country that is not known. */
    static final int UNKNOWN_COUNTRY = 26 * 26;

    private static final long MILLIS_PER_HOUR = 3_600_000;

    private int slot;
    private int country = UNKNOWN_COUNTRY;
    private Device device = Device.DESKTOP;
    private long userHash;
    private long nowMillis;
    private final long[] keywords = new long[MAX_KEYWORDS];
    private int keywordCount;

    /** Starts a new request: no keywords, and the country not known. */
    public AdRequest reset(int slot, Device device, long userHash, long nowMillis) {
        this.slot = slot;
        this.device = device;
        this.userHash = userHash;
        this.nowMillis = nowMillis;
        this.country = UNKNOWN_COUNTRY;
        this.keywordCount = 0;
        return this;
    }

    /** Two letters in either case. Anything else leaves the country unknown, and only ads for everywhere fit. */
    public void setCountry(byte first, byte second) {
        this.country = countryCode(first, second);
    }

    /** Adds a keyword by its {@linkplain Keywords#hash number}. */
    public void addKeyword(long hash) {
        if (hash != Keywords.NONE && keywordCount < MAX_KEYWORDS) {
            keywords[keywordCount++] = hash;
        }
    }

    static int countryCode(int first, int second) {
        int a = (first & ~0x20) - 'A';
        int b = (second & ~0x20) - 'A';
        return a < 0 || a > 25 || b < 0 || b > 25 ? UNKNOWN_COUNTRY : a * 26 + b;
    }

    public int slot() {
        return slot;
    }

    int country() {
        return country;
    }

    /** The first letter of the country, or "Z" if it is not known: "ZZ" is what ISO 3166 leaves for that. */
    public byte countryFirst() {
        return (byte) (country == UNKNOWN_COUNTRY ? 'Z' : 'A' + country / 26);
    }

    public byte countrySecond() {
        return (byte) (country == UNKNOWN_COUNTRY ? 'Z' : 'A' + country % 26);
    }

    public Device device() {
        return device;
    }

    public long userHash() {
        return userHash;
    }

    /** Days since 1970 in UTC. Budgets and view limits begin anew with each. */
    int day() {
        return dayOf(nowMillis);
    }

    int hourOfDay() {
        return (int) Math.floorMod(Math.floorDiv(nowMillis, MILLIS_PER_HOUR), 24L);
    }

    public static int dayOf(long millis) {
        return (int) Math.floorDiv(millis, MILLIS_PER_HOUR * 24);
    }

    int keywordCount() {
        return keywordCount;
    }

    long keyword(int index) {
        return keywords[index];
    }
}
