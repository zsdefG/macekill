package dev.macekill.mixin;

import dev.macekill.MaceKill;
import dev.macekill.api.MaceApi;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Watches what the server does with a spoof.
 *
 * <p>A position correction right after one means the fake fall height was rejected, which otherwise
 * just looks like "nothing happened". The mace smash sounds are the opposite signal: the server only
 * plays them when its own {@code fallDistance} was high enough, so hearing one proves the spoof
 * survived.</p>
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {

    @Inject(
            method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
            at = @At("HEAD")
    )
    private void macekill$onServerCorrection(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        // API v2, netty thread: generic receive notification first, then the convenience event, then
        // MaceKill's own diagnostics. Subscribers must not touch world state here (see EventBus docs).
        MaceApi.events().emitReceivePacket(packet);
        MaceApi.events().emitServerCorrection(packet.getX(), packet.getY(), packet.getZ());
        MaceKill.get().diagnostics().correction(packet.getX(), packet.getY(), packet.getZ());
    }

    @Inject(
            method = "handleSoundEvent(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V",
            at = @At("HEAD")
    )
    private void macekill$onSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        MaceApi.events().emitReceivePacket(packet);
        MaceKill.get().diagnostics().sound(packet.getSound().value());
    }
}
