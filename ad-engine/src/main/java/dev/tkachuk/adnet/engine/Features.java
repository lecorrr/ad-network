package dev.tkachuk.adnet.engine;

/**
 * Turns what the click model looks at into places in its tables. {@code native/include/adscore/features.hpp} says the
 * same in C++: the trainer uses it, and a model is worthless if the two disagree. NativeParityTest compares them.
 */
final class Features {

    static final int SLOT = 1;
    static final int COUNTRY = 2;
    static final int DEVICE = 3;
    static final int HOUR = 4;
    static final int KEYWORD = 5;

    private static final int GOLDEN = 0x9E3779B1;

    private Features() {}

    /** The last step of MurmurHash3: every bit of the input changes about half of the output. */
    static int mix(int value) {
        int h = value;
        h ^= h >>> 16;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        h *= 0xC2B2AE35;
        return h ^ (h >>> 16);
    }

    static int key(int field, int value) {
        return mix(field * GOLDEN + value);
    }

    static int keywordKey(long hash) {
        return key(KEYWORD, (int) (hash ^ (hash >>> 32)));
    }

    /** The place of "this campaign, together with that key", before it is cut to the size of the table. */
    static int cross(int campaign, int key) {
        return mix((campaign * GOLDEN) ^ key);
    }
}
