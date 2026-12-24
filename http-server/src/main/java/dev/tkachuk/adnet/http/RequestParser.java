package dev.tkachuk.adnet.http;

import java.nio.ByteBuffer;

/**
 * Finds the parts of a request without taking them out of the buffer. A request may arrive in any number of pieces: the
 * parser keeps its place, so no byte is searched twice for the end of its line.
 *
 * <p>All places are counted from the first byte of the request, because the buffer moves what is left of its content to
 * the front between two calls.
 *
 * <p>Where RFC 9112 lets a server be generous, this one is not. If a proxy and a server disagree on where a request
 * ends, the rest of it can be read as somebody else's request ("request smuggling"). So a length that is given twice, a
 * length next to a transfer encoding, a space before a colon and a line that ends without a carriage return are errors.
 */
final class RequestParser {

    private static final int MAX_HEADERS = 64;
    private static final int MAX_EMPTY_LINES = 1;

    private enum Stage {
        REQUEST_LINE,
        HEADERS,
        BODY
    }

    private ByteBuffer buffer = ByteBuffer.allocate(0);
    private int base;

    private Stage stage = Stage.REQUEST_LINE;
    private int emptyLines;
    private int lineStart;
    private int searched;

    private HttpMethod method = HttpMethod.OTHER;
    private int targetStart;
    private int pathEnd;
    private int targetEnd;
    private boolean http10;

    /** For each header the start and end of its name and the start and end of its value. */
    private final int[] headers = new int[MAX_HEADERS * 4];

    private int headerCount;
    private int hosts;
    private int bodyLength;
    private boolean hasLength;
    private boolean hasTransferEncoding;
    private boolean saysClose;
    private boolean saysKeepAlive;
    private int headLength;

    /** Forgets the request that was read, to begin with the next one. */
    void reset() {
        stage = Stage.REQUEST_LINE;
        emptyLines = 0;
        lineStart = 0;
        searched = 0;
        headerCount = 0;
        hosts = 0;
        bodyLength = 0;
        hasLength = false;
        hasTransferEncoding = false;
        saysClose = false;
        saysKeepAlive = false;
        headLength = 0;
    }

    /**
     * Goes on with the request that begins at the buffer's position, which stays where it is.
     *
     * @return true when the request is there from its first to its last byte
     */
    boolean parse(ByteBuffer input) throws BadRequestException {
        buffer = input;
        base = input.position();
        int available = input.remaining();
        while (stage != Stage.BODY) {
            int end = findLineEnd(available);
            if (end < 0) {
                return false;
            }
            if (end == lineStart || get(end - 1) != '\r') {
                throw bad("a line has to end with CR LF");
            }
            parseLine(lineStart, end - 1);
            lineStart = end + 1;
        }
        return available >= length();
    }

    /** The place of the next line feed, or -1. */
    private int findLineEnd(int available) {
        for (int i = searched; i < available; i++) {
            if (buffer.get(base + i) == '\n') {
                searched = i + 1;
                return i;
            }
        }
        searched = available;
        return -1;
    }

    private void parseLine(int from, int to) throws BadRequestException {
        if (stage == Stage.REQUEST_LINE) {
            if (from == to) {
                // Some old clients send a line break after a body.
                if (++emptyLines > MAX_EMPTY_LINES) {
                    throw bad("empty lines instead of a request");
                }
                return;
            }
            parseRequestLine(from, to);
            stage = Stage.HEADERS;
        } else if (from == to) {
            finishHead(to + 2);
            stage = Stage.BODY;
        } else {
            parseHeader(from, to);
        }
    }

    private void parseRequestLine(int from, int to) throws BadRequestException {
        int methodEnd = from;
        while (methodEnd < to && HttpBytes.isToken(get(methodEnd))) {
            methodEnd++;
        }
        if (methodEnd == from || methodEnd == to || get(methodEnd) != ' ') {
            throw bad("a request begins with a method and a space");
        }
        method = methodOf(from, methodEnd);

        targetStart = methodEnd + 1;
        pathEnd = -1;
        int i = targetStart;
        for (; i < to && get(i) != ' '; i++) {
            byte b = get(i);
            if (b <= ' ' || b == 0x7f || b == '#') {
                throw bad("the address has a character that has to be percent-encoded");
            }
            if (b == '?' && pathEnd < 0) {
                pathEnd = i;
            }
        }
        targetEnd = i;
        if (pathEnd < 0) {
            pathEnd = targetEnd;
        }
        boolean wholeServer = targetEnd - targetStart == 1 && get(targetStart) == '*' && method == HttpMethod.OPTIONS;
        if (targetEnd == targetStart || (get(targetStart) != '/' && !wholeServer)) {
            throw bad("the address has to begin with a slash");
        }
        parseVersion(targetEnd + 1, to);
    }

    private HttpMethod methodOf(int from, int to) {
        for (HttpMethod candidate : HttpMethod.values()) {
            if (candidate != HttpMethod.OTHER && is(from, to, candidate.name())) {
                return candidate;
            }
        }
        return HttpMethod.OTHER;
    }

    private void parseVersion(int from, int to) throws BadRequestException {
        if (is(from, to, "HTTP/1.1")) {
            http10 = false;
        } else if (is(from, to, "HTTP/1.0")) {
            http10 = true;
        } else if (to - from == 8 && is(from, from + 5, "HTTP/")) {
            throw new BadRequestException(HttpStatus.VERSION_NOT_SUPPORTED, "this server speaks HTTP/1.1");
        } else {
            throw bad("the first line has to end with the HTTP version");
        }
    }

    private void parseHeader(int from, int to) throws BadRequestException {
        int nameEnd = from;
        while (nameEnd < to && HttpBytes.isToken(get(nameEnd))) {
            nameEnd++;
        }
        // This also refuses a line that begins with a space, which once continued the line before it.
        if (nameEnd == from || nameEnd == to || get(nameEnd) != ':') {
            throw bad("a header has to begin with its name and a colon");
        }
        int valueStart = nameEnd + 1;
        int valueEnd = to;
        while (valueStart < valueEnd && isBlank(get(valueStart))) {
            valueStart++;
        }
        while (valueEnd > valueStart && isBlank(get(valueEnd - 1))) {
            valueEnd--;
        }
        for (int i = valueStart; i < valueEnd; i++) {
            byte b = get(i);
            if ((b >= 0 && b < ' ' && b != '\t') || b == 0x7f) {
                throw bad("a header has a control character");
            }
        }
        if (headerCount == MAX_HEADERS) {
            throw new BadRequestException(HttpStatus.HEADERS_TOO_LARGE, "more than " + MAX_HEADERS + " headers");
        }
        int entry = headerCount++ * 4;
        headers[entry] = from;
        headers[entry + 1] = nameEnd;
        headers[entry + 2] = valueStart;
        headers[entry + 3] = valueEnd;
        interpret(from, nameEnd, valueStart, valueEnd);
    }

    /** Headers that say where the request ends and what becomes of the connection. */
    private void interpret(int nameStart, int nameEnd, int valueStart, int valueEnd) throws BadRequestException {
        switch (nameEnd - nameStart) {
            case 4 -> {
                if (isIgnoringCase(nameStart, nameEnd, "host")) {
                    hosts++;
                }
            }
            case 6 -> {
                if (isIgnoringCase(nameStart, nameEnd, "expect")) {
                    throw new BadRequestException(HttpStatus.EXPECTATION_FAILED, "send the body without asking first");
                }
            }
            case 10 -> {
                if (isIgnoringCase(nameStart, nameEnd, "connection")) {
                    readConnection(valueStart, valueEnd);
                }
            }
            case 14 -> {
                if (isIgnoringCase(nameStart, nameEnd, "content-length")) {
                    readLength(valueStart, valueEnd);
                }
            }
            case 17 -> {
                if (isIgnoringCase(nameStart, nameEnd, "transfer-encoding")) {
                    hasTransferEncoding = true;
                }
            }
            default -> {
                // Of no interest here; a handler can ask for it.
            }
        }
    }

    private void readLength(int from, int to) throws BadRequestException {
        if (hasLength) {
            throw bad("the length of the body is given twice");
        }
        if (from == to || to - from > 9) {
            throw from == to ? bad("the length of the body is empty") : tooLarge();
        }
        int length = 0;
        for (int i = from; i < to; i++) {
            int digit = get(i) - '0';
            if (digit < 0 || digit > 9) {
                throw bad("the length of the body is not a number");
            }
            length = length * 10 + digit;
        }
        bodyLength = length;
        hasLength = true;
    }

    /** A list such as "keep-alive, Upgrade". */
    private void readConnection(int from, int to) {
        int start = from;
        while (start < to) {
            int end = start;
            while (end < to && get(end) != ',') {
                end++;
            }
            int first = start;
            int last = end;
            while (first < last && isBlank(get(first))) {
                first++;
            }
            while (last > first && isBlank(get(last - 1))) {
                last--;
            }
            saysClose |= isIgnoringCase(first, last, "close");
            saysKeepAlive |= isIgnoringCase(first, last, "keep-alive");
            start = end + 1;
        }
    }

    private void finishHead(int end) throws BadRequestException {
        headLength = end;
        if (hasTransferEncoding) {
            throw hasLength
                    ? bad("a body has a length or a transfer encoding, not both")
                    : new BadRequestException(HttpStatus.NOT_IMPLEMENTED, "send the body with a Content-Length");
        }
        if (hosts > 1 || (hosts == 0 && !http10)) {
            throw bad("a request needs one Host header");
        }
        if (length() > buffer.capacity()) {
            throw tooLarge();
        }
    }

    /** What to answer when the buffer is full and the request has not ended yet. */
    BadRequestException tooLong() {
        return stage == Stage.REQUEST_LINE
                ? new BadRequestException(HttpStatus.URI_TOO_LONG, "the address is too long")
                : new BadRequestException(HttpStatus.HEADERS_TOO_LARGE, "the headers are too long");
    }

    private static BadRequestException tooLarge() {
        return new BadRequestException(HttpStatus.CONTENT_TOO_LARGE, "the body is too large");
    }

    private static BadRequestException bad(String message) {
        return new BadRequestException(HttpStatus.BAD_REQUEST, message);
    }

    private byte get(int place) {
        return buffer.get(base + place);
    }

    private static boolean isBlank(byte b) {
        return b == ' ' || b == '\t';
    }

    private boolean is(int from, int to, String text) {
        return to >= from && HttpBytes.equals(buffer, base + from, base + to, text);
    }

    private boolean isIgnoringCase(int from, int to, String lowerCase) {
        return HttpBytes.equalsIgnoreCase(buffer, base + from, base + to, lowerCase);
    }

    ByteBuffer buffer() {
        return buffer;
    }

    /** Turns a place in the request into a place in the buffer. */
    int at(int place) {
        return base + place;
    }

    HttpMethod method() {
        return method;
    }

    int targetStart() {
        return targetStart;
    }

    int pathEnd() {
        return pathEnd;
    }

    int targetEnd() {
        return targetEnd;
    }

    int headerCount() {
        return headerCount;
    }

    int nameStart(int header) {
        return headers[header * 4];
    }

    int nameEnd(int header) {
        return headers[header * 4 + 1];
    }

    int valueStart(int header) {
        return headers[header * 4 + 2];
    }

    int valueEnd(int header) {
        return headers[header * 4 + 3];
    }

    int headLength() {
        return headLength;
    }

    int bodyLength() {
        return bodyLength;
    }

    /** The whole request in bytes. */
    int length() {
        return headLength + bodyLength;
    }

    /** Whether the client wants to send more requests on this connection. */
    boolean keepsAlive() {
        return !saysClose && (!http10 || saysKeepAlive);
    }

    boolean isHttp10() {
        return http10;
    }
}
