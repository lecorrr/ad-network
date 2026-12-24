package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * A part of a request, read where it lies. Taking a header or a parameter out as a {@link String} copies it; a handler
 * that is called a hundred thousand times a second keeps one view per value instead and lets the request fill it.
 *
 * <p>Like the request, a view is good until the handler returns.
 */
public final class TextView {

    private static final ByteBuffer NOTHING = ByteBuffer.allocate(0);

    private ByteBuffer buffer = NOTHING;
    private int from;
    private int to;

    void set(ByteBuffer buffer, int from, int to) {
        this.buffer = buffer;
        this.from = from;
        this.to = to;
    }

    public int length() {
        return to - from;
    }

    public byte at(int index) {
        if (index < 0 || index >= to - from) {
            throw new IndexOutOfBoundsException(index);
        }
        return buffer.get(from + index);
    }

    /** Whether this is {@code text}, which has to be ASCII. */
    public boolean is(String text) {
        return HttpBytes.equals(buffer, from, to, text);
    }

    /** Whether {@code text}, which has to be ASCII, stands at {@code index}. */
    public boolean has(String text, int index) {
        int start = from + index;
        return index >= 0
                && start + text.length() <= to
                && HttpBytes.equals(buffer, start, start + text.length(), text);
    }

    /** Where {@code text}, which has to be ASCII, begins from {@code start} on; -1 if it does not occur. */
    public int indexOf(String text, int start) {
        for (int i = Math.max(start, 0); i + text.length() <= length(); i++) {
            if (has(text, i)) {
                return i;
            }
        }
        return -1;
    }

    /** Makes this view a part of itself. */
    public TextView narrow(int start, int end) {
        checkPart(start, end);
        int base = from;
        from = base + start;
        to = base + end;
        return this;
    }

    private void checkPart(int start, int end) {
        if (start < 0 || end < start || end > length()) {
            throw new IndexOutOfBoundsException(start + " to " + end + " of " + length());
        }
    }

    /** The decimal number that is written here, or -1 if it is not one from 0 to 2^31 - 1. */
    public int toInt() {
        if (length() < 1 || length() > 10) {
            return -1;
        }
        long value = 0;
        for (int i = from; i < to; i++) {
            int digit = buffer.get(i) - '0';
            if (digit < 0 || digit > 9) {
                return -1;
            }
            value = value * 10 + digit;
        }
        return value > Integer.MAX_VALUE ? -1 : (int) value;
    }

    /**
     * Undoes the percent encoding of a query, where "+" is a space, for the characters from {@code start} to {@code end}.
     *
     * @return the number of bytes written to {@code target}, or -1 if the encoding is broken or there is no room
     */
    public int decode(int start, int end, byte[] target) {
        checkPart(start, end);
        int stop = from + end;
        int length = 0;
        for (int i = from + start; i < stop; i++) {
            if (length == target.length) {
                return -1;
            }
            byte b = buffer.get(i);
            if (b == '%') {
                if (i + 2 >= stop) {
                    return -1;
                }
                int high = Character.digit(buffer.get(i + 1), 16);
                int low = Character.digit(buffer.get(i + 2), 16);
                if (high < 0 || low < 0) {
                    return -1;
                }
                b = (byte) (high << 4 | low);
                i += 2;
            } else if (b == '+') {
                b = ' ';
            }
            target[length++] = b;
        }
        return length;
    }

    /** The decoded text, or null if its encoding is broken. */
    public @Nullable String decoded() {
        byte[] bytes = new byte[length()];
        int length = decode(0, length(), bytes);
        return length < 0 ? null : new String(bytes, 0, length, UTF_8);
    }

    @Override
    public String toString() {
        byte[] bytes = new byte[length()];
        buffer.get(from, bytes);
        return new String(bytes, ISO_8859_1);
    }
}
