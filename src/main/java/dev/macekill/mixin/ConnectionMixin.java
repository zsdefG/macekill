package dev.macekill.mixin;

import dev.macekill.PacketBurst;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Holds the channel flush back while a spoof burst is being written.
 *
 * <p>{@code Connection#send} flushes by default, so a burst of four movement packets becomes four
 * TCP segments written microseconds apart. The server only measures them against one tick if it
 * reads and schedules them together; a segment that arrives after the tick boundary makes the
 * landing packet the first packet of a fresh tick, nineteen blocks away from where that tick
 * started, and the server answers with a teleport back to the fake summit. One flush at the end of
 * the burst collapses the writes into a single segment.</p>
 */
@Mixin(Connection.class)
public abstract class ConnectionMixin {

    @ModifyVariable(
            method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;Z)V",
            at = @At("HEAD"),
            argsOnly = true
    )
    private boolean macekill$holdFlushForBurst(boolean flush) {
        return flush && !PacketBurst.isActive();
    }
}
