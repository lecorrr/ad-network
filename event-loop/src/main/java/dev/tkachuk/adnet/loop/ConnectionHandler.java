package dev.tkachuk.adnet.loop;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/** What a protocol does with one connection. Everything is called on the connection's loop. */
public interface ConnectionHandler {

    /**
     * There are bytes to read. The handler takes complete messages and leaves the rest in the buffer, where it is offered
     * again, together with what arrives later. It stops taking messages while {@link TcpConnection#isCongested()}; it is
     * called again when the client has read enough of the answers.
     *
     * <p>The buffer belongs to the connection and is only good until this method returns.
     */
    void onData(ByteBuffer input);

    /** The connection is gone. Called once, with the reason if it was not a normal end. */
    default void onClosed(@Nullable IOException reason) {}

    /** Makes the handler of a new connection. */
    interface Factory {
        ConnectionHandler create(TcpConnection connection);
    }
}
