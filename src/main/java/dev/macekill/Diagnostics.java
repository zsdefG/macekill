package dev.macekill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Everything the module can learn from what the server does afterwards.
 *
 * <p>A spoof is invisible when it works and indistinguishable from a lag spike when it does not,
 * so this module watches the three signals the server gives back: the position correction that
 * follows a rejected fake fall, the smash sound that only plays when the server's own
 * {@code fallDistance} was above 1.5, and the target's health two ticks later, which splits
 * "the hit never landed" from "it landed but the fall did not count" - the smash sound cannot,
 * because a killing blow plays none.</p>
 *
 * <p>All three signals arrive twice: once on the netty thread, where {@code ClientPacketListener}
 * only queues the packet, and again on the client thread after
 * {@code PacketUtils.ensureRunningOnSameThread} re-dispatches it. Everything below is plain,
 * unsynchronised state that the attack path writes and both deliveries read, so the entry points
 * ignore every call that is not on the client thread ({@link #onClientThread()}) instead of racing
 * each other. Losing one update of the correction cooldown is not cosmetic - it is what keeps the
 * next swing out of the window in which the server rejects every move - which is why the state is
 * confined to one thread rather than merely made volatile. Counting and the chat toggle are kept
 * separate: corrections are always counted and logged to stdout, chat lines only while
 * {@linkplain #isDebug() debug} is on.</p>
 */
public final class Diagnostics {

    /** A correction is attributed to a spoof only within this window, in milliseconds. */
    private static final long CORRECTION_WINDOW_MS = 1000L;

    /** A smash sound is attributed to a spoof only within this window, in milliseconds. */
    private static final long SOUND_WINDOW_MS = 2000L;

    /** Client ticks after the attack at which the target's health is read back. */
    private static final int HIT_RESULT_DELAY_TICKS = 2;

    /** Same skip reason is reported at most once within this many client ticks. */
    private static final int SKIP_REPEAT_TICKS = 40;

    private boolean debug;

    private int spoofCount;
    private int rejectedCount;
    private int smashCount;

    /** When the last spoof went out, so corrections and sounds can be attributed to it. */
    private long lastSpoofAt;
    private int lastSpoofHeight;

    /** Shape of the last burst, so a rejection can be explained from the log alone. */
    private int lastPackets;
    private int lastBudgetQ;
    private double lastEscape;

    /** The rungs of the last burst, so a correction can be pinned to the hop that failed. */
    private List<Double> lastLadder = List.of();

    private int ticks;

    private final CorrectionDedup correctionDedup = new CorrectionDedup();
    private long lastSmashReportAt;
    private @Nullable PendingHit pendingHit;
    private String lastSkipReason = "";
    private int lastSkipTick = -SKIP_REPEAT_TICKS;

    /** One summary line per this many bursts, so the log carries numbers without debug on. */
    private static final int SUMMARY_EVERY = 100;

    public boolean isDebug() {
        return debug;
    }

    /** Most recent reason a spoof was skipped or an attack refused; empty while all is well. */
    public String lastSkipReason() {
        return lastSkipReason;
    }

    public void setDebug(boolean debug) {
        this.debug = debug;
    }

    /**
     * @return whether the calling thread is the client thread, i.e. the only thread allowed to
     *         touch the state below
     *
     * <p>{@code ClientPacketListener#handleMovePlayer} runs twice for one packet: the netty thread
     * runs it first and {@code PacketUtils.ensureRunningOnSameThread} queues it, then the client
     * thread runs it again. The mod's injection sits at {@code HEAD}, before that scheduling call,
     * so both deliveries reach us. Dropping the first is what makes the counters, the
     * de-duplication window and {@code MaceKill}'s correction cooldown single threaded; the second
     * delivery is never dropped, because it is the one the client thread makes.</p>
     *
     * <p>Only the thread identity is touched off-thread: {@code Minecraft.getInstance()} is a plain
     * static field and {@code isSameThread()} compares against {@code Thread.currentThread()}, so
     * neither reads game state from the netty thread.</p>
     */
    private static boolean onClientThread() {
        return Minecraft.getInstance().isSameThread();
    }

    /** One line summary of what happened since the module was loaded. */
    public String summary() {
        return "发包 " + spoofCount + " 次 · 被拉回 " + rejectedCount
                + " 次 · 确认砸击 " + smashCount + " 次"
                + " · 破盾 " + MaceKill.shieldBreaks() + " 次";
    }

    /** Records a burst that actually went out. Call only for sent spoofs, not skipped ones. */
    public void spoofSent(FallSpoof.SpoofResult result, @Nullable Entity target) {
        spoofCount++;
        lastSpoofAt = System.currentTimeMillis();
        lastSpoofHeight = result.height();
        lastPackets = result.packets();
        lastBudgetQ = result.budgetPackets();
        lastEscape = result.escape();
        lastLadder = List.copyOf(result.ladder());

        // A count line every hundred bursts keeps the session's numbers in the log even when debug
        // is off, which is the only way the next log can say whether the ladder holds up in play.
        if (spoofCount % SUMMARY_EVERY == 0) {
            System.out.println("[MaceKill] " + spoofCount + " bursts, " + rejectedCount
                    + " rejected, " + smashCount + " smash sounds confirmed");
        }

        if (!debug || !(target instanceof LivingEntity living)) {
            return;
        }
        if (pendingHit == null || pendingHit.id != target.getId()) {
            // A new target starts a fresh baseline.
            pendingHit = new PendingHit(target.getId(), living.getHealth(), target.getName().getString());
        }
        // A second hit on the same target keeps the older baseline, so the delta covers every
        // swing since then instead of double counting the same damage.
        pendingHit.tick = ticks;
    }

    /**
     * Records why a swing was not spoofed. Throttled so that holding the mouse button (which calls
     * the attack path every tick) does not flood the chat with the same line.
     */
    public void skipped(String reason) {
        if (!debug) {
            return;
        }
        if (reason.equals(lastSkipReason) && ticks - lastSkipTick < SKIP_REPEAT_TICKS) {
            return;
        }
        lastSkipReason = reason;
        lastSkipTick = ticks;
        chat("跳过：" + reason);
    }

    /**
     * Called for every position correction the server sends. A correction right after a spoof means
     * the movement was rejected, which is the only externally visible sign of a server refusing the
     * fake fall height.
     */
    public void correction(double x, double y, double z) {
        if (!onClientThread()) {
            // Netty delivery of a packet the client thread will see again; see onClientThread().
            return;
        }
        long now = System.currentTimeMillis();
        long since = now - lastSpoofAt;
        if (since > CORRECTION_WINDOW_MS) {
            return;
        }
        if (correctionDedup.duplicate(now, x, y, z)) {
            return;
        }

        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return;
        }

        double dy = y - player.getY();
        double dx = x - player.getX();
        double dz = z - player.getZ();
        if (Math.abs(dx) > 3.0 || Math.abs(dz) > 3.0) {
            // A correction that moves the player horizontally by more than three blocks is the
            // server disagreeing with how fast the player is travelling (flying, elytra, sprinting
            // into a wall), not with the spoof: the fake fall only touches y, and the client never
            // moves locally, so a rejected spoof corrects to the spot the client is already
            // standing on. Counting these would blame the spoof for every fly correction.
            return;
        }
        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) < 0.25) {
            // The server syncs its position whenever its copy drifts from the client's, and a
            // hundredth of a block is ordinary float drift (it happens while merely walking). Such
            // a sync carries no information about the spoof, so reporting it only teaches the user
            // to ignore the line that does matter.
            return;
        }
        if (Math.abs(dy) < 0.5) {
            // A rejected climb snaps the player's Y back to a rung, and the shortest rung is two
            // blocks. A correction that leaves Y where it was is the server disagreeing about the
            // horizontal position - pushed out of a block, a movement packet the other side
            // clamped - and says nothing about the fake fall. One of these in a live log was a
            // 1.41/0.05/1.41 sync that got counted as a rejection, which then silenced spoofing
            // for the whole cooldown window and cost the next few swings their fall distance.
            return;
        }

        rejectedCount++;
        // Stop spoofing for a few ticks: the server drops every move until it has the
        // acknowledgement of this teleport, so a burst sent now always lands with no fall distance.
        MaceKill.get().onSpoofRejected();

        String detail = String.format(Locale.ROOT, "%.2f/%.2f/%.2f", dx, dy, dz);
        String rung = rungNote(dy);
        String burst = String.format(Locale.ROOT, "burst h=%d q=%d packets=%d escape=%.1f",
                lastSpoofHeight, lastBudgetQ, lastPackets, lastEscape);
        System.out.println("[MaceKill] server corrected the player " + since
                + "ms after a spoof (d=" + detail + ")"
                + (rung.isEmpty() ? "" : ", " + rung)
                + " [" + burst + "]"
                + " - the fake fall height was probably rejected");
        if (debug) {
            chat("发包后 " + since + " ms 收到位置纠正 d=" + detail
                    + (rung.isEmpty() ? "" : "，" + rung)
                    + "，这次伪造（h=" + lastSpoofHeight + "）被拒");
        }
    }

    /**
     * @return which hop of the last burst the server stopped at, e.g. {@code 停在第 2 段 9.5 格},
     *         or an empty string when the correction does not line up with any hop - a fly or
     *         speed correction rather than a rejected spoof
     */
    private String rungNote(double dy) {
        int best = -1;
        double bestDelta = 1.0;
        for (int i = 0; i < lastLadder.size(); i++) {
            double rung = lastLadder.get(i);
            // The landing packet returns to the starting height, so its rung is zero and can never
            // be the hop a correction stopped at. Matching it produced notes like
            // "停在第 5 段 0.0 格" on corrections that were not rejections at all.
            if (rung <= 0.5) {
                continue;
            }
            double delta = Math.abs(rung - dy);
            if (delta < bestDelta) {
                bestDelta = delta;
                best = i;
            }
        }
        if (best < 0) {
            return "";
        }
        return "停在第 " + (best + 1) + " 段 " + String.format(Locale.ROOT, "%.1f", lastLadder.get(best)) + " 格";
    }

    /**
     * Called for every sound the server sends. The smash sounds are only played by
     * {@code MaceItem#hurtEnemy} when the server's own {@code fallDistance} was above 1.5, which is
     * exactly the number the spoof fakes, so hearing one proves the spoof survived.
     */
    public void sound(@Nullable SoundEvent sound) {
        if (!onClientThread()) {
            // Netty delivery of a packet the client thread will see again; see onClientThread().
            return;
        }
        if (sound == null || !isSmashSound(sound)) {
            return;
        }
        if (System.currentTimeMillis() - lastSpoofAt > SOUND_WINDOW_MS) {
            return;
        }

        // Same double delivery as the position packet: handled on the netty thread and again on
        // the main thread.
        long now = System.currentTimeMillis();
        if (now - lastSmashReportAt < 100L) {
            return;
        }
        lastSmashReportAt = now;

        // Counted whether or not debug is on: the periodic summary needs it, and the check itself
        // costs one window comparison per sound.
        smashCount++;
        // The fake fall survived: stop the correction backoff from growing.
        MaceKill.get().onSpoofAccepted();
        if (pendingHit != null) {
            pendingHit.smashHeard = true;
        }
        if (debug) {
            chat("服务端确认砸击生效（h=" + lastSpoofHeight + "）");
        }
    }

    /** Runs once per client tick. */
    public void tick() {
        ticks++;
        if (pendingHit != null && ticks - pendingHit.tick >= HIT_RESULT_DELAY_TICKS) {
            reportHitResult();
        }
    }

    /**
     * Reports what the swing did to the target's health. No change means the hit never landed, a
     * small change means it landed but the fall distance did not count, and a large one means the
     * spoof worked. That distinction is the difference between "move closer" and "the packet
     * sequence is wrong".
     */
    private void reportHitResult() {
        PendingHit hit = pendingHit;
        pendingHit = null;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        Entity entity = minecraft.level.getEntity(hit.id);
        if (entity == null) {
            chat(hit.name + "：已消失（按一击致死算，smash 大概率生效）");
            return;
        }
        if (!(entity instanceof LivingEntity living)) {
            return;
        }

        float delta = hit.health - living.getHealth();
        float remaining = living.getHealth();
        if (living.isDeadOrDying() || remaining <= 0.0F) {
            // The health bar cannot show a delta larger than the mob's remaining health, which used
            // to turn every kill on a low health mob (spider 16, chicken 4) into "只掉 16 血".
            chat(hit.name + "：击杀（掉 " + Math.round(Math.max(delta, 0.0F)) + " 血）"
                    + (hit.smashHeard ? " · smash 生效" : ""));
        } else if (hit.smashHeard) {
            chat(hit.name + "：掉 " + Math.round(delta) + " 血，剩 " + Math.round(remaining)
                    + " → smash 生效");
        } else if (delta <= 0.0F) {
            chat(hit.name + "：没掉血 → 这一下没落地（超距 / 打的是尸体 / 服务端在等传送确认）");
        } else {
            chat(hit.name + "：只掉 " + Math.round(delta) + " 血 → 命中了，但下落距离没算上");
        }
    }

    private static boolean isSmashSound(SoundEvent sound) {
        if (sound == SoundEvents.MACE_SMASH_GROUND_HEAVY
                || sound == SoundEvents.MACE_SMASH_GROUND
                || sound == SoundEvents.MACE_SMASH_AIR) {
            return true;
        }
        // Resource packs replace the instances, the registry name still matches.
        return sound.getLocation().getPath().startsWith("item.mace.smash");
    }

    /** One diagnostics line, printed only while debug is on. */
    public void message(String message) {
        if (debug) {
            chat(message);
        }
    }

    /** One diagnostics line: chat while in game, stdout otherwise. */
    static void chat(String message) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            System.out.println("[MaceKill] " + message);
            return;
        }
        player.displayClientMessage(Component.literal("[MaceKill] " + message), false);
    }

    /** De-duplication for the two deliveries of the same position correction. */
    private static final class CorrectionDedup {

        private long at;
        private double x;
        private double y;
        private double z;

        boolean duplicate(long now, double newX, double newY, double newZ) {
            boolean same = now - at < 150L
                    && Math.abs(newX - x) < 1.0E-4
                    && Math.abs(newY - y) < 1.0E-4
                    && Math.abs(newZ - z) < 1.0E-4;
            if (!same) {
                at = now;
                x = newX;
                y = newY;
                z = newZ;
            }
            return same;
        }
    }

    /** Health baseline of the last spoofed target, read back a few ticks after the attack. */
    private static final class PendingHit {

        final int id;
        final float health;
        final String name;
        int tick;
        boolean smashHeard;

        PendingHit(int id, float health, String name) {
            this.id = id;
            this.health = health;
            this.name = name;
        }
    }
}
