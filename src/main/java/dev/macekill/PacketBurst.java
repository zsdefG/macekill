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
 * <p>Only the render thread ever sends, but the flag is read from the connection mixin on the same
 * call path, so the thread is checked instead of a plain boolean: a packet written from another
 * thread while a burst is in progress must still be flushed on its own.</p>
 */
public final class PacketBurst {

    /** Thread currently allowed to hold back the channel flush, see {@link #begin()}. */
    private static volatile Thread owner;

    private PacketBurst() {
    }

    /**
     * Marks the current thread as writing a burst, so the connection holds the flush back.
     *
     * @return whether this call started the burst, i.e. whether the caller owns the matching
     *         {@link #end()} and the flush
     */
    public static boolean begin() {
        if (owner == Thread.currentThread()) {
            return false;
        }
        owner = Thread.currentThread();
        return true;
    }

    /** Ends the burst; the owner flushes the connection afterwards. */
    public static void end() {
        owner = null;
    }

    /** @return whether the calling thread is in the middle of a burst */
    public static boolean isActive() {
        return owner == Thread.currentThread();
    }
}
