package eu.siacs.conversations.services;

/**
 * Abstraction over the underlying WebSocket used to talk to a paired
 * companion browser. Today there are two implementations:
 *
 *   - the inbound NanoWSD socket inside {@link CompanionHttpServer} (LAN mode)
 *   - the outbound OkHttp socket inside CompanionRelayClient (relay mode)
 *
 * Both flow through the same {@link CompanionHttpServer.OnMessageListener},
 * are stored in the same connected-sessions maps, and receive the same
 * {@code sendEncrypted} / {@code broadcast*} traffic. The only thing that
 * differs is who owns the TCP connection.
 */
public interface CompanionTransport {
    void sendText(String payload);
    /** Best-effort binary frame send. Used for chunked media so payload bytes
     *  don't pay the 4/3 base64 inflation tax. Swallows IO errors. */
    void sendBinary(byte[] payload);
    /**
     * Bytes already handed to this transport but not yet flushed to the wire —
     * the unsent backlog. Used by streamed media to apply backpressure so a
     * large file can't outrun the link. Relay mode reports OkHttp's in-memory
     * send-queue size (which OkHttp self-closes the socket over at 16 MiB);
     * LAN mode writes synchronously (its own backpressure) and returns 0.
     */
    long bufferedAmount();
    boolean isOpen();
    void close();
    /** Default-session-name fallback; null if no useful identifier is available. */
    String getRemoteId();
    /** HTTP Host header (LAN only; null for relay). */
    String getHostHeader();
}
