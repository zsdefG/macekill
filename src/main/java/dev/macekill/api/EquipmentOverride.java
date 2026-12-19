package dev.macekill.api;

import dev.macekill.ElytraAssist;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * One implementation of the temporary equipment operations add-ons share with the host:
 * wearing an elytra for a burst ({@link #wearElytra}) and borrowing the mace for one strike
 * ({@link MaceHand}). Both keep their own restore state so a failed restore is retried by the
 * caller's per-tick safety net instead of being silently forgotten.
 */
public final class EquipmentOverride {

    private EquipmentOverride() {
    }

    // --- elytra -----------------------------------------------------------------

    /** @return whether the chest slot already holds an elytra that can actually fly */
    public static boolean chestHasElytra(LocalPlayer player) {
        return ElytraAssist.get().chestHasElytra(player);
    }

    /**
     * Puts a flyable elytra in the chest slot, moving the chestplate aside.
     *
     * @return {@code null} on success, otherwise the condition that stopped the swap for logging
     */
    public static String wearElytra(LocalPlayer player, Minecraft minecraft) {
        return ElytraAssist.get().wear(player, minecraft);
    }

    /** Replays the recorded chest clicks in reverse; safe when nothing is pending. */
    public static void restoreElytra(LocalPlayer player, Minecraft minecraft) {
        ElytraAssist.get().restore(player, minecraft);
    }

    /** @return whether an elytra swap is still waiting to be undone */
    public static boolean hasPendingElytra() {
        return ElytraAssist.get().isPending();
    }

    /**
     * Keeps a worn elytra on across ticks for {@code millis}. The host's per-tick safety net skips
     * its restore while the hold is live, so a consumer that rides a glide over many ticks (a
     * MaceAura charge climb) is not stripped of the elytra on the very next client tick.
     */
    public static void holdElytra(long millis) {
        ElytraAssist.get().holdFor(millis);
    }

    // --- mace hand borrow ---------------------------------------------------------

    /**
     * Puts a mace into the server's main hand for exactly one strike, then puts everything back.
     *
     * <p>{@code MultiPlayerGameMode#attack} begins with {@code ensureHasSentCarriedItem()}, which
     * re-sends whatever slot the client has selected and would undo a silent switch; moving
     * {@code inventory.selected} itself is what survives that call. The offhand case sends the
     * F-key swap action instead, because the attack packet carries no hand field.</p>
     */
    public static final class MaceHand {

        /** Slot to restore, -1 when the hotbar was not touched. */
        private int restoreSlot = -1;

        /** Whether the hands are swapped and have to be swapped back. */
        private boolean swapped;

        public boolean begin(LocalPlayer player, ClientPacketListener connection) {
            restoreSlot = -1;
            swapped = false;

            if (player.getMainHandItem().is(Items.MACE)) {
                return true;
            }
            for (int slot = 0; slot < 9; slot++) {
                ItemStack stack = player.getInventory().items.get(slot);
                if (stack.is(Items.MACE)) {
                    restoreSlot = player.getInventory().selected;
                    player.getInventory().selected = slot;
                    connection.send(new ServerboundSetCarriedItemPacket(slot));
                    return true;
                }
            }
            if (player.getOffhandItem().is(Items.MACE)) {
                connection.send(new ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                        BlockPos.ZERO, Direction.DOWN));
                swapped = true;
                return true;
            }
            return false;
        }

        public void end(LocalPlayer player, ClientPacketListener connection) {
            if (restoreSlot >= 0) {
                player.getInventory().selected = restoreSlot;
                connection.send(new ServerboundSetCarriedItemPacket(restoreSlot));
                restoreSlot = -1;
            }
            if (swapped) {
                connection.send(new ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                        BlockPos.ZERO, Direction.DOWN));
                swapped = false;
            }
        }
    }
}
