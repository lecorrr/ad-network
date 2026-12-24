package dev.tkachuk.adnet.http;

import java.nio.ByteBuffer;

/**
 * A request, read where it lies in the connection's buffer. There is one object per connection, filled anew for each
 * request, so nothing taken from it is good after the handler has returned.
 */
public final class HttpRequest {

    private final RequestParser parser;

    HttpRequest(RequestParser parser) {
        this.parser = parser;
    }

    public HttpMethod method() {
        return parser.method();
    }

    /** Whether the path, as it was sent and without the query, is {@code path}. */
    public boolean isPath(String path) {
        return HttpBytes.equals(parser.buffer(), parser.at(parser.targetStart()), parser.at(parser.pathEnd()), path);
    }

    /** The path as it was sent, for messages and logs. */
    public String path() {
        TextView view = new TextView();
        view.set(parser.buffer(), parser.at(parser.targetStart()), parser.at(parser.pathEnd()));
        return view.toString();
    }

    /** Points {@code view} at the first header with this name, given in lower case. False if there is none. */
    public boolean header(String lowerCaseName, TextView view) {
        ByteBuffer buffer = parser.buffer();
        for (int i = 0; i < parser.headerCount(); i++) {
            if (HttpBytes.equalsIgnoreCase(
                    buffer, parser.at(parser.nameStart(i)), parser.at(parser.nameEnd(i)), lowerCaseName)) {
                view.set(buffer, parser.at(parser.valueStart(i)), parser.at(parser.valueEnd(i)));
                return true;
            }
        }
        return false;
    }

    /** Points {@code view} at the first parameter of the query with this name, still encoded. False if there is none. */
    public boolean parameter(String name, TextView view) {
        ByteBuffer buffer = parser.buffer();
        int end = parser.at(parser.targetEnd());
        int start = parser.at(parser.pathEnd()) + 1;
        while (start < end) {
            int stop = start;
            int equals = -1;
            while (stop < end && buffer.get(stop) != '&') {
                if (equals < 0 && buffer.get(stop) == '=') {
                    equals = stop;
                }
                stop++;
            }
            int nameEnd = equals < 0 ? stop : equals;
            if (HttpBytes.equals(buffer, start, nameEnd, name)) {
                view.set(buffer, Math.min(nameEnd + 1, stop), stop);
                return true;
            }
            start = stop + 1;
        }
        return false;
    }

    /** The body, empty if there is none. */
    public ByteBuffer body() {
        return parser.buffer()
                .slice(parser.at(parser.headLength()), parser.bodyLength())
                .asReadOnlyBuffer();
    }
}
