package dev.tkachuk.adnet.loop;

import java.time.Duration;

/**
 * Limits of a server's connections. Each one is there because a client can otherwise make the server hold something for
 * ever: a socket, a buffer or an answer nobody reads.
 *
 * @param maxConnections further connections are closed at once
 * @param messageBytes the longest message; a connection's input buffer has this size
 * @param unsentBytes a connection with this much waiting to be sent is not read from until the client has caught up
 * @param messageTimeout from the first byte of a message to its last
 * @param idleTimeout a connection without a message is closed after this time
 * @param writeTimeout a client that takes nothing for this long is given up
 */
public record TcpSettings(
        int maxConnections,
        int messageBytes,
        int unsentBytes,
        Duration messageTimeout,
        Duration idleTimeout,
        Duration writeTimeout) {

    public TcpSettings {
        requirePositive("maxConnections", maxConnections);
        requirePositive("messageBytes", messageBytes);
        requirePositive("unsentBytes", unsentBytes);
        requirePositive("messageTimeout", messageTimeout.toNanos());
        requirePositive("idleTimeout", idleTimeout.toNanos());
        requirePositive("writeTimeout", writeTimeout.toNanos());
        if (messageBytes > 1 << 20) {
            throw new IllegalArgumentException("messageBytes must be at most 1 MiB, not " + messageBytes);
        }
    }

    private static void requirePositive(String name, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive, not " + value);
        }
    }

    public static TcpSettings defaults() {
        return new TcpSettings(
                10_000, 16 << 10, 256 << 10, Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofSeconds(30));
    }
}
