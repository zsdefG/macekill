package dev.macekill.api;

import net.minecraft.network.protocol.Packet;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Client-side event bus shared by every mod that registers with NightX.
 *
 * <p><b>API v2</b> adds the four event surfaces MaceAura needs to build a charge module on top of
 * MaceKill - packet send (cancellable), packet receive, attack attempt (cancellable) and the
 * server-correction convenience event. Everything from v1 ({@link #onTick}) is untouched, and
 * {@code MaceApi.isCompatible(1)} still returns {@code true}.</p>
 *
 * <h2>Thread model (read this before subscribing)</h2>
 *
 * <table border="1">
 *   <caption>Where each callback runs</caption>
 *   <tr><th>Callback</th><th>Thread</th><th>May touch the world?</th></tr>
 *   <tr><td>{@link #onTick}</td><td>client (render) thread</td><td>yes</td></tr>
 *   <tr><td>{@link #onSendPacket}</td><td>thread that called {@code Connection#send} - in practice
 *       the client thread for vanilla and every normal mod, but a mod that sends from a worker
 *       thread is seen on that worker thread</td><td>no world mutation; read-only inspection
 *       only, and never call back into {@code send}</td></tr>
 *   <tr><td>{@link #onAttackAttempt}</td><td>same thread as the outgoing attack packet, i.e. the
 *       client thread in practice</td><td>no world mutation</td></tr>
 *   <tr><td>{@link #onReceivePacket}</td><td><b>netty thread</b> - the packet handler's HEAD is
 *       still off-thread; the client thread only runs after
 *       {@code PacketUtils.ensureRunningOnSameThread} re-dispatches</td><td><b>no</b>: do not read
 *       or write blocks, entities, the player or open screens here. Copy the values you need
 *       (coordinates, ids) and queue the rest onto the next client tick.</td></tr>
 *   <tr><td>{@link #onServerCorrection}</td><td><b>netty thread</b> (same HEAD injection as above)
 *       </td><td><b>no</b>, same rule as {@link #onReceivePacket}</td></tr>
 * </table>
 *
 * <p>Callbacks are invoked directly, not queued: queueing would add a tick of latency to the very
 * decisions that must happen inside the packet path (cancelling a movement packet or an attack).
 * The price is the thread contract above, which is why it is stated here rather than left to the
 * consumer's guesswork.</p>
 *
 * <p>Listeners that throw are isolated: the exception is logged and that listener is dropped, so
 * one broken consumer cannot stop the others or crash the client. Registration is thread safe
 * (copy-on-write lists); registration from a mod initialiser is the expected usage.</p>
 *
 * <p>Cost when nobody subscribes is one {@code isEmpty()} check per listener list per packet; the
 * loops are only entered when the list is non-empty, and a cancelled send is simply
 * {@code false} (never cancel) when there are no subscribers.</p>
 */
public final class EventBus {

    /** Called once per client tick, on the client thread. */
    public interface TickListener {
        void onClientTick();
    }

    /**
     * Called before an outgoing packet is written.
     *
     * <p>Return {@code true} to cancel it - the packet never reaches the socket and no server-side
     * effect happens. Runs on the sending thread; see the class documentation for the thread
     * contract.</p>
     */
    public interface SendPacketListener {
        boolean onSendPacket(Packet<?> packet);
    }

    /**
     * Called after a packet was handed to its handler.
     *
     * <p>Runs on the <b>netty thread</b>; subscribers must not touch world state (see class
     * documentation).</p>
     */
    public interface ReceivePacketListener {
        void onReceivePacket(Packet<?> packet);
    }

    /**
     * Called before an attack packet is sent, for attacks built by vanilla
     * ({@code MultiPlayerGameMode#attack}) and by mods that assemble the interact packet themselves.
     *
     * <p>Return {@code true} to cancel the swing. Runs on the sending thread.</p>
     */
    public interface AttackAttemptListener {
        boolean onAttackAttempt(@Nullable Entity target);
    }

    /**
     * Convenience event for a server position correction
     * ({@code ClientboundPlayerPositionPacket}), fired right after {@link #onReceivePacket}.
     *
     * <p>Runs on the <b>netty thread</b>; only the coordinates are handed over so a subscriber does
     * not need the packet object.</p>
     */
    public interface ServerCorrectionListener {
        void onServerCorrection(double x, double y, double z);
    }

    private final List<TickListener> tickListeners = new CopyOnWriteArrayList<>();
    private final List<SendPacketListener> sendListeners = new CopyOnWriteArrayList<>();
    private final List<ReceivePacketListener> receiveListeners = new CopyOnWriteArrayList<>();
    private final List<AttackAttemptListener> attackListeners = new CopyOnWriteArrayList<>();
    private final List<ServerCorrectionListener> correctionListeners = new CopyOnWriteArrayList<>();

    // ---------------------------------------------------------------- v1

    /** Registers a tick listener; returns it so callers can keep a handle for removal. */
    public TickListener onTick(TickListener listener) {
        tickListeners.add(listener);
        return listener;
    }

    public void removeTick(TickListener listener) {
        tickListeners.remove(listener);
    }

    /** Dispatches one tick to every listener. Called by MaceKill's own client tick hook. */
    public void emitTick() {
        for (TickListener listener : tickListeners) {
            try {
                listener.onClientTick();
            } catch (RuntimeException exception) {
                tickListeners.remove(listener);
                System.err.println("[NightX] tick listener failed and was removed: " + exception);
            }
        }
    }

    public int tickListenerCount() {
        return tickListeners.size();
    }

    // ---------------------------------------------------------------- v2

    public SendPacketListener onSendPacket(SendPacketListener listener) {
        sendListeners.add(listener);
        return listener;
    }

    public void removeSendPacket(SendPacketListener listener) {
        sendListeners.remove(listener);
    }

    /**
     * Lets every subscriber veto an outgoing packet.
     *
     * @return {@code true} when at least one subscriber cancelled the packet
     */
    public boolean emitSendPacket(Packet<?> packet) {
        if (sendListeners.isEmpty()) {
            return false;
        }
        boolean cancelled = false;
        for (SendPacketListener listener : sendListeners) {
            try {
                if (listener.onSendPacket(packet)) {
                    cancelled = true;
                }
            } catch (RuntimeException exception) {
                sendListeners.remove(listener);
                System.err.println("[NightX] send listener failed and was removed: " + exception);
            }
        }
        return cancelled;
    }

    public ReceivePacketListener onReceivePacket(ReceivePacketListener listener) {
        receiveListeners.add(listener);
        return listener;
    }

    public void removeReceivePacket(ReceivePacketListener listener) {
        receiveListeners.remove(listener);
    }

    /** Notifies every subscriber of an arrived packet. Netty thread - see class documentation. */
    public void emitReceivePacket(Packet<?> packet) {
        if (receiveListeners.isEmpty()) {
            return;
        }
        for (ReceivePacketListener listener : receiveListeners) {
            try {
                listener.onReceivePacket(packet);
            } catch (RuntimeException exception) {
                receiveListeners.remove(listener);
                System.err.println("[NightX] receive listener failed and was removed: " + exception);
            }
        }
    }

    public AttackAttemptListener onAttackAttempt(AttackAttemptListener listener) {
        attackListeners.add(listener);
        return listener;
    }

    public void removeAttackAttempt(AttackAttemptListener listener) {
        attackListeners.remove(listener);
    }

    /**
     * Lets every subscriber veto an attack before its packet is sent.
     *
     * @return {@code true} when at least one subscriber cancelled the swing
     */
    public boolean emitAttackAttempt(@Nullable Entity target) {
        if (attackListeners.isEmpty()) {
            return false;
        }
        boolean cancelled = false;
        for (AttackAttemptListener listener : attackListeners) {
            try {
                if (listener.onAttackAttempt(target)) {
                    cancelled = true;
                }
            } catch (RuntimeException exception) {
                attackListeners.remove(listener);
                System.err.println("[NightX] attack listener failed and was removed: " + exception);
            }
        }
        return cancelled;
    }

    public ServerCorrectionListener onServerCorrection(ServerCorrectionListener listener) {
        correctionListeners.add(listener);
        return listener;
    }

    public void removeServerCorrection(ServerCorrectionListener listener) {
        correctionListeners.remove(listener);
    }

    /** Fires the correction event. Netty thread - see class documentation. */
    public void emitServerCorrection(double x, double y, double z) {
        if (correctionListeners.isEmpty()) {
            return;
        }
        for (ServerCorrectionListener listener : correctionListeners) {
            try {
                listener.onServerCorrection(x, y, z);
            } catch (RuntimeException exception) {
                correctionListeners.remove(listener);
                System.err.println("[NightX] correction listener failed and was removed: " + exception);
            }
        }
    }

    /** Subscriber counts, useful for a consumer's own diagnostics. */
    public int sendListenerCount() {
        return sendListeners.size();
    }

    public int receiveListenerCount() {
        return receiveListeners.size();
    }

    public int attackListenerCount() {
        return attackListeners.size();
    }

    public int correctionListenerCount() {
        return correctionListeners.size();
    }
}
