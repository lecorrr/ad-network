package dev.tkachuk.adnet.http;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.tkachuk.adnet.loop.ConnectionHandler;
import dev.tkachuk.adnet.loop.TcpConnection;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.ByteBuffer;

/** Turns the bytes of one connection into requests, and gives them to the handler one after another. */
final class HttpConnection implements ConnectionHandler {

    private static final Logger LOG = System.getLogger(HttpConnection.class.getName());

    private final TcpConnection connection;
    private final HttpHandler handler;
    private final HttpResponse response;
    private final RequestParser parser = new RequestParser();
    private final HttpRequest request = new HttpRequest(parser);

    HttpConnection(TcpConnection connection, HttpHandler handler, HttpResponse response) {
        this.connection = connection;
        this.handler = handler;
        this.response = response;
    }

    @Override
    public void onData(ByteBuffer input) {
        while (input.hasRemaining() && !connection.isCongested()) {
            try {
                if (!parser.parse(input)) {
                    if (input.position() == 0 && input.limit() == input.capacity()) {
                        throw parser.tooLong();
                    }
                    return;
                }
            } catch (BadRequestException e) {
                refuse(e.status(), e.reason());
                return;
            }
            int next = input.position() + parser.length();
            boolean last = !parser.keepsAlive() || connection.isFinishing();
            answer(last);
            input.position(next);
            parser.reset();
            if (last) {
                connection.finish();
                return;
            }
        }
    }

    private void answer(boolean last) {
        boolean withoutBody = parser.method() == HttpMethod.HEAD;
        response.begin(connection, withoutBody, last, parser.isHttp10());
        try {
            handler.handle(request, response);
        } catch (RuntimeException e) {
            LOG.log(Level.ERROR, "the handler failed for " + parser.method() + " " + request.path(), e);
            if (response.sent() == null) {
                response.begin(connection, withoutBody, last, parser.isHttp10());
                response.send(HttpStatus.INTERNAL_SERVER_ERROR);
            }
        }
        if (response.sent() == null) {
            LOG.log(Level.ERROR, "the handler gave no answer to " + parser.method() + " " + request.path());
            response.send(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /** It is not certain where the next request begins, so there will be none on this connection. */
    private void refuse(HttpStatus status, String why) {
        response.begin(connection, false, true, false);
        response.send(status, ContentType.TEXT, ByteBuffer.wrap((why + "\n").getBytes(UTF_8)));
        connection.finish();
    }
}
