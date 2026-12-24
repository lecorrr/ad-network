package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** What a body is. */
public enum ContentType {
    JSON("application/json"),
    TEXT("text/plain; charset=utf-8"),
    METRICS("text/plain; version=0.0.4; charset=utf-8"),
    GIF("image/gif");

    /** Only this package sees the array, and it only reads it. */
    @SuppressWarnings("ImmutableEnumChecker")
    private final byte[] value;

    ContentType(String value) {
        this.value = value.getBytes(US_ASCII);
    }

    byte[] value() {
        return value;
    }
}
