package dev.macekill;

import dev.macekill.mixin.ConnectionAccessor;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * Makes the server believe the player just dropped, without tripping its movement check.
 *
 * <p>{@code ServerGamePacketListenerImpl#handleMovePlayer} measures every packet against
 * {@code firstGood}, the position the server tick started at, and drops the packet when
 * {@code distanceSquared - deltaMovementSquared > 100 * q}. {@code q} is the number of movement
 * packets received since the last tick, and is forced back to 1 as soon as more than five arrive.
 * The budget is therefore per tick and cumulative, not per packet: a staircase of small hops still
 * adds up and blows it, which teleports the player to the server's idea of their position (the
 * "hovers in the air" symptom) and throws the packet away. That is why the original module's
 * {@code ceil(height / 10)} staircase does not survive a real server.</p>
 *
 * <p>The catch that shapes this class is that {@code firstGood} is reset by the <em>server's</em>
 * tick, not by the client's, and that the reset happens between two of our packets now and then. A
 * rejected packet costs far more than the hit it was sent for: the server teleports the player back
 * up to the fake summit, refuses every following move until the client acknowledges the teleport,
 * and the player then falls the whole height for real. A single mismatched tick therefore ruins the
 * next second of combat, not one swing.</p>
 *
 * <p>Three rules together keep the sequence inside the budget:</p>
 * <ul>
 *   <li><b>Within one tick</b> the packet's own height must fit {@code 100 * q}, which grows by a
 *       hundred per packet. This is what {@link #climb} walks when it picks the step sizes.</li>
 *   <li><b>Across a tick boundary</b> the packet is measured from where the previous packet left
 *       the player, so a hop must also fit a budget of one packet on its own. That caps every hop
 *       at {@link #STEP_MAX}, just under the ten blocks a lone packet may cover.</li>
 *   <li><b>Inside the five packet cap</b>: the server resets {@code q} to one as soon as more than
 *       five movement packets arrive in a tick. Only the climb competes for those slots: the landing
 *       returns to the tick's own origin, so it measures zero and passes even the flat hundred that
 *       applies after the cap. It does <em>not</em> reserve anything for the client's own move
 *       packet either - the budget assumes that packet may belong to the previous server tick, and
 *       counting on it is what made a two hop climb to seventeen blocks fail one time in three.
 *       Four hops reach 9.5 → 13.9 → 17.1 → 19.8 at {@code q} 1 to 4, so nineteen is the ceiling;
 *       see {@link #spoof} for the measurement.</li>
 * </ul>
 *
 * <p>The server also refuses a move whose destination collides with a block it did not collide with
 * before ({@code isPlayerCollidingWithAnythingNew}), so the top of the jump has to be clear. That is
 * what {@link #headroom} is for, and it walks the <em>whole column</em> rather than just the summit:
 * the destination check alone happily picks a height above the roof of a house, because the air over
 * the roof is clear - the server then moves the player three blocks up (the roof stops
 * {@code move()}) and snaps them to nineteen blocks anyway, and the landing packet is rejected as
 * "moved wrongly". Indoors the climb therefore drops to the ceiling - and when that ceiling is too
 * low to be worth anything, {@link #findEscape} looks for a doorway or a window to step through
 * first. A packet crossing a wall is clipped exactly like a climb through the roof would be, so the
 * only way out of a room is a real opening.</p>
 *
 * <p>The burst is written with the channel flush held back and released once, so the packets leave
 * as a single TCP segment instead of four. That shrinks the window in which a server tick can land
 * between the climb and the landing from a handful of network round trips to one write.</p>
 */
final class FallSpoof {

    /**
     * Highest height the ladder can reach: nineteen.
     *
     * <p>The landing packet returns to the position the tick started at, so its distance against
     * {@code firstGood} is zero and it costs no budget at all. Only the climb competes for slots,
     * which leaves four hops (5 - 1 for the client's own packet) instead of the three that were
     * budgeted while the landing was still counted. Four hops reach 9.5, 13.9, 17.1 and 19.8 at
     * {@code q} 1 to 4 - 392 against a budget of 400 - so nineteen is the largest safe height and
     * twenty sits exactly on the line with nothing left for rounding.</p>
     */
    static final int MAX_HEIGHT = 19;

    /**
     * Highest height the ladder reaches with an elytra on the back: thirty-four.
     *
     * <p>{@code handleMovePlayer} reads {@code player.isFallFlying()} once, before it picks the
     * budget, and grants {@code 300 * used} instead of {@code 100 * used} when it is set. The same
     * five packet tick therefore climbs 9.5, 24.3, 29.9 and 34 - the fourth hop alone carries as
     * much as the entire plain ladder - for fifty-six bonus damage instead of a hundred and eleven
     * at the top of the curve. The first hop is measured before the glide starts and still has to
     * fit the old hundred, see {@link #climb}.</p>
     *
     * <p>Thirty-four rather than thirty-eight: the ladder is sized as if the client's own move
     * packet had not arrived yet, which costs it the fifth hop. It is the same conservative
     * accounting that keeps the plain ladder from being rejected, see {@link #MAX_BURST_PACKETS}.</p>
     */
    static final int GLIDE_MAX_HEIGHT = 34;

    /** Squared distance the server allows per movement packet. */
    private static final int BUDGET_PER_PACKET = 100;

    /** Squared distance the server allows per movement packet while the player is gliding. */
    private static final int GLIDE_BUDGET_PER_PACKET = 300;

    /** More than this many packets in one tick and the server falls back to a budget of 100. */
    private static final int PACKET_BUDGET_CAP = 5;

    /**
     * Movement packets a single burst may send, landing included.
     *
     * <p>This used to be one below the server's cap, so that a straggler could not push the landing
     * to {@code q = 6}. Live logs showed the trade was the wrong way round: the spare slot is what
     * turned the climb into two hops, and a two hop climb to seventeen blocks is rejected on the
     * second hop. The burst is now allowed to fill the tick exactly - four of ours plus the client's
     * own - and the safety against an unexpected straggler comes from the budget instead of from
     * dropping a hop: the ladder is sized as if nothing had been sent before it, so it still passes
     * when that one slot turns out to be missing.</p>
     *
     * <p>Measured over 132 bursts, the client's own move packet was the only packet ever in flight
     * ahead of us ({@code usedPackets} was 1 in 123 of them, 0 in the remaining nine), so filling
     * the tick to five is the normal case and not the risky one. Should another mod ever start
     * sending movement packets every tick, {@code usedPackets} rises, the ladder loses a hop on its
     * own, and the height drops with it.</p>
     */
    private static final int MAX_BURST_PACKETS = PACKET_BUDGET_CAP;

    /**
     * Packet slots held back for movement packets that left the client a moment earlier - the
     * previous client tick's own position packet, or a trailing {@code +0.05} clear - but land in
     * the same server tick as this burst.
     *
     * <p>Live logs 2026-12-19: with an add-on sending its own rotation packet every tick, 2-3
     * extra movement packets already sat in the server tick before the burst. The sixth packet
     * wrapped {@code q} back to 1 while {@code firstGood} was still the tick origin, so every hop
     * above ten blocks measured from the origin blew the flat hundred and the server teleported
     * the player back to the last accepted rung ("server corrected ... 停在第 2 段 13.0 格").
     * Holding one slot means every hop stays inside the first five packets of any server tick even
     * when one straggler from the neighbouring client tick shares it.</p>
     */
    private static final int SPILL_RESERVE = 1;

    /** Squared headroom kept for {@code deltaMovement} and rounding. */
    private static final int SAFETY_MARGIN = 12;

    /**
     * Largest single hop. The server measures a hop that opens a new tick against the position the
     * previous hop left behind, with a budget of one packet (100 squared). Nine and a half squares
     * to 90.25, so a split at any point still passes; ten would sit exactly on the limit and lose
     * to {@code deltaMovement}.
     */
    private static final double STEP_MAX = 9.5;

    /**
     * Largest single hop while gliding. One packet of gliding budget is {@code 300 - 8 = 292}
     * squared, which is 17.08 blocks, so 17 passes with the rounding left over and 17.5 does not.
     */
    private static final double GLIDE_STEP_MAX = 17.0;

    /**
     * Longest horizontal escape. The escape costs one packet of its own, and the packet that
     * follows it is measured against the tick start, so the horizontal offset keeps eating budget
     * for the rest of the ladder: with the offset at {@code d} the summit needs
     * {@code d * d + h * h}. Nine blocks leave {@code 81} of the two hundred the second packet has,
     * which still fits a fourteen block summit. Ten would leave nothing for the climb.
     */
    private static final double ESCAPE_MAX = 9.0;

    /** Sampling stride for the escape sweep. The box is 0.6 wide, so half a block cannot skip a wall. */
    private static final double SWEEP_STEP = 0.5;

    /**
     * Room an escape exit needs before it is worth taking, and also the headroom below which the
     * search runs at all. Twelve blocks already pay twenty-six bonus damage, so walking out for
     * anything shorter spends a packet and a teleport risk without buying much; a room that tall is
     * left alone and simply climbed inside.
     */
    private static final int MIN_ESCAPE_ROOM = 12;

    /**
     * Lowest fake height worth a burst. The smash needs {@code fallDistance > 1.5}, so a one block
     * spoof pays nothing at all, while two blocks pay {@code 4 * 2 = 8} bonus damage for two
     * packets. That is the only way a four block high room ever gets a bonus: the box is 1.8 tall,
     * so it can rise two blocks there and no more. The old floor of three threw exactly that case
     * away, which is why indoor hits used to do nothing while a five block room worked.
     */
    static final int MIN_HEIGHT = 2;

    /**
     * How long an escape verdict for one block position stays usable, in milliseconds.
     *
     * <p>Twenty client ticks. The verdict only depends on the blocks around the player, and this
     * search is the most expensive thing the class does - up to 240 candidate exits, each with its
     * own collision query - so it is worth remembering for as long as the geometry is unlikely to
     * have changed. A block placed or broken inside the window is picked up a second later, and a
     * cached hit is re-validated before it is used, so a stale entry can only cost a burst, never
     * cause a rejected one.</p>
     */
    private static final long ESCAPE_CACHE_MS = 1000L;

    /** Block the cached escape verdict belongs to, or {@code null} when there is none. */
    private static BlockPos escapeCacheBlock;

    /** Depth limit the cached verdict was computed for. */
    private static int escapeCacheLimit;

    /** When the cached verdict was computed, see {@link #ESCAPE_CACHE_MS}. */
    private static long escapeCacheAt;

    /** Whether the cached verdict found an exit at all. */
    private static boolean escapeCacheFound;

    /** Offset of the cached exit from the player's position, valid when {@link #escapeCacheFound}. */
    private static double escapeCacheDx;
    private static double escapeCacheDz;

    private FallSpoof() {
    }

    /**
     * What a spoof did, so the caller can log the decision.
     *
     * @param height         the fall distance that was spoofed, 0 when nothing was sent
     * @param packets        movement packets the spoof sent, climb and landing together
     * @param budgetPackets  {@code q} the server will use for the highest packet
     * @param ladder         the heights the packets climbed through, for the debug line
     * @param reason         why nothing was sent, empty when the burst went out
     * @param escape         horizontal blocks walked out before climbing, 0 when the climb was direct
     * @param landing        where the server now believes the player stands, which differs from the
     *                       client position by {@code escape} when the burst started with an escape
     */
    record SpoofResult(int height, int packets, int budgetPackets, List<Double> ladder, String reason,
                       double escape, Vec3 landing) {
        boolean sent() {
            return height > 0;
        }
    }

    private static SpoofResult skipped(String reason) {
        return new SpoofResult(0, 0, 0, List.of(), reason, 0.0, Vec3.ZERO);
    }

    /**
     * Sends the spoof sequence. The server ends up at the player's real position with
     * {@code fallDistance} set to the returned height.
     *
     * @param connection   connection to send on
     * @param player       the attacking player
     * @param height       requested fall distance
     * @param usedPackets  movement packets already sent by this client during the current tick
     * @param glide        wear an elytra for the burst, which triples the movement budget; the
     *                     caller has already put it on, see {@code ElytraAssist}
     * @return the outcome; {@link SpoofResult#height()} is 0 when nothing was sent
     */
    static SpoofResult spoof(ClientPacketListener connection, LocalPlayer player, int height, int usedPackets,
                             boolean glide, @Nullable MaceKill.PendingRotation rotation) {
        // Already flying means the start command below would *stop* the glide instead of starting
        // it, and MaceKill does not get here in that state; treat it as "no budget upgrade".
        glide = glide && !player.isFallFlying();
        int limit = Math.min(height, glide ? GLIDE_MAX_HEIGHT : MAX_HEIGHT);

        Vec3 base = player.position();
        double escape = 0.0;
        int effective = headroom(player, limit);

        // Straight up is blocked. Look for a way out sideways before giving up: the server sweeps
        // every packet for blocks, so an escape only works through a real opening - a doorway, a
        // window, a hole in the wall - and never through the wall itself. One packet pays for the
        // walk out, the climb then starts from the exit and the landing returns to that same spot.
        // The packet after the burst pulls the server's copy of the player back inside, because by
        // then the horizontal offset is all that separates the two positions.
        if (effective < MIN_ESCAPE_ROOM) {
            Vec3 out = findEscape(player, limit);
            if (out != null) {
                int room = headroomAt(player, base, out, limit);
                if (room > effective) {
                    escape = Math.hypot(base.x - out.x, base.z - out.z);
                    base = out;
                    effective = room;
                }
            }
        }

        if (effective < MIN_HEIGHT) {
            return skipped(escape > 0.0
                    ? "出口净空不足（实测 " + effective + " 格，至少要 " + MIN_HEIGHT + " 格）"
                    : "净空不足（实测 " + effective + " 格，" + (int) ESCAPE_MAX + " 格内没有出口）");
        }

        // A real fall already at least as tall as the fake one is strictly better: it is free, and
        // the ascent below would reset it before the descent paid back the same height. Only the
        // extreme case is skipped, because the client's fall distance is a prediction while the
        // server's copy is what the smash is computed from, and the two can drift by a tick.
        // Compared against what would actually be spoofed rather than the configured height: under
        // a ceiling the two differ, and a real three block fall beats a fake two block one.
        if (player.fallDistance >= effective) {
            return skipped("已在真实下落 " + (int) player.fallDistance + " 格，不必伪造");
        }

        // The ladder is budgeted as if nothing preceded it. The client's own move packet is written
        // in the same client tick but not necessarily received in the same *server* tick, and the
        // server measures everything against the start of its own tick. Counting that packet is
        // what made a two hop climb unsafe: 17 squared is 289, which only fits at q = 3 (300), so
        // the second hop died one time in three - 18 rejections in 57 two hop bursts, none in the
        // other 75 - and every rejection teleported the player to the fake summit, i.e. a real 9.5
        // block fall. The three hop ladder needs no help: its own hops raise q to 1, 2, 3 within
        // the tick, and with every hop under {@link #STEP_MAX} it also survives a tick boundary
        // anywhere in the middle. See the class comment.
        int budgetBase = 0;

        // The landing is free: it returns to the position the tick started at, so it measures zero
        // against the tick origin and passes on whatever budget is left - even the flat hundred
        // that applies once more than five packets have arrived. Reserving a slot for it threw
        // away the fourth hop and capped the module at seventeen.
        //
        // The escape is *not* free. It is a real movement packet at ground level and takes one of
        // the five slots, so it has to be paid for here. Leaving it out put the fourth hop on
        // packet six - one client move, the escape, four hops - where the server has already
        // wrapped q back to one: 19 squared against a budget of 100, a guaranteed rejection and a
        // real seventeen block fall. Rooms whose exit opens eighteen blocks or more need exactly
        // that fourth hop, so the escape was broken in the case it was written for.
        int climbSlots = MAX_BURST_PACKETS - Math.max(0, usedPackets) - SPILL_RESERVE
                - (escape > 0.0 ? 1 : 0);
        if (climbSlots < 1) {
            return skipped("本 tick 已发 " + usedPackets + " 个移动包，额度不够");
        }

        List<Double> up = climb(budgetBase, effective, climbSlots, escape, glide);
        double reached = up.isEmpty() ? 0.0 : up.get(up.size() - 1);
        if (reached < MIN_HEIGHT) {
            return skipped("台阶没爬够（净空 " + effective + " 格）");
        }

        int topQ = budgetFor(budgetBase + up.size());

        // The escape comes first when there is one: it stays at the tick's own height, so it adds
        // only its horizontal offset to everything that follows.
        List<Vec3> path = new ArrayList<>(up.size() + 2);
        if (escape > 0.0) {
            path.add(base);
        }
        for (double step : up) {
            path.add(new Vec3(base.x, base.y + step, base.z));
        }
        // Straight back down onto the ground in one move. When the whole ladder shares one tick
        // the return is measured against the start of the tick - the player's real position - and
        // costs nothing. The residual risk is a server tick landing exactly between the summit and
        // this packet: the return then opens the new tick {@code reached} blocks above its start,
        // which no budget covers, and the server teleports the player to the fake summit. The
        // coalesced flush exists to make that window as small as one network read; a stepped
        // descent would eliminate it but cannot afford its packets under the five packet cap.
        path.add(base);

        // Only the climb is worth a debug line; the escape and the landing both sit at ground level.
        List<Double> ladder = new ArrayList<>(up.size() + 1);
        ladder.addAll(up);
        ladder.add(0.0);

        // The hops carry coordinates on purpose. A StatusOnly packet is cheaper, but it takes the
        // "no position" path through handleMovePlayer, and in the live logs a tick filled with
        // StatusOnly packets failed far more often than one filled with real position packets
        // (1 of 13 against 5 of 6). Every hop below is a real position for that reason.
        // Held flush: the whole ladder leaves as one segment, see PacketBurst.
        boolean owner = PacketBurst.begin();
        try {
            int sent = 0;
            for (Vec3 pos : path) {
                connection.send(movePacket(pos, rotation));
                sent++;
                if (glide && sent == 1) {
                    // The hop above is the one thing standing between the glide and the server:
                    // tryToStartFallFlying() refuses to start while onGround() is true, and until
                    // this packet is processed the server still has the player standing. It has to
                    // come after the hop for that reason, and in the same flushed segment so no
                    // server tick can land between the two.
                    connection.send(fallFlyingCommand(player));
                }
            }
            if (glide) {
                // The same command again ends the glide: tryToStartFallFlying() returns false while
                // isFallFlying() is already set, and the handler answers that with
                // stopFallFlying(). It has to happen before the attack packet - MaceItem only
                // smashes when !isFallFlying() - and after the descent, so the fall distance is
                // already counted. updateFallFlying() alone would not do: it runs on the next
                // server tick, long after the swing has been resolved.
                connection.send(fallFlyingCommand(player));
            }
        } finally {
            // Always cleared, even when this call did not own the burst: a flag left behind would
            // stop the connection from ever flushing again.
            PacketBurst.end();
            if (owner) {
                ((ConnectionAccessor) connection).macekill$connection().flushChannel();
            }
        }
        return new SpoofResult((int) Math.floor(reached + 1.0E-6), path.size(), topQ, ladder, "",
                escape, base);
    }

    /**
     * One ladder packet. With a queued silent-aim rotation the packet is a {@code PosRot} so the
     * serverside look direction changes as part of the burst itself: a separate {@code Rot} packet
     * per swing used to cost one of the five movement slots and, worse, the next tick's refresh
     * cost another. Without a rotation a plain {@code Pos} is sent and the server keeps the
     * rotation it already has ({@code hasRot=false} makes it read the player's own angles).
     */
    private static ServerboundMovePlayerPacket movePacket(Vec3 pos, @Nullable MaceKill.PendingRotation rotation) {
        if (rotation == null) {
            return new ServerboundMovePlayerPacket.Pos(pos.x, pos.y, pos.z, false);
        }
        rotation.attached = true;
        return new ServerboundMovePlayerPacket.PosRot(pos.x, pos.y, pos.z, rotation.yaw, rotation.pitch, false);
    }

    /**
     * Clears {@code fallDistance} again. Any packet that moves the player upwards makes the server
     * call {@code resetFallDistance()} without applying fall damage, which is what keeps a missed
     * swing from hurting the attacker when they next touch the ground.
     *
     * <p>Skipped when the player's head is already against a block: {@code +0.05} would put the box
     * inside it, and the server answers a move into a new collision with a teleport back - the same
     * correction the whole class exists to avoid.</p>
     */
    static void clearFallDistance(ClientPacketListener connection, LocalPlayer player, Vec3 base) {
        AABB lifted = player.getBoundingBox().move(
                base.x - player.getX(), base.y + 0.05 - player.getY(), base.z - player.getZ());
        if (collides(player, lifted)) {
            // Head against a block: step down to make room, then rise again. The second packet still
            // has a positive dy (which is what makes the server reset the counter) and the pair nets
            // +0.05, so the fake fall distance is cleared instead of being charged on landing.
            AABB lowered = player.getBoundingBox().move(
                    base.x - player.getX(), base.y - 0.04 - player.getY(), base.z - player.getZ());
            if (collides(player, lowered)) {
                return;
            }
            sendHidden(player, () -> {
                connection.send(new ServerboundMovePlayerPacket.Pos(base.x, base.y - 0.04, base.z, false));
                connection.send(new ServerboundMovePlayerPacket.Pos(base.x, base.y + 0.05, base.z, false));
            });
            return;
        }
        sendHidden(player, () -> connection.send(
                new ServerboundMovePlayerPacket.Pos(base.x, base.y + 0.05, base.z, false)));
    }

    /**
     * Walks the server's copy of the player back to where the client actually stands.
     *
     * <p>After an escape the server's position sits outside the wall the player is behind. Doing
     * nothing is not an option: the client's next move packet would run {@code move()} along a
     * diagonal crossing that wall, get clipped, trip {@code moved wrongly} and teleport the player
     * out of the room. The way back is the way out - horizontal, along the line the escape swept -
     * and its distance is at most {@link #ESCAPE_MAX}, which fits even the flat hundred that a
     * burst of six or more packets leaves behind.</p>
     *
     * <p>Silent when the walk back is blocked or the two positions already agree: the hit has
     * already landed, and a rejected packet here would only turn a good swing into a teleport.</p>
     */
    static void returnFrom(ClientPacketListener connection, LocalPlayer player, Vec3 serverPos) {
        Vec3 home = player.position();
        double dx = home.x - serverPos.x;
        double dz = home.z - serverPos.z;
        if (dx * dx + dz * dz < 0.25) {
            return;
        }
        int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / SWEEP_STEP));
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            AABB at = player.getBoundingBox().move(
                    serverPos.x + dx * t - home.x, 0.0, serverPos.z + dz * t - home.z);
            if (collides(player, at)) {
                return;
            }
        }
        sendHidden(player, () -> connection.send(
                new ServerboundMovePlayerPacket.Pos(home.x, home.y, home.z, false)));
    }

    /**
     * Walks the climb in hops small enough that a server tick landing between any two of them still
     * accepts the next one.
     *
     * <p>Each hop is capped twice over: by {@code 100 * q - margin} measured from the start of the
     * tick, and by {@link #STEP_MAX} measured from the previous hop. Whichever is tighter wins, so
     * the resulting heights pass the check both when the whole ladder shares a tick and when every
     * hop lands in a tick of its own.</p>
     *
     * @param budgetBase packets this ladder may <em>not</em> count on having preceded it in the
     *                   current server tick; see {@link #spoof}
     * @param horizontal horizontal distance the ladder starts away from the tick's origin, 0 for a
     *                   direct climb; its square is subtracted from every hop's budget
     * @param glide      budget the hops as if the player were flying; the first hop of the ladder is
     *                   not, because the start command is sent after it
     * @return the heights to climb through, ending at or below {@code target}
     */
    private static List<Double> climb(int budgetBase, int target, int maxSteps, double horizontal, boolean glide) {
        return FallMath.climb(budgetBase, target, maxSteps, horizontal, glide);
    }

    /** @return the command that starts a glide, and the one that ends it */
    private static ServerboundPlayerCommandPacket fallFlyingCommand(LocalPlayer player) {
        return new ServerboundPlayerCommandPacket(
                player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING);
    }

    /**
     * @return the {@code q} the server will use for packet number {@code index} of this tick, with
     *         the cap applied: past five packets it counts from one again
     */
    private static int budgetFor(int index) {
        return FallMath.budgetFor(index);
    }

    /**
     * Runs {@code burst} with the local fall distance pinned to zero.
     *
     * <p>LiquidBounce's {@code NoFall} in {@code SpoofGround} mode hooks every outgoing
     * {@code ServerboundMovePlayerPacket} and flips {@code onGround} to true while the client's own
     * {@code fallDistance} is at least 1.7. Our spoof never touches the local position, so that
     * condition has nothing to do with us, but the rewrite is fatal: a landing packet marked as
     * grounded makes the server run {@code Block#fallOn} and then
     * {@code resetFallDistance()} instead of adding to the counter, so the hit lands with a fall
     * distance of zero and no smash bonus. Live logs show exactly that split - the same code path
     * succeeding while the player stands still and failing while they are mid jump.</p>
     *
     * <p>Zeroing the field for the duration of the burst is invisible to the server (it never
     * receives the client's fall distance) and is restored before {@code Player#attack} runs
     * locally, so predictions and LiquidBounce's own fall damage handling are unaffected.</p>
     */
    private static void sendHidden(LocalPlayer player, Runnable burst) {
        float localFallDistance = player.fallDistance;
        player.fallDistance = 0.0F;
        try {
            burst.run();
        } finally {
            player.fallDistance = localFallDistance;
        }
    }

    /**
     * Looks for a spot within {@link #ESCAPE_MAX} that the player can step to in one packet and
     * climb from.
     *
     * <p>Sixteen directions by half a block, nearest first: the horizontal offset is charged to
     * every later packet, so the cheapest exit wins even when a farther one would also work. A
     * candidate is only taken when the whole walk is clear for the full 0.6 by 1.8 box and the
     * exit itself opens at least {@link #MIN_ESCAPE_ROOM} blocks upwards.</p>
     *
     * @return the exit position at the player's current height, or {@code null} when the room is
     *         sealed within reach
     */
    private static Vec3 findEscape(LocalPlayer player, int wanted) {
        Vec3 base = player.position();
        AABB box = player.getBoundingBox();
        BlockPos here = player.blockPosition();
        long now = System.currentTimeMillis();

        // The same verdict holds while the player stays inside one block: the search depends only on
        // the geometry around it, and it is by far the most expensive call in the mod. A cached hit
        // is re-validated below before it is used, so an exit that was walled up in the meantime is
        // not taken; a cached "no exit" saves the whole sweep, which is exactly the sealed-room case
        // that used to cost a thousand collision queries per swing.
        if (escapeCacheBlock != null && escapeCacheBlock.equals(here)
                && escapeCacheLimit == wanted && now - escapeCacheAt < ESCAPE_CACHE_MS) {
            if (!escapeCacheFound) {
                return null;
            }
            Vec3 reuse = new Vec3(base.x + escapeCacheDx, base.y, base.z + escapeCacheDz);
            if (headroomAt(player, base, reuse, wanted) >= MIN_ESCAPE_ROOM
                    && sweepClear(player, box, base, reuse)) {
                return reuse;
            }
        }

        // Nearest distance first, so the first hit is the best one and the search can stop. The
        // offset is charged to every later packet, so a far exit is strictly worse than a close one.
        for (double distance = 2.0; distance <= ESCAPE_MAX + 1.0E-6; distance += SWEEP_STEP) {
            for (int i = 0; i < 16; i++) {
                double angle = i * (Math.PI / 8.0);
                Vec3 target = new Vec3(
                        base.x + Math.cos(angle) * distance, base.y, base.z + Math.sin(angle) * distance);
                // Both tests must pass, so their order only decides how much is spent on the
                // candidates that fail - and indoors nearly all of them fail the headroom test,
                // which costs one column query. The walk out costs up to eighteen, so it goes last.
                if (headroomAt(player, base, target, wanted) < MIN_ESCAPE_ROOM) {
                    continue;
                }
                if (!sweepClear(player, box, base, target)) {
                    continue;
                }
                rememberEscape(here, wanted, now, true, target.x - base.x, target.z - base.z);
                return target;
            }
        }
        rememberEscape(here, wanted, now, false, 0.0, 0.0);
        return null;
    }

    /** Stores one escape verdict for the block the player is standing in. */
    private static void rememberEscape(BlockPos here, int wanted, long now, boolean found,
                                       double dx, double dz) {
        escapeCacheBlock = here;
        escapeCacheLimit = wanted;
        escapeCacheAt = now;
        escapeCacheFound = found;
        escapeCacheDx = dx;
        escapeCacheDz = dz;
    }

    /**
     * Samples the walk between two positions for block collisions.
     *
     * <p>The server runs {@code player.move()} on every packet, so a single packet that crosses a
     * wall is not a phase through it: the move gets clipped, {@code isPlayerCollidingWithAnythingNew}
     * fires and the player is teleported. Half block strides cannot skip a wall, because the box
     * itself is 0.6 wide and two consecutive samples overlap.</p>
     */
    private static boolean sweepClear(LocalPlayer player, AABB box, Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(1, (int) Math.ceil(length / SWEEP_STEP));
        for (int i = 1; i <= steps; i++) {
            double t = i / (double) steps;
            if (collides(player, box.move(dx * t, dy * t, dz * t))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Same measurement as {@link #headroom} but taken at {@code at} instead of where the player
     * stands, so a candidate exit can be checked before it is used.
     */
    private static int headroomAt(LocalPlayer player, Vec3 from, Vec3 at, int limit) {
        AABB box = player.getBoundingBox().move(at.x - from.x, at.y - from.y, at.z - from.z);
        return columnHeadroom(player, box, limit);
    }

    /**
     * @return the highest height up to {@code limit} the player can be moved to without passing
     *         through a block, or 0 when even the first block up is blocked
     */
    private static int headroom(LocalPlayer player, int limit) {
        return columnHeadroom(player, player.getBoundingBox(), limit);
    }

    /**
     * Finds the first blocked height of the whole column in <em>one</em> collision query.
     *
     * <p>The obvious loop asks {@code getBlockCollisions} once per block of the climb - nineteen
     * queries at the default height, thirty-four with the elytra, per swing, ten swings a second.
     * The question itself is only "what is the lowest height at which the raised box touches
     * something", and one query over the whole swept column answers it: every returned shape is in
     * absolute coordinates, so a shape spanning {@code [min, max]} overlaps the box raised by
     * {@code h} ({@code [box.minY + h, box.maxY + h]}) exactly when {@code h > min - box.maxY} and
     * {@code h < max - box.minY}. The smallest whole height above the lower bound always satisfies
     * the upper one as well - the two bounds are {@code shapeHeight + boxHeight >= 1.8} apart - so
     * the first blocked height is {@code floor(min - box.maxY) + 1}, and the headroom is that
     * minus one.</p>
     *
     * <p>That clamp is the only place the upper bound has to be checked explicitly: a floor block
     * lies entirely below the box, so its lower bound is below one and only {@code max} tells it
     * apart from a ceiling. Such a shape is dropped instead of counted.</p>
     */
    private static int columnHeadroom(LocalPlayer player, AABB box, int limit) {
        double boxTop = box.maxY;
        double boxBottom = box.minY;
        int first = limit + 1;
        for (VoxelShape shape : player.level().getBlockCollisions(player, box.expandTowards(0.0, limit, 0.0))) {
            if (shape.isEmpty()) {
                continue;
            }
            int blocked = (int) Math.floor(shape.min(Direction.Axis.Y) - boxTop) + 1;
            if (blocked < 1) {
                blocked = 1;
            }
            if (boxBottom + blocked >= shape.max(Direction.Axis.Y)) {
                // Entirely underneath the box: raising the box moves it away, not into this shape.
                continue;
            }
            if (blocked < first) {
                first = blocked;
                if (first == 1) {
                    return 0;
                }
            }
        }
        return first > limit ? limit : first - 1;
    }

    /**
     * @return whether the player's box would intersect a block at {@code box}. One block steps are
     *         enough for a 1.8 block tall box: consecutive samples overlap, so nothing in between
     *         can be stepped over.
     */
    private static boolean collides(LocalPlayer player, AABB box) {
        for (VoxelShape shape : player.level().getBlockCollisions(player, box)) {
            if (!shape.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static int isqrt(int value) {
        return FallMath.isqrt(value);
    }
}
