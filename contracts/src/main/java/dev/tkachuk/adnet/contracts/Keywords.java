package dev.tkachuk.adnet.contracts;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Keywords on their way through the system. The advertiser types "Running  Shoes", the page says "running shoes", and the
 * two have to meet: both are brought into one form, and from there on a keyword is a 64-bit number.
 */
public final class Keywords {

    /** The hash of no keyword at all. */
    public static final long NONE = 0;

    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    /** Space, tab, line feed, vertical tab, form feed and carriage return. {@link #hashOfRaw} looks for the same. */
    private static final Pattern SPACES = Pattern.compile("[ \\t-\\r]+");

    private static final Pattern OUTER_SPACES = Pattern.compile("^ | $");

    private Keywords() {}

    /**
     * Lower case, composed characters, one space between words and none around them. A keyword that has been through this
     * once does not change again.
     */
    public static String normalize(String keyword) {
        String lowerCase = Normalizer.normalize(keyword, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        String composed = Normalizer.normalize(lowerCase, Normalizer.Form.NFC);
        return OUTER_SPACES.matcher(SPACES.matcher(composed).replaceAll(" ")).replaceAll("");
    }

    /** The number of a keyword in its normal form. */
    public static long hash(String normalized) {
        byte[] bytes = normalized.getBytes(UTF_8);
        return hash(bytes, 0, bytes.length);
    }

    /**
     * The number of the keyword in these bytes, which are UTF-8. Most keywords are short and ASCII, and those are
     * normalized on the way, without making a {@link String} for each page view.
     */
    public static long hashOfRaw(byte[] bytes, int from, int to) {
        long hash = FNV_OFFSET;
        boolean pendingSpace = false;
        boolean empty = true;
        for (int i = from; i < to; i++) {
            byte b = bytes[i];
            if (b < 0) {
                return hash(normalize(new String(bytes, from, to - from, UTF_8)));
            }
            if (b == ' ' || (b >= '\t' && b <= '\r')) {
                pendingSpace = !empty;
                continue;
            }
            if (pendingSpace) {
                hash = (hash ^ ' ') * FNV_PRIME;
                pendingSpace = false;
            }
            hash = (hash ^ (b >= 'A' && b <= 'Z' ? b + 32 : b)) * FNV_PRIME;
            empty = false;
        }
        return empty ? NONE : finish(hash);
    }

    private static long hash(byte[] bytes, int from, int to) {
        if (from == to) {
            return NONE;
        }
        long hash = FNV_OFFSET;
        for (int i = from; i < to; i++) {
            hash = (hash ^ (bytes[i] & 0xff)) * FNV_PRIME;
        }
        return finish(hash);
    }

    private static long finish(long hash) {
        return hash == NONE ? 1 : hash;
    }
}
