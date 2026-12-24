package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** The answers this server gives, with their first line ready to send. */
public enum HttpStatus {
    OK(200, "OK"),
    NO_CONTENT(204, "No Content"),
    FOUND(302, "Found"),
    BAD_REQUEST(400, "Bad Request"),
    NOT_FOUND(404, "Not Found"),
    METHOD_NOT_ALLOWED(405, "Method Not Allowed"),
    CONTENT_TOO_LARGE(413, "Content Too Large"),
    URI_TOO_LONG(414, "URI Too Long"),
    EXPECTATION_FAILED(417, "Expectation Failed"),
    HEADERS_TOO_LARGE(431, "Request Header Fields Too Large"),
    INTERNAL_SERVER_ERROR(500, "Internal Server Error"),
    NOT_IMPLEMENTED(501, "Not Implemented"),
    SERVICE_UNAVAILABLE(503, "Service Unavailable"),
    VERSION_NOT_SUPPORTED(505, "HTTP Version Not Supported");

    private final int code;
    private final String reason;
    /** Only this package sees the array, and it only reads it. */
    @SuppressWarnings("ImmutableEnumChecker")
    private final byte[] line;

    HttpStatus(int code, String reason) {
        this.code = code;
        this.reason = reason;
        this.line = ("HTTP/1.1 " + code + " " + reason + "\r\n").getBytes(US_ASCII);
    }

    public int code() {
        return code;
    }

    public String reason() {
        return reason;
    }

    byte[] line() {
        return line;
    }
}
