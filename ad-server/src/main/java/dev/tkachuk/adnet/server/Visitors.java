package dev.tkachuk.adnet.server;

import dev.tkachuk.adnet.http.HttpRequest;
import dev.tkachuk.adnet.http.HttpResponse;
import dev.tkachuk.adnet.http.TextView;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * Recognizes visitors by a number in a cookie. The number is made up at random and says nothing about the person. One per
 * loop.
 */
final class Visitors {

    /** No visitor has this number. */
    static final long UNKNOWN = 0;

    private static final String COOKIE = "adnet=";
    private static final int DIGITS = 16;

    /** Half a year. The page belongs to somebody else, and only a cookie with SameSite=None is sent from there. */
    private static final String ATTRIBUTES = "; Path=/v1; Max-Age=15552000; HttpOnly; Secure; SameSite=None";

    /** Whoever could guess the numbers of others could use up what they may see. */
    private final SecureRandom random = new SecureRandom();

    private final TextView cookies = new TextView();

    /** The number that the browser has sent, or {@link #UNKNOWN}. */
    long find(HttpRequest request) {
        if (!request.header("cookie", cookies)) {
            return UNKNOWN;
        }
        for (int at = cookies.indexOf(COOKIE, 0); at >= 0; at = cookies.indexOf(COOKIE, at + 1)) {
            // Not the end of somebody else's name, as in "myadnet=".
            if (at == 0 || cookies.at(at - 1) == ' ' || cookies.at(at - 1) == ';') {
                return number(at + COOKIE.length());
            }
        }
        return UNKNOWN;
    }

    private long number(int start) {
        int end = start + DIGITS;
        if (end > cookies.length() || (end < cookies.length() && cookies.at(end) != ';')) {
            return UNKNOWN;
        }
        long number = 0;
        for (int i = start; i < end; i++) {
            int digit = Character.digit(cookies.at(i), 16);
            if (digit < 0) {
                return UNKNOWN;
            }
            number = number << 4 | digit;
        }
        return number;
    }

    /** Gives a new visitor a number and has the browser keep it. */
    long welcome(HttpResponse response) {
        long number;
        do {
            number = random.nextLong();
        } while (number == UNKNOWN);
        response.add("Set-Cookie", COOKIE + HexFormat.of().toHexDigits(number) + ATTRIBUTES);
        return number;
    }
}
