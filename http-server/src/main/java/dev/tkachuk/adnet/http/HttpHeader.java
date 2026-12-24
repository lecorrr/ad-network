package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** A header line that is sent often. It is checked and encoded once. */
public final class HttpHeader {

    private final byte[] line;

    private HttpHeader(byte[] line) {
        this.line = line;
    }

    public static HttpHeader of(String name, String value) {
        if (name.isEmpty() || !name.chars().allMatch(c -> HttpBytes.isToken((byte) c) && c < 0x80)) {
            throw new IllegalArgumentException("not a header name: " + name);
        }
        checkValue(name, value);
        return new HttpHeader((name + ": " + value + "\r\n").getBytes(US_ASCII));
    }

    /** A line break in a value would let whoever wrote the value add headers, or a whole answer, of their own. */
    static void checkValue(String name, String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c >= 0x7f) {
                throw new IllegalArgumentException("the value of " + name
                        + " has a character that may not be there, at " + i + ": 0x" + Integer.toHexString(c));
            }
        }
    }

    byte[] line() {
        return line;
    }
}
