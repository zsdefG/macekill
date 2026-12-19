package dev.macekill.mixin;

import dev.macekill.MaceKill;
import dev.macekill.api.MaceApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The single choke point for everything that has to happen around outgoing packets.
 *
 * <p>Movement packets are counted here, whoever sends them. The server allows {@code 100 * q}
 * squared blocks of movement per tick, where {@code q} is the number of movement packets it received
 * since the tick started; more than five packets and it falls back to one. That budget is shared
 * with every other mod that spoofs movement (LiquidBounce's {@code Criticals} sends three packets
 * before each attack), so the spoof has to know how many are already in flight before choosing its
 * own packet count and height.</p>
 *
 * <p>Attack packets are intercepted here for a different reason. Not every attack is built by
 * {@code MultiPlayerGameMode#attack}: LiquidBounce's {@code KillAura} goes through
 * {@code CombatExtensionsKt.attack}, which assembles the packet itself and hands it straight to the
 * connection. Hooking the send call catches both paths, and it is still early enough to put the fake
 * fall in front of the hit (the packet has been built but not written to the socket yet).</p>
 *
 * <p>The attack branch is also where the charge gate lives: while it holds, the packet is cancelled
 * outright ({@code ci.cancel()}), which is what turns a twenty-CPS attack stream into one charged
 * smash at a time. See {@link MaceKill#suppressUnchargedAttack()}.</p>
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonPacketListenerMixin {

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void macekill$beforeSend(Packet<?> packet, CallbackInfo ci) {
        // API v2: a consumer may veto any outgoing packet - MaceAura cancels its own movement while
        // charging. With no subscribers this is one isEmpty() check and the packet path is unchanged,
        // and the default answer is always "send".
        if (MaceApi.events().emitSendPacket(packet)) {
            ci.cancel();
            return;
        }
        if (packet instanceof ServerboundMovePlayerPacket) {
            MaceKill.get().onMovePacketSent();
            return;
        }
        if (packet instanceof ServerboundInteractPacket interact && isAttack(interact)) {
            // API v2: attack-attempt veto. Runs for vanilla attacks and for mods that build the
            // interact packet themselves; the target is resolved here so the consumer does not have
            // to know about packet internals. Note this also sees MaceKill's own shield-break swing.
            if (MaceApi.events().emitAttackAttempt(entity(entityId(interact)))) {
                ci.cancel();
                return;
            }
            // Charge gate: an automatic attack stream is held in the client until the attack gauge is
            // full, so every swing that does leave gets the 1.5x crit. Cancelling here means the
            // packet never reaches the socket -- no spoof budget, no throttle window, and the server
            // never sees a half-charged hit at all.
            if (MaceKill.get().suppressUnchargedAttack()) {
                ci.cancel();
                // The gate runs before onAttackPacket() for this same packet, so there is normally
                // no spoof to unwind. onAttackPacketCancelled() only cleans up when a spoof really
                // is pending - calling afterAttack() unconditionally here rolled back transaction
                // state (slot/sprint/hand/elytra lease) that could belong to another attack.
                MaceKill.get().onAttackPacketCancelled();
                return;
            }
            MaceKill.get().onAttackPacket(entityId(interact));
        }
    }

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("RETURN"))
    private void macekill$afterSend(Packet<?> packet, CallbackInfo ci) {
        // Only the attack packet itself, not the movement packets the spoof sent from the HEAD
        // hook above: those re-enter this method and must not clear the fake fall early.
        if (packet instanceof ServerboundInteractPacket interact && isAttack(interact)) {
            MaceKill.get().afterAttack();
        }
    }

    /**
     * @return whether the packet is an attack and not a right click on an entity
     */
    private static boolean isAttack(ServerboundInteractPacket packet) {
        // The action type is package private, but dispatch() is public and hands the answer over as
        // a callback: only the attack action calls onAttack().
        AttackProbe probe = new AttackProbe();
        packet.dispatch(probe);
        return probe.attack;
    }

    private static int entityId(ServerboundInteractPacket packet) {
        return ((ServerboundInteractPacketAccessor) (Object) packet).macekill$entityId();
    }

    /** Resolves the packet's target for the v2 attack event; {@code null} when it is not in the level. */
    private static @Nullable Entity entity(int id) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.level == null ? null : minecraft.level.getEntity(id);
    }

    private static final class AttackProbe implements ServerboundInteractPacket.Handler {

        private boolean attack;

        @Override
        public void onInteraction(InteractionHand hand) {
        }

        @Override
        public void onInteraction(InteractionHand hand, Vec3 location) {
        }

        @Override
        public void onAttack() {
            attack = true;
        }
    }
}
