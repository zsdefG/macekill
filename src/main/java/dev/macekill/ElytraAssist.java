package dev.macekill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ElytraItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

/**
 * Wears an elytra for the duration of one spoof, and puts the chestplate back afterwards.
 *
 * <p>Why this is worth a container click: {@code ServerGamePacketListenerImpl#handleMovePlayer}
 * allows a movement packet {@code 100 * q} squared blocks, but {@code 300 * q} while
 * {@code player.isFallFlying()}. The same tick can therefore climb thirty-four blocks instead of
 * nineteen, which is the difference between a fifty-six damage smash and a hundred and eleven. The
 * glide itself has to be started and stopped inside that tick - {@code MaceItem#canSmashAttack}
 * refuses a player who is still flying - and the server only accepts the start when the elytra is in
 * the chest slot, see {@link FallSpoof}.</p>
 *
 * <p>The swap is done with {@code ClickType.SWAP} clicks on the player's own {@code InventoryMenu},
 * the same operation as pressing a hotbar key while hovering the chest slot. The offhand is used as
 * the hub because it is the one slot that never affects the attack: the server reads the weapon from
 * the selected hotbar slot, so parking a chestplate there for a few milliseconds would be harmless
 * but parking the mace would not. Every {@code SWAP} is its own inverse, so replaying the recorded
 * clicks in reverse restores the original arrangement exactly - including a stack that was already
 * in the offhand before we started.</p>
 *
 * <p>{@code MultiPlayerGameMode#handleInventoryMouseClick} applies the click to the local menu
 * <em>and</em> sends {@code ServerboundContainerClickPacket} with the state id taken after the local
 * change, so both sides move together and no packet has to be assembled by hand. The click is
 * skipped whenever another screen is open: the server validates the container id and silently drops
 * a click for a different one, which would leave the client believing in a swap the server never
 * made.</p>
 */
public final class ElytraAssist {

    private static final ElytraAssist INSTANCE = new ElytraAssist();

    /** Menu slot of the chest armour slot; {@code InventoryMenu} fills 5-8 with head, chest, legs, feet. */
    private static final int MENU_CHEST = 6;

    /** First menu slot of the hotbar: menu 36 + i is inventory index i. */
    private static final int MENU_HOTBAR_FIRST = 36;

    /** First menu slot of the main inventory: menu 9 + i is inventory index 9 + i. */
    private static final int MENU_MAIN_FIRST = 9;

    /** Menu slot of the offhand. */
    private static final int MENU_OFFHAND = 45;

    /** The {@code SWAP} button that names the offhand slot instead of a hotbar slot. */
    private static final int SWAP_OFFHAND = 40;

    /** One click, kept so the reverse order can be replayed. */
    private record Move(int slot, int button) {
    }

    private final List<Move> moves = new ArrayList<>();

    /** What the chest slot held before {@link #wear} started its swap, to verify the restore. */
    private ItemStack originalChest = ItemStack.EMPTY;

    /** Avoids logging the same "restore did not take yet" warning every tick. */
    private boolean restoreWarned;

    /**
     * Lease until which a multi-tick consumer keeps the elytra on; 0 when none is held.
     *
     * <p>MaceKill's per-tick safety net ({@code onClientTick}) calls {@link #restoreIfIdle} and
     * must not strip an elytra a charge is riding: both sides share this one instance, and the
     * unconditional restore put the chestplate back on the tick after the charge wore the elytra.
     * The server then ran {@code LivingEntity#updateFallFlying}, saw no elytra and dropped the
     * glide on its next tick - the climb lost its 300 budget for the 100 one and was teleported
     * back to the last accepted rung on the first merged tick (live 2026-12-19: d=+132/+84,
     * integer multiples of the 12 block step), and 80 floating ticks later the server kicked with
     * {@code multiplayer.disconnect.flying}.</p>
     */
    private long heldUntilNanos;

    private ElytraAssist() {
    }

    public static ElytraAssist get() {
        return INSTANCE;
    }

    /** @return whether a click sequence is still waiting to be undone */
    public boolean isPending() {
        return !moves.isEmpty();
    }

    /** @return whether the chest slot already holds an elytra that can actually fly */
    public boolean chestHasElytra(LocalPlayer player) {
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        // A nearly broken elytra cannot fly, and tryToStartFallFlying() checks exactly this:
        // getDamageValue() < getMaxDamage() - 1.
        return chest.is(Items.ELYTRA) && ElytraItem.isFlyEnabled(chest);
    }

    /**
     * Puts a flyable elytra in the chest slot, moving the chestplate aside.
     *
     * @return whether the chest slot holds a flyable elytra afterwards - {@code true} both when we
     *         swapped one in and when the player was already wearing one, in which case nothing is
     *         recorded and {@link #restore} has nothing to do
     */
    public String wear(LocalPlayer player, Minecraft minecraft) {
        if (chestHasElytra(player)) {
            return null;
        }
        // A previous sequence is still open, i.e. the last restore could not run yet. Starting a
        // second one on top of it would record the wrong undo order.
        if (!moves.isEmpty()) {
            return "上一轮换甲还没还原（" + moves.size() + " 步待撤回）";
        }

        MultiPlayerGameMode gameMode = minecraft.gameMode;
        if (gameMode == null) {
            return "gameMode 为空";
        }
        if (player.containerMenu != player.inventoryMenu) {
            return "当前有界面打开（" + player.containerMenu.getClass().getSimpleName() + "）";
        }

        int source = findElytraSlot(player);
        if (source < 0) {
            return "背包(0-35)与副手都没有可用鞘翅";
        }
        // Snapshot the chest contents before the first click: restore() compares against it to
        // prove the chest slot really came back instead of assuming the replayed clicks worked.
        originalChest = player.getItemBySlot(EquipmentSlot.CHEST).copy();

        // Hotbar index i sits at menu slot 36 + i, main inventory index i at menu slot i (the menu
        // numbers those slots by container index), the offhand at 45.
        int menuSlot = source < 9 ? MENU_HOTBAR_FIRST + source
                : source < 36 ? MENU_MAIN_FIRST + source - 9
                : MENU_OFFHAND;
        // MENU_MAIN_FIRST + source - 9 is source; kept spelled out so the mapping stays readable
        // against InventoryMenu's constructor.
        // Offhand to chest is one click; anything else goes through the offhand first. Both steps
        // are recorded, and restoring replays them last-first, which undoes the pair exactly.
        if (menuSlot != MENU_OFFHAND) {
            gameMode.handleInventoryMouseClick(0, menuSlot, SWAP_OFFHAND, ClickType.SWAP, player);
            moves.add(new Move(menuSlot, SWAP_OFFHAND));
        }
        gameMode.handleInventoryMouseClick(0, MENU_CHEST, SWAP_OFFHAND, ClickType.SWAP, player);
        moves.add(new Move(MENU_CHEST, SWAP_OFFHAND));

        if (!chestHasElytra(player)) {
            // The chest held a cursed piece, or the elytra turned out not to be flyable after all.
            // Put everything back before anyone can see it.
            String chestNow = player.getItemBySlot(EquipmentSlot.CHEST).getItem().toString();
            restore(player, minecraft);
            return "点击后胸槽没有鞘翅（来源槽=" + source + "，点击后胸槽=" + chestNow + "）";
        }
        return null;
    }

    /** Extends the hold lease for {@code millis}; refreshed every tick while a charge glides. */
    public void holdFor(long millis) {
        heldUntilNanos = System.nanoTime() + millis * 1_000_000L;
    }

    /** Drops the hold lease; the next restore (or safety-net pass) is free to run. */
    public void releaseHold() {
        heldUntilNanos = 0L;
    }

    /** True while a consumer owns the worn elytra and the per-tick safety net must leave it. */
    private boolean holdActive() {
        return heldUntilNanos != 0L && System.nanoTime() < heldUntilNanos;
    }

    /**
     * Safety-net restore for {@code MaceKill#onClientTick}: a no-op while a lease is held, so a
     * charge that wears the elytra across ticks keeps its glide. Everything else (afterAttack,
     * early exits, {@code reset}) uses {@link #restore}, which never respects the lease.
     */
    public void restoreIfIdle(LocalPlayer player, Minecraft minecraft) {
        if (holdActive()) {
            return;
        }
        restore(player, minecraft);
    }

    /**
     * Replays the recorded clicks in reverse. Safe to call when nothing is pending, and safe to call
     * every tick: a restore that cannot run yet (another screen is open) is simply retried later.
     */
    public void restore(LocalPlayer player, Minecraft minecraft) {
        heldUntilNanos = 0L;
        if (moves.isEmpty()) {
            return;
        }

        MultiPlayerGameMode gameMode = minecraft.gameMode;
        if (gameMode == null || player.containerMenu != player.inventoryMenu) {
            // Another screen is open: keep every recorded click so the per-tick safety net can
            // retry once the inventory is reachable again.
            return;
        }

        while (!moves.isEmpty()) {
            Move move = moves.get(moves.size() - 1);
            try {
                gameMode.handleInventoryMouseClick(0, move.slot(), move.button(), ClickType.SWAP,
                        player);
            } catch (RuntimeException exception) {
                warnRestoreFailed("click failed: " + exception);
                return;
            }
            if (move.slot() == MENU_CHEST
                    && !ItemStack.matches(player.getItemBySlot(EquipmentSlot.CHEST), originalChest)) {
                // The click ran but the chest slot is not back to its pre-wear stack. Do not drop
                // the undo record: keep this move at the head of the list so the next restore pass
                // retries it instead of forgetting how to put the chestplate back.
                warnRestoreFailed("chest slot is still "
                        + player.getItemBySlot(EquipmentSlot.CHEST).getItem()
                        + " instead of " + originalChest.getItem());
                return;
            }
            moves.remove(moves.size() - 1);
        }
        originalChest = ItemStack.EMPTY;
        restoreWarned = false;
    }

    private void warnRestoreFailed(String detail) {
        if (!restoreWarned) {
            restoreWarned = true;
            System.err.println("[MaceKill] elytra restore incomplete, keeping it pending: " + detail);
        }
    }

    /**
     * @return the inventory index of a flyable elytra, {@code 40} for the offhand, or {@code -1}.
     *         The hotbar is searched first because its menu slots are one click away from the chest.
     */
    private static int findElytraSlot(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            if (isFlyableElytra(player.getInventory().items.get(slot))) {
                return slot;
            }
        }
        if (isFlyableElytra(player.getInventory().offhand.get(0))) {
            return 40;
        }
        for (int slot = 9; slot < 36; slot++) {
            if (isFlyableElytra(player.getInventory().items.get(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isFlyableElytra(ItemStack stack) {
        return stack.is(Items.ELYTRA) && ElytraItem.isFlyEnabled(stack);
    }
}
