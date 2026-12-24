package dev.tkachuk.adnet.http;

import java.nio.ByteBuffer;

/** What bytes mean in HTTP (RFC 9110, section 5.6.2). */
final class HttpBytes {

    /** One bit for each of the 128 ASCII characters that may be part of a method or a header name. */
    private static final long[] TOKEN = new long[2];

    static {
        String characters = "!#$%&'*+-.^_`|~0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
        for (int i = 0; i < characters.length(); i++) {
            char c = characters.charAt(i);
            TOKEN[c >> 6] |= 1L << c;
        }
    }

    private HttpBytes() {}

    static boolean isToken(byte b) {
        return b > 0 && (TOKEN[b >> 6] >>> b & 1) != 0;
    }

    static byte toLower(byte b) {
        return b >= 'A' && b <= 'Z' ? (byte) (b + 32) : b;
    }

    /** Whether the bytes are {@code lowerCase}, in capitals or not. */
    static boolean equalsIgnoreCase(ByteBuffer buffer, int from, int to, String lowerCase) {
        if (to - from != lowerCase.length()) {
            return false;
        }
        for (int i = 0; i < lowerCase.length(); i++) {
            if (toLower(buffer.get(from + i)) != lowerCase.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    static boolean equals(ByteBuffer buffer, int from, int to, String text) {
        if (to - from != text.length()) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (buffer.get(from + i) != text.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
