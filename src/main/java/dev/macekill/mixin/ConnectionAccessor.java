package dev.macekill.mixin;

import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the {@code Connection} behind a packet listener.
 *
 * <p>{@code ClientCommonPacketListenerImpl} keeps it in a protected field and offers no getter, and
 * the spoof needs it to release the flush it held back for the burst - the listener itself only
 * knows how to send packets, not how to flush the ones already written.</p>
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public interface ConnectionAccessor {

    @Accessor("connection")
    Connection macekill$connection();
}
