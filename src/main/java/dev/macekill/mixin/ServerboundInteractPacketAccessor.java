package dev.macekill.mixin;

import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads the entity id out of an outgoing interact packet.
 *
 * <p>{@code ServerboundInteractPacket} only exposes {@code getTarget(ServerLevel)}, which a client
 * has no instance of, so the id is the one thing the hook needs and cannot ask for. An accessor is
 * cheaper and far less brittle than poking at the field reflectively.</p>
 */
@Mixin(ServerboundInteractPacket.class)
public interface ServerboundInteractPacketAccessor {

    @Accessor("entityId")
    int macekill$entityId();
}
