package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.US_ASCII;

import dev.tkachuk.adnet.loop.TcpConnection;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * The answer to one request. A loop has one of these and uses it for all its connections, one request after another.
 *
 * <p>First the headers with {@code add}, then exactly one {@code send}.
 */
public final class HttpResponse {

    private static final byte[] DATE = "Date: ".getBytes(US_ASCII);
    private static final byte[] CONTENT_TYPE = "Content-Type: ".getBytes(US_ASCII);
    private static final byte[] CONTENT_LENGTH = "Content-Length: ".getBytes(US_ASCII);
    private static final byte[] CLOSE = "Connection: close\r\n".getBytes(US_ASCII);
    private static final byte[] KEEP_ALIVE = "Connection: keep-alive\r\n".getBytes(US_ASCII);
    private static final byte[] LINE_END = "\r\n".getBytes(US_ASCII);
    private static final ByteBuffer EMPTY = ByteBuffer.allocate(0);

    /** More than all fixed parts of a head together: the first line, the date, the type, the length and the rest. */
    private static final int FIXED_HEAD_BYTES = 256;

    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.ofPattern(
                    "EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    private final LongSupplier clockMillis;
    private long dateSecond = Long.MIN_VALUE;
    private byte[] date = new byte[0];

    private byte[] extra = new byte[512];
    private int extraLength;

    private @Nullable TcpConnection connection;
    private boolean withoutBody;
    private boolean last;
    private boolean http10;
    private @Nullable HttpStatus sent;

    HttpResponse(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** Makes this the answer to the next request. */
    void begin(TcpConnection connection, boolean withoutBody, boolean last, boolean http10) {
        this.connection = connection;
        this.withoutBody = withoutBody;
        this.last = last;
        this.http10 = http10;
        this.extraLength = 0;
        this.sent = null;
    }

    public HttpResponse add(HttpHeader header) {
        append(header.line());
        return this;
    }

    /** For a value that is different every time. One that could break out of its line is refused. */
    public HttpResponse add(String name, String value) {
        return add(HttpHeader.of(name, value));
    }

    /** An answer without a body. */
    public void send(HttpStatus status) {
        send(status, null, EMPTY);
    }

    /** Sends what is left in {@code body}, from its position to its limit. */
    public void send(HttpStatus status, @Nullable ContentType type, ByteBuffer body) {
        TcpConnection target = connection;
        if (target == null || sent != null) {
            throw new IllegalStateException("one request gets one answer");
        }
        sent = status;
        int bodyLength = body.remaining();
        ByteBuffer out = target.output(FIXED_HEAD_BYTES + extraLength + (withoutBody ? 0 : bodyLength));
        out.put(status.line());
        out.put(DATE).put(date()).put(LINE_END);
        if (type != null) {
            out.put(CONTENT_TYPE).put(type.value()).put(LINE_END);
        }
        // RFC 9110, section 8.6: no length with 204, which cannot have a body.
        if (status != HttpStatus.NO_CONTENT) {
            putNumber(out.put(CONTENT_LENGTH), bodyLength);
            out.put(LINE_END);
        }
        if (last) {
            out.put(CLOSE);
        } else if (http10) {
            out.put(KEEP_ALIVE);
        }
        out.put(extra, 0, extraLength).put(LINE_END);
        if (!withoutBody) {
            out.put(body);
        }
    }

    /** What was sent, or null while nothing has been. */
    public @Nullable HttpStatus sent() {
        return sent;
    }

    private void append(byte[] bytes) {
        if (extraLength + bytes.length > extra.length) {
            extra = Arrays.copyOf(extra, Math.max(extra.length * 2, extraLength + bytes.length));
        }
        System.arraycopy(bytes, 0, extra, extraLength, bytes.length);
        extraLength += bytes.length;
    }

    private byte[] date() {
        long second = Math.floorDiv(clockMillis.getAsLong(), 1000L);
        if (second != dateSecond) {
            dateSecond = second;
            date = HTTP_DATE.format(Instant.ofEpochSecond(second)).getBytes(US_ASCII);
        }
        return date;
    }

    static void putNumber(ByteBuffer out, int number) {
        int divisor = 1;
        while (number / divisor >= 10) {
            divisor *= 10;
        }
        for (; divisor > 0; divisor /= 10) {
            out.put((byte) ('0' + number / divisor % 10));
        }
    }
}
