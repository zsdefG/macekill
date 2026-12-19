package dev.macekill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import org.jetbrains.annotations.Nullable;

/**
 * The server-side preparations a spoofed swing may need, owned as one explicit transaction.
 *
 * <p>Before the burst the orchestrator can ask the server to stop sprinting (crit), select the
 * hotbar slot that holds the mace, or swap hands for an offhand mace. Each step records what it
 * changed; {@link #rollback} undoes every pending step in a fixed order and is idempotent, so the
 * normal end of a swing, any early exit and the per-tick safety net all call the same method.
 * The elytra swap has its own restore inside {@link ElytraAssist} and is invoked by the caller
 * first, because its container clicks must run before anything else touches the inventory.</p>
 */
final class AttackPreparation {

    /** Server-side hotbar slot to restore, -1 when nothing is pending. */
    private int restoreSlot = -1;

    /** Whether the server was told to stop sprinting for the current attack. */
    private boolean restoreSprint;

    /** Whether the server's hands are swapped for the attack in flight. */
    private boolean handsSwapped;

    /** Tells the server to stop sprinting so this swing is critical. */
    void beginCrit(LocalPlayer player, ClientPacketListener connection) {
        connection.send(new ServerboundPlayerCommandPacket(player,
                ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
        restoreSprint = true;
    }

    /** Announces the mace slot to the server while the client keeps its own selection. */
    void selectHotbar(int maceSlot, LocalPlayer player, ClientPacketListener connection) {
        connection.send(new ServerboundSetCarriedItemPacket(maceSlot));
        restoreSlot = player.getInventory().selected;
    }

    /** Sends the offhand swap action so the server reads an offhand mace as the main hand. */
    void swapHands(ClientPacketListener connection) {
        connection.send(new ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                BlockPos.ZERO, Direction.DOWN));
        handsSwapped = true;
    }

    void rollback(@Nullable LocalPlayer player, Minecraft minecraft) {
        restoreHotbar(minecraft);
        restoreSprint(player, minecraft);
        restoreHands(minecraft);
    }

    private void restoreHotbar(Minecraft minecraft) {
        if (restoreSlot < 0) {
            return;
        }
        ClientPacketListener connection = minecraft.getConnection();
        if (connection != null) {
            connection.send(new ServerboundSetCarriedItemPacket(restoreSlot));
        }
        restoreSlot = -1;
    }

    private void restoreSprint(@Nullable LocalPlayer player, Minecraft minecraft) {
        if (!restoreSprint) {
            return;
        }
        restoreSprint = false;
        ClientPacketListener connection = minecraft.getConnection();
        if (connection == null || player == null || !player.isSprinting()) {
            // The player actually stopped sprinting while the hit was in flight, so both sides
            // already agree; starting again here would put them out of sync.
            return;
        }
        connection.send(new ServerboundPlayerCommandPacket(player,
                ServerboundPlayerCommandPacket.Action.START_SPRINTING));
    }

    private void restoreHands(Minecraft minecraft) {
        if (!handsSwapped) {
            return;
        }
        handsSwapped = false;
        ClientPacketListener connection = minecraft.getConnection();
        if (connection != null) {
            connection.send(new ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
                    BlockPos.ZERO, Direction.DOWN));
        }
    }
}
