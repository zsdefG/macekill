package dev.macekill;

/**
 * Holds the channel flush back while a spoof burst is being written.
 *
 * <p>{@code Connection#send} flushes every packet by default, so a burst of four movement packets
 * becomes four TCP segments written microseconds apart. The server measures them against one tick
 * only if it reads and schedules them together; a segment that arrives after the tick boundary makes
 * the landing packet the first packet of a fresh tick, measured from the fake summit with a budget
 * of one, and the server answers with a teleport. One flush at the end of the burst collapses the
 * writes into a single segment, which shrinks that window to the time of a single read.</p>
 *
 * <p>The burst state is per thread ({@link ThreadLocal} depth), not one global owner field: the
 * spoof is written from the client thread, and a packet written concurrently from another thread
 * must neither see this thread's hold-back nor clear it. Nested bursts on the same thread are
 * counted so an inner {@link #end()} cannot release the outer burst's flush hold.</p>
 */
public final class PacketBurst {

    /** Nesting depth of the burst on the calling thread; 0 outside a burst. */
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private PacketBurst() {
    }

    /**
     * Marks the current thread as writing a burst, so the connection holds the flush back.
     *
     * @return whether this call started the burst, i.e. whether the caller owns the matching
     *         {@link #end()} and the flush
     */
    public static boolean begin() {
        int depth = DEPTH.get();
        DEPTH.set(depth + 1);
        return depth == 0;
    }

    /** Ends one nesting level of the burst; the owner flushes the connection afterwards. */
    public static void end() {
        int depth = DEPTH.get();
        if (depth <= 1) {
            DEPTH.remove();
        } else {
            DEPTH.set(depth - 1);
        }
    }

    /** @return whether the calling thread is in the middle of a burst */
    public static boolean isActive() {
        return DEPTH.get() > 0;
    }
}
