package dev.macekill;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;

/**
 * Standalone port of LiquidBounce's {@code ModuleMaceKill} for Minecraft 1.21.
 *
 * <p>Before the attack packet is sent we push a few fake movement packets to the server so that its
 * own {@code fallDistance} bookkeeping believes the player just dropped from {@code fallHeight}
 * blocks, then the mace smash bonus is applied when the attack is processed. The client's real
 * position is never modified. See {@link FallSpoof} for why the packets look the way they do.</p>
 *
 * <p>The hook sits on the connection rather than on {@code MultiPlayerGameMode#attack}, because not
 * every attack is built there: an autoclicker such as LiquidBounce's {@code KillAura} assembles the
 * interact packet itself and sends it straight to the connection, bypassing the game mode
 * completely. See {@code ClientCommonPacketListenerMixin}.</p>
 *
 * <p>The mace does not have to be held: when one sits anywhere in the hotbar, the server side
 * hotbar slot is switched silently for the duration of the attack and restored right after it, so a
 * bare handed swing still lands with mace damage. The client's own selected slot never changes. A
 * mace in the offhand works too, by swapping hands server side for the single hit; see
 * {@link #swapHands} for why that is the only way.</p>
 *
 * <p>This class is only the orchestrator: it owns the configuration, decides whether a swing is
 * worth spoofing, and wraps the attack packet with the server side preparations and their rollback.
 * The packet math lives in {@link FallSpoof}, the hotkey in {@link ToggleKeybind}, the flush
 * holding in {@link PacketBurst}, and everything the server tells us afterwards in
 * {@link Diagnostics}.</p>
 */
public final class MaceKill implements ToggleKeybind.Listener {

    /**
     * Vanilla default. The server accepts at most {@link FallSpoof#MAX_HEIGHT} blocks in one tick
     * without an elytra, so anything above that is silently reduced unless one is worn; there is no
     * point in shipping a default the module can never reach.
     */
    public static final int DEFAULT_FALL_HEIGHT = FallSpoof.MAX_HEIGHT;
    public static final int MIN_FALL_HEIGHT = FallSpoof.MIN_HEIGHT;
    /** Ceiling with the elytra boost on; without a flyable elytra the burst stops at 19 anyway. */
    public static final int MAX_FALL_HEIGHT = FallSpoof.GLIDE_MAX_HEIGHT;

    /**
     * Shortest gap between two spoofs, in client ticks.
     *
     * <p>Two ticks is a hundred milliseconds, which is ten spoofs a second: past what a hand can
     * click, and enough to cover every swing of a twenty CPS autoclicker half the time instead of
     * a third. It is also the floor. The gap has to stay at least two server ticks wide so that a
     * burst and the {@code clearFallDistance} packet of the swing before it cannot land in the same
     * server tick - four packets plus the return would fill the five packet budget on its own, and
     * the sixth packet resets {@code q} to one, which rejects every hop above nine blocks. One tick
     * would leave exactly that window open.</p>
     */
    private static final int MIN_SPOOF_INTERVAL_TICKS = 2;

    /**
     * Client ticks to stay quiet after the server has corrected the player right after a spoof.
     *
     * <p>A correction means the fake fall was rejected, and the server does not simply drop the
     * packet: it teleports the player to its own idea of the position - the last rung it did accept
     * - and then ignores every following move until the client acknowledges that teleport. A burst
     * sent inside that window is wasted in the good case and stacks another rejection on top in the
     * bad one. The acknowledgement is one round trip, so a few ticks are enough; the logs show a
     * correction arriving 10-34 ms after the burst.</p>
     */
    private static final int REJECT_COOLDOWN_TICKS = 8;

    /**
     * 蓄力门槛，{@code getAttackStrengthScale(0.5F)} 的取值。
     *
     * <p>原版暴击要求 {@code > 0.9}，这里取 0.95 而不是 1.0：蓄力条在一 tick 内就能走过最后
     * 几个百分点，等到 1.0 只会让每一击多等一 tick，而 0.95 已经稳稳吃到 1.5 倍。低于这个值的
     * 攻击包会被扣在客户端（见 {@link #suppressUnchargedAttack()}），服务端连"这一下没打出伤害"
     * 都看不到。</p>
     */
    private static final float CHARGE_THRESHOLD = 0.95F;

    /**
     * 连续攻击的判定窗口，单位 client tick。
     *
     * <p>上一次攻击尝试落在这么多 tick 之内，就当成自动打击（KillAura、连点器，或按住左键的
     * 自动连击）而不是一次手点，于是按满蓄力的节奏放行。手点慢于 5 CPS 时两次尝试的间隔必然超过
     * 4 tick，不会被误判，单个半蓄力的点击照旧能打出去。</p>
     */
    private static final int CHARGE_SPAM_WINDOW_TICKS = 4;

    /**
     * The reach a vanilla server accepts an attack at.
     *
     * <p>{@code ServerGamePacketListenerImpl#handleInteract} calls
     * {@code player.canInteractWithEntity(entity.getBoundingBox(), 1.0)}, i.e. it allows
     * {@code entityInteractionRange() + 1.0} block of padding between the eye and the hitbox. The
     * server's own attribute is not something the client can change, so the client's copy (which
     * LiquidBounce's Reach module raises to eight) says nothing about whether the hit will land.
     */
    private static final double SERVER_INTERACTION_RANGE = 3.0 + 1.0;

    private static final MaceKill INSTANCE = new MaceKill();

    private final ToggleKeybind keybind = new ToggleKeybind(this);
    private final Diagnostics diagnostics = new Diagnostics();

    private boolean enabled;
    private int fallHeight = DEFAULT_FALL_HEIGHT;

    /**
     * Whether a sprinting attack stops sprinting server side for the duration of the hit.
     *
     * <p>{@code Player#attack} only applies the 1.5x critical multiplier when
     * {@code !isSprinting()}. Sprinting is the normal state in a fight, so without this almost no
     * hit ever crits and the smash bonus is paid out at two thirds of its value.</p>
     */
    private boolean forceCrit = true;

    /**
     * Whether a mace in the offhand may be borrowed for the hit by swapping hands server side.
     *
     * <p>{@code Player#attack} takes the weapon from {@code getWeaponItem()}, which is always the
     * main hand, and {@code ServerboundInteractPacket}'s attack action carries no hand field, so a
     * mace in the offhand never smashes on its own.</p>
     */
    private boolean allowOffhand = true;

    /**
     * Whether to spend an axe hit to break the target's shield before the mace swing.
     *
     * <p>Only {@code AxeItem} satisfies {@code LivingEntity#canDisableShield}, so the mace cannot
     * break a shield no matter how much fall distance is behind it: {@code isDamageSourceBlocked}
     * returns early and the hit is discarded without even opening an invulnerability window.
     * {@code Player#blockUsingShield} then calls {@code disableShield()} — a hundred-tick shield
     * cooldown plus {@code stopUsingItem()} — which is what lets the following mace hit land.</p>
     *
     * <p>The axe swing is sent from {@link #onAttack} as a second interact packet, one tick before
     * the mace swing, and borrows the hotbar slot the same way the mace itself is borrowed. It does
     * not get a fall-distance spoof: an axe does not smash, and the budget is needed by the mace.</p>
     */
    private boolean shieldBreak = true;

    /**
     * 最近一次破盾攻击真正发出的时间戳（{@link System#currentTimeMillis()}）；本会话没破过盾时为 0。
     *
     * <p>这是给外部只读消费者（例如 MaceAura 的“破盾 → 重锤”连携提示）准备的最小接口，只在
     * {@link #tryShieldBreak} 把斧击包发出去之后更新。字段是 {@code volatile}：写发生在客户端线程，
     * 读可能来自渲染线程；不做同步，最坏情况是读到上一次的值，不会阻塞攻击路径。</p>
     */
    private static volatile long lastShieldBreakAt;

    /** 本次会话内实际发出的破盾攻击次数；只由客户端线程递增。 */
    private static volatile int shieldBreakCount;

    /** 最近一次破盾攻击的目标实体 id，用于 HUD 在目标头顶标记“破盾”；没有时为 -1。 */
    private static volatile int lastShieldBreakTargetId = -1;

    /**
     * Whether an automatic attack stream is held back until the attack gauge is full.
     *
     * <p>Smash 加成不参与蓄力缩放，所以刷包打出来的每一锤都是满额 smash；但暴击要
     * {@code getAttackStrengthScale(0.5F) > 0.9}，20 CPS 的连点器几乎永远满足不了它。打开这一项
     * 之后，自动打击的每一次尝试都会先被扣在客户端，等蓄力条攒到 {@link #CHARGE_THRESHOLD} 才放出
     * 一包：按住左键的刷包变成"一击一蓄力"，每一击都是 1.5 倍暴击。代价是出手频率被压到攻击冷却
     * 那么慢，关掉它就能回到 1.8.1 的刷包节奏。</p>
     */
    private boolean charge = true;

    /**
     * 是否在上升与下落过程中穿上鞘翅借预算。
     *
     * <p>{@code handleMovePlayer} 按 {@code player.isFallFlying()} 决定这一 tick 的移动预算：不飞是
     * {@code 100 * q}，穿着鞘翅飞是 {@code 300 * q}。同一 burst 里因此能从 19 格爬到
     * {@link FallSpoof#GLIDE_MAX_HEIGHT} 格，smash 加成从 33 提到 56。做法是在发包前把背包或副手里的
     * 鞘翅点进胸槽，一轮结束后原样换回来（见 {@code ElytraAssist}）。</p>
     *
     * <p>只有 {@code fallHeight} 超过 19 才会真的去穿：19 格以内原本就能到，多一次点击只是多一层
     * 失败面。背包里没有可用鞘翅时静默回退到 19 格，不会不发包。</p>
     */
    private boolean elytraBoost = true;

    /** Guards the recursive {@link #onAttack} triggered by the shield-break swing. */
    private boolean breaking;

    /** Everything the server was told to change for one swing; rolled back as one transaction. */
    private final AttackPreparation preparations = new AttackPreparation();

    /** Where the spoof left the server side player, or {@code null} when no attack is in flight. */
    private @Nullable Vec3 spoofBase;

    /**
     * Movement packets this client has sent during the current tick, no matter who sent them.
     * The server budget is shared by every packet of the tick, so other mods' packets (LiquidBounce
     * sends three of them before each attack) have to be paid for here.
     */
    private int movePacketsThisTick;

    /** Client tick counter, used to throttle how often a spoof may go out. */
    private int clientTicks;

    /** Tick of the last spoof, so a held mouse button cannot flood the connection. */
    private int lastSpoofTick = -MIN_SPOOF_INTERVAL_TICKS;

    /** First client tick at which spoofing is allowed again after a server correction. */
    private int quietUntilTick;

    /** Consecutive rejections, used to grow the quiet window instead of retrying forever. */
    private int rejectStreak;

    /** Tick of the last attack attempt, released or held back by the charge gate. */
    private int lastAttackAttemptTick = -CHARGE_SPAM_WINDOW_TICKS;

    /** Tick of the last "蓄力中" debug line, so one charging cycle prints once, not every tick. */
    private int lastChargeNoteTick = -256;

    /**
     * Tick at which the charge gate started holding attacks back, or {@code -1} when it is not
     * holding anything. Used by the safety valve: a gate that never opens would leave the player
     * unable to attack at all.
     */
    private int chargeHoldStartTick = -1;

    /**
     * Server-only look direction queued by an add-on (MaceAura's silent aim) for the next attack.
     * The burst carries it in its {@code PosRot} packets, so no separate rotation packet is spent
     * on the movement budget the ladder needs; when no burst goes out, one {@code Rot} packet is
     * sent right before the attack instead.
     */
    private @Nullable PendingRotation pendingRotation;
    private int pendingRotationTick = -100;

    /** A yaw/pitch pair waiting to be shipped with the next attack; {@link #attached} flips once a burst carried it. */
    public static final class PendingRotation {
        public final float yaw;
        public final float pitch;
        boolean attached;

        PendingRotation(float yaw, float pitch) {
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    /**
     * Queues a server-only aim direction for the attack that is about to be sent this tick.
     *
     * @return {@code false} when the module is off; the caller then has to send its own rotation packet
     */
    public boolean setPendingRotation(float yaw, float pitch) {
        if (!enabled) {
            return false;
        }
        pendingRotation = new PendingRotation(yaw, pitch);
        pendingRotationTick = clientTicks;
        return true;
    }

    /** Takes the queued rotation if it is fresh enough to belong to the current attack. */
    private @Nullable PendingRotation takePendingRotation() {
        PendingRotation rotation = pendingRotation;
        pendingRotation = null;
        if (rotation == null || clientTicks - pendingRotationTick > 2) {
            return null;
        }
        return rotation;
    }

    private MaceKill() {
    }

    public static MaceKill get() {
        return INSTANCE;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getFallHeight() {
        return fallHeight;
    }

    public void setFallHeight(int fallHeight) {
        this.fallHeight = Math.max(MIN_FALL_HEIGHT, Math.min(MAX_FALL_HEIGHT, fallHeight));
    }

    public boolean isElytraBoost() {
        return elytraBoost;
    }

    public void setElytraBoost(boolean elytraBoost) {
        this.elytraBoost = elytraBoost;
    }

    public boolean isForceCrit() {
        return forceCrit;
    }

    public void setForceCrit(boolean forceCrit) {
        this.forceCrit = forceCrit;
    }

    public boolean isAllowOffhand() {
        return allowOffhand;
    }

    public void setAllowOffhand(boolean allowOffhand) {
        this.allowOffhand = allowOffhand;
    }

    public boolean isShieldBreak() {
        return shieldBreak;
    }

    public void setShieldBreak(boolean shieldBreak) {
        this.shieldBreak = shieldBreak;
    }

    /**
     * 最近一次破盾攻击发出的时间戳（毫秒），本会话还没有破过盾时为 {@code 0}。
     *
     * <p>只读接口。调用方必须自己判断 MaceKill 是否加载：MaceKill 缺失时这个类不存在，
     * 不能把它当成可选的软依赖。</p>
     */
    public static long lastShieldBreakMillis() {
        return lastShieldBreakAt;
    }

    /** 本次会话内实际发出的破盾攻击次数；MaceKill 未加载时该接口不可用。 */
    public static int shieldBreaks() {
        return shieldBreakCount;
    }

    /** 最近一次破盾攻击瞄准的目标实体 id，-1 表示还没有破过盾。 */
    public static int lastShieldBreakTargetId() {
        return lastShieldBreakTargetId;
    }

    public boolean isCharge() {
        return charge;
    }

    public void setCharge(boolean charge) {
        this.charge = charge;
    }

    public ToggleKeybind keybind() {
        return keybind;
    }

    public Diagnostics diagnostics() {
        return diagnostics;
    }

    // --- ToggleKeybind.Listener -------------------------------------------

    @Override
    public void onToggleRequested() {
        toggle();
    }

    @Override
    public void onBound(com.mojang.blaze3d.platform.InputConstants.Key key) {
        MaceKillConfig.save(this);
        feedback("快捷键已绑定：" + keybind.describe());
    }

    @Override
    public void onPromptEnded(String message) {
        feedback(message);
    }

    // --- attack orchestration ----------------------------------------------

    /**
     * Entry point for attacks that never pass through {@code MultiPlayerGameMode#attack}, called
     * from the outgoing packet hook with the id the packet is aimed at.
     *
     * <p>LiquidBounce's {@code KillAura} is the reason this exists: {@code CombatExtensionsKt.attack}
     * builds {@code ServerboundInteractPacket.createAttackPacket} itself and sends it straight to
     * the connection, so a game mode hook never runs and the mace would never see a fake fall.</p>
     */
    /**
     * Swings an axe at a blocking target so the shield goes down before the mace swing.
     *
     * <p>Sent as a real interact packet rather than through {@code MultiPlayerGameMode#attack}: the
     * autoclicker paths this mod already supports never touch the game mode, and the direct send
     * keeps the whole sequence inside one connection flush. The axe is borrowed by changing the
     * client's selected slot and telling the server, because {@code ensureHasSentCarriedItem} in
     * the attack path would otherwise resend the mace slot and undo the switch.</p>
     *
     * <p>No fall-distance spoof is attached to this swing. An axe does not smash, and the tick's
     * movement budget is what the mace swing right behind it needs.</p>
     */
    private void tryShieldBreak(LivingEntity target) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        ClientPacketListener connection = minecraft.getConnection();
        if (player == null || connection == null) {
            return;
        }
        if (player.getMainHandItem().getItem() instanceof AxeItem) {
            return;
        }

        int axeSlot = -1;
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().items.get(slot).getItem() instanceof AxeItem) {
                axeSlot = slot;
                break;
            }
        }
        if (axeSlot < 0) {
            return;
        }

        int restore = player.getInventory().selected;
        breaking = true;
        try {
            player.getInventory().selected = axeSlot;
            connection.send(new ServerboundSetCarriedItemPacket(axeSlot));
            connection.send(ServerboundInteractPacket.createAttackPacket(target, player.isShiftKeyDown()));
            player.swing(InteractionHand.MAIN_HAND);
            // 唯一可观测的“成功”就是这一斧真的发出去了：服务端是否因此进入盾牌冷却没有回包，
            // 所以这里统计的是“破盾攻击已发出”，不是服务端确认的破盾。上一行 send 抛异常时不会走到这里。
            lastShieldBreakAt = System.currentTimeMillis();
            shieldBreakCount++;
            lastShieldBreakTargetId = target.getId();
        } finally {
            player.getInventory().selected = restore;
            connection.send(new ServerboundSetCarriedItemPacket(restore));
            breaking = false;
        }
    }

    /**
     * 蓄力闸门，由连接钩子在攻击包发出前询问；返回 {@code true} 表示这一包应当被取消。
     *
     * <p>自动打击的每一次尝试都要先过这里：攻击包发出前先把攻击槽攒满，长按左键、KillAura 和
     * 连点器打出来的每一锤才会落在 {@code getAttackStrengthScale(0.5F) >= 0.95} 上，吃到 1.5 倍
     * 暴击。被扣住的包直接 {@code ci.cancel()}，服务端看不到这一下，也不会消耗移动包预算或
     * spoof 节流窗口。<p>
     *
     * <p>这里只拦"还在攒"的自动打击：已经蓄满、手点的单次点击、以及内部破盾那一击都不受影响。
     * 手点的判断靠两次<b>攻击尝试</b>的间隔——被取消的尝试同样计入，否则第一次扣掉之后间隔被拉长，
     * 反而会被当成手点而漏放。</p>
     *
     * @return {@code true} 当这一击应当被扣在客户端，等蓄力条攒满再放
     */
    public boolean suppressUnchargedAttack() {
        if (externalAttackPending()) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return false;
        }

        boolean internal = breaking;
        boolean holding = minecraft.options.keyAttack.isDown();
        boolean rapid = clientTicks - lastAttackAttemptTick <= CHARGE_SPAM_WINDOW_TICKS;
        lastAttackAttemptTick = clientTicks;

        if (internal || !enabled || !charge) {
            chargeHoldStartTick = -1;
            return false;
        }

        float scale = player.getAttackStrengthScale(0.5F);
        if (scale >= CHARGE_THRESHOLD) {
            chargeHoldStartTick = -1;
            return false;
        }
        if (!holding && !rapid) {
            // A single deliberate click: the player already accepted a weaker hit, and holding it
            // back would feel like the mod ate the input.
            chargeHoldStartTick = -1;
            return false;
        }

        // Safety valve. If the attack gauge never rises - some other module resets
        // resetAttackStrengthTicker() on every swing, or the item's delay never elapses - the gate
        // would stay shut forever and the player could not attack at all. Three cooldowns without a
        // single point of progress means waiting is pointless, so one hit goes through and the
        // hold restarts.
        if (chargeHoldStartTick < 0) {
            chargeHoldStartTick = clientTicks;
        }
        int maxHoldTicks = (int) Math.ceil(player.getCurrentItemAttackStrengthDelay()) * 3 + 10;
        if (clientTicks - chargeHoldStartTick > maxHoldTicks) {
            chargeHoldStartTick = -1;
            diagnostics.message("蓄力闸门超时放行：攻击槽一直是 "
                    + Math.round(scale * 100.0F) + "%（可能有别的模块每 tick 重置它）");
            return false;
        }

        if (diagnostics.isDebug() && clientTicks - lastChargeNoteTick >= 10) {
            lastChargeNoteTick = clientTicks;
            diagnostics.message("蓄力中 " + Math.round(scale * 100.0F)
                    + "%（自动打击暂停出手，攒满再打）");
        }
        return true;
    }

    public void onAttackPacket(int entityId) {
        Minecraft minecraft = Minecraft.getInstance();
        Entity target = minecraft.level == null ? null : minecraft.level.getEntity(entityId);
        onAttack(target);
    }

    /**
     * Entry point called right before an attack packet leaves the client, i.e. before the server
     * learns that an attack happened. Reached from the connection hook, so it covers both the
     * vanilla click path and autoclickers that build the packet themselves.
     *
     * @param target the entity being attacked, only used for the diagnostics; {@code null} when the
     *               packet refers to an entity the client does not have
     */
    /**
     * One-shot token for an attack that a consumer (MaceAura's charge) already prepared the fall
     * distance for. It is bound to the target id and expires one client tick after it is armed, so
     * a missed or cancelled swing can never make an unrelated later attack look externally managed.
     */
    private static final int EXTERNAL_NONE = Integer.MIN_VALUE;
    private int externalAttackTargetId = EXTERNAL_NONE;
    private int externalAttackExpiresTick = -1;

    /** Marks the next outgoing attack (same tick, any target) as externally managed. */
    public void markExternalAttack() {
        markExternalAttack(null);
    }

    /** Marks the next outgoing attack against {@code target} as externally managed. */
    public void markExternalAttack(@Nullable Entity target) {
        externalAttackTargetId = target == null ? -1 : target.getId();
        externalAttackExpiresTick = clientTicks + 1;
    }

    /** True when a live external-attack token exists, regardless of target. */
    private boolean externalAttackPending() {
        return externalAttackTargetId != EXTERNAL_NONE && clientTicks <= externalAttackExpiresTick;
    }

    /** True when the next attack belongs to a consumer; consumes nothing. */
    public boolean isExternalAttack() {
        return externalAttackPending();
    }

    /** Consumes the token when it matches {@code target}; expired tokens are dropped silently. */
    private boolean consumeExternalAttack(@Nullable Entity target) {
        if (!externalAttackPending()) {
            externalAttackTargetId = EXTERNAL_NONE;
            externalAttackExpiresTick = -1;
            return false;
        }
        boolean matches = externalAttackTargetId < 0
                || (target != null && target.getId() == externalAttackTargetId);
        if (matches) {
            externalAttackTargetId = EXTERNAL_NONE;
            externalAttackExpiresTick = -1;
        }
        return matches;
    }

    public void onAttack(@Nullable Entity target) {
        // The shield-break swing is sent from inside this method; it must not spoof or recurse.
        if (breaking) {
            return;
        }
        PendingRotation rotation = takePendingRotation();
        try {
            attack(target, rotation);
        } finally {
            if (rotation != null && !rotation.attached) {
                // No burst carried the rotation (module off, throttled, no mace in reach, ...): send
                // the single Rot packet now so the attack that follows still faces the target.
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft.getConnection() != null && minecraft.player != null) {
                    minecraft.getConnection().send(new ServerboundMovePlayerPacket.Rot(
                            rotation.yaw, rotation.pitch, minecraft.player.onGround()));
                }
            }
        }
    }

    private void attack(@Nullable Entity target, @Nullable PendingRotation rotation) {
        spoofBase = null;

        if (!enabled) {
            return;
        }

        if (consumeExternalAttack(target)) {
            // The consumer dropped the server's copy itself and the real fall distance is already
            // sitting in it; spoofing here would overwrite that with a fake short fall (live logs
            // showed a 32.5 block charge confirmed as h=9).
            if (diagnostics.isDebug()) {
                diagnostics.message("外部托管攻击：跳过欺骗，按真实下落结算");
            }
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        ClientPacketListener connection = minecraft.getConnection();
        if (player == null || connection == null) {
            return;
        }

        if (target == null) {
            if (diagnostics.isDebug()) {
                diagnostics.skipped("目标已不在本地世界（这次攻击会被服务端丢弃）");
            }
            return;
        }

        if (player.isFallFlying() || player.isPassenger()
                || player.isSpectator() || target.isSpectator()) {
            // Two hard limits from the server, both unrelated to the packet budget:
            // {@code MaceItem#canSmashAttack} requires {@code !isFallFlying()}, so an elytra hit can
            // never smash no matter what, and a passenger's position belongs to the vehicle
            // ({@code handleMovePlayer} ignores the coordinates outright). Water is *not* one of
            // them: {@code Entity#checkFallDamage} only looks at the packet's dy and onGround, and
            // the reset that makes water safe lives in the entity tick, which runs after the
            // movement packets of the same tick. So a dunked player can still smash.
            if (diagnostics.isDebug()) {
                diagnostics.skipped(player.isFallFlying() ? "鞘翅滑翔（原版禁止 smash）"
                        : player.isPassenger() ? "骑乘中（乘客坐标包被服务端忽略）"
                        : "旁观模式");
            }
            return;
        }

        double distance = eyeDistance(player, target);
        if (distance >= SERVER_INTERACTION_RANGE) {            // This attack is already lost server side: handleInteract calls
            // canInteractWithEntity(entity.getBoundingBox(), 1.0) and drops everything farther than
            // entityInteractionRange() + 1.0 blocks, with no damage, no sound and no position
            // correction to show for it. Spoofing here would only spend the movement budget and the
            // throttle window that the next in-range swing needs. An autoclicker's range setting
            // (KillAura defaults to eight blocks) is by far the most common reason for "it hits but
            // nothing happens", so this is worth reporting instead of hiding.
            if (diagnostics.isDebug()) {
                diagnostics.skipped("超距（服务端只接受 4.0 格，攻击包会被丢弃）");
            }
            return;
        }

        if (clientTicks < quietUntilTick) {
            // A correction was just received: the server has moved us to the last rung it accepted
            // and drops every move until our acknowledgement arrives. Anything sent now would be
            // spent on packets the server ignores, and the swing would land with a fall distance of
            // zero. Logs show these are the swings that report "hit but no damage".
            if (diagnostics.isDebug()) {
                diagnostics.skipped("服务端刚拉回，等位置确认（剩 " + (quietUntilTick - clientTicks) + " tick）");
            }
            return;
        }

        if (clientTicks - lastSpoofTick < MIN_SPOOF_INTERVAL_TICKS) {
            // Holding the mouse button attacks every tick. The smash bonus is not scaled by the
            // attack cooldown, so there is no reason to wait for a charged hit, but there is also no
            // reason to send four packets twenty times a second: one spoof every few ticks already
            // covers every click a hand can produce.
            if (diagnostics.isDebug()) {
                diagnostics.skipped("节流（距上次 " + (clientTicks - lastSpoofTick) + " tick）");
            }
            return;
        }

        // A swing that cannot be followed by a mace hit must cost nothing: not a spoof, and above
        // all not the shield-break axe hit below. Asking for the mace first is what makes that
        // ordering possible - the axe swing is only worth sending once this pair is settled.
        int maceSlot = findMaceSlot(player);
        boolean offhand = maceSlot < 0;
        if (offhand) {
            boolean offhandMace = player.getOffhandItem().is(Items.MACE);
            if (!offhandMace || !allowOffhand) {
                if (diagnostics.isDebug()) {
                    diagnostics.skipped(offhandMace ? "副手有重锤，但 /macekill offhand 已关闭"
                            : "主手与副手都没有重锤");
                }
                return;
            }
        }

        // Shield first, mace second - and the shield swing deliberately *before* any of the server
        // side preparations below. The axe swing is discarded by the shield but
        // Player#blockUsingShield -> disableShield() clears the target's active item and starts a
        // hundred-tick shield cooldown, so the mace swing that follows lands. Without an axe in the
        // hotbar there is nothing to do: mace has no canDisableShield path of its own.
        //
        // The position matters twice over. Sent first, as it used to be, it ran before the throttle
        // and before the "do we even have a mace" check: a swing that was not going to be followed
        // by a mace hit still spent an axe hit and put the target's shield on cooldown. Sent later
        // - after the elytra or the hotbar switch - its own interact packet would come back through
        // the send hook, where the RETURN side calls afterAttack() and would tear down the
        // preparations the real swing still needs.
        if (shieldBreak && target instanceof LivingEntity living && living.isBlocking()) {
            tryShieldBreak(living);
        }

        // The elytra goes on before the hotbar is borrowed, and both happen before the fall is
        // spoofed: the chestplate it moves aside would otherwise be the stack a carrier switch put
        // in reach of the server's weapon read. Only worth doing above the plain ceiling - below it
        // the ladder already gets there and two extra clicks are two extra ways to fail.
        //
        // It also comes after the mace check on purpose: wearing the elytra and then returning for
        // want of a mace would leave the chest slot empty for a tick and, because wear() refuses to
        // start on top of an unrestored sequence, block the next attempt as well.
        boolean glide = false;
        if (elytraBoost && fallHeight > FallSpoof.MAX_HEIGHT) {
            String why = ElytraAssist.get().wear(player, minecraft);
            glide = why == null;
            if (!glide && diagnostics.isDebug()) {
                diagnostics.message("鞘翅加速未生效：" + why + "；本次按 "
                        + FallSpoof.MAX_HEIGHT + " 格发");
            }
        }

        if (offhand) {
            // The server takes the weapon for an attack from its own main hand
            // (Player#attack -> getWeaponItem), so a mace sitting in the offhand is invisible to the
            // smash calculation. The F key's swap action is the only way to change that: the server
            // swaps the two stacks, reads the mace as the main hand for this hit, and is told to
            // swap back right after the attack packet.
            preparations.swapHands(connection);
        } else if (maceSlot != player.getInventory().selected) {
            // Silent hotbar switch: only the server is told, the client keeps its own slot.
            preparations.selectHotbar(maceSlot, player, connection);
        }

        // Player#attack multiplies the finished damage - smash bonus included - by 1.5 only when
        // !isSprinting(). A sprinting hit therefore gets two thirds of what the same swing would
        // deal while standing still, and LiquidBounce's KillAura runs with KeepSprint, so every
        // automated hit pays that tax. Telling the server to stop sprinting for the duration of the
        // attack buys the multiplier back; the client keeps its own sprint state, so movement and
        // the camera are untouched, and the flag is restored right after the packet. Water, climbing
        // and blindness are hard blockers on the server side, so those are left alone.
        boolean critAttempt = forceCrit && player.isSprinting() && !player.isInWater()
                && !player.onClimbable() && !player.hasEffect(MobEffects.BLINDNESS);
        if (critAttempt) {
            preparations.beginCrit(player, connection);
        }

        int packetsBeforeSpoof = movePacketsThisTick;
        float localFallDistance = player.fallDistance;
        FallSpoof.SpoofResult result =
                FallSpoof.spoof(connection, player, fallHeight, packetsBeforeSpoof, glide, rotation);
        if (!result.sent()) {
            // Throttled like every other skip: a held button reaches this line twenty times a
            // second, and under a low ceiling every one of them says the same thing. Live logs had
            // 67 of these against 132 bursts, each printed as its own chat line.
            if (diagnostics.isDebug()) {
                diagnostics.skipped("本次不发包：" + result.reason() + "（配置 " + fallHeight + " 格）");
            }
            // The preparations above are already visible to the server - the chest slot holds the
            // elytra, the hotbar slot was announced, the sprint flag was cleared, the hands may be
            // swapped - and this path does not go through afterAttack(). Leaving them for the next
            // client tick means a tick with the chestplate missing, a hotbar the player did not
            // choose, and a sprint state the two sides disagree about; a wear() that never got its
            // restore also refuses the next attempt. So they are rolled back right here, with the
            // same routine the success path uses.
            revertServerSidePreparations(player, minecraft);
            return;
        }

        // The landing packet stops at the climb's own base, which is the exit rather than the
        // player when the burst had to walk out of a room first.
        spoofBase = result.landing();
        lastSpoofTick = clientTicks;
        diagnostics.spoofSent(result, target);
        if (diagnostics.isDebug()) {
            // packetsBeforeSpoof is what matters here: the counter also ticks for our own
            // filler and jump packets, so reading it afterwards always shows the full burst.
            diagnostics.message("发包 h=" + result.height() + " q=" + result.budgetPackets()
                    + " 包=" + result.packets() + " 阶梯=" + ladderNote(result.ladder())
                    + (result.escape() > 0.0
                            ? " 逃=" + String.format(Locale.ROOT, "%.1f", result.escape()) : "")
                    + " 本tick已有=" + packetsBeforeSpoof
                    + (glide ? " 鞘翅" : "")
                    + (player.getAbilities().flying ? " fly" : "")
                    + (player.isInWater() ? " water" : "")
                    + " 暴击=" + critNote(player, critAttempt)
                    + (offhand ? " 副手" : "")
                    + " 距=" + String.format(Locale.ROOT, "%.2f", distance)
                    + " fd=" + String.format(Locale.ROOT, "%.1f", localFallDistance)
                    + " 目标=" + target.getName().getString());
        }
    }

    /**
     * Called once the attack packet is out, i.e. after the server has already seen the hit.
     */
    /**
     * Cleanup for an attack packet the charge gate cancelled before it left the client. The gate
     * runs before {@link #onAttackPacket} for the same packet, so normally no spoof was prepared
     * for it at all; only touch the transaction when a spoof is actually pending, otherwise a
     * cancelled swing would roll back preparations or an elytra lease belonging to another attack.
     */
    public void onAttackPacketCancelled() {
        if (spoofBase != null) {
            afterAttack();
        }
    }

    public void afterAttack() {
        Vec3 base = spoofBase;
        spoofBase = null;
        Minecraft minecraft = Minecraft.getInstance();
        ClientPacketListener connection = minecraft.getConnection();
        LocalPlayer player = minecraft.player;
        if (base != null && connection != null && player != null) {
            // A hit resets the fall distance itself; a miss would otherwise hurt the player on
            // the next landing.
            FallSpoof.clearFallDistance(connection, player, base);
            // When the burst had to escape a room the server is still standing at the exit.
            // Walk it back before the client's own packet tries the same line and gets clipped.
            FallSpoof.returnFrom(connection, player, base);
        }
        revertServerSidePreparations(player, minecraft);
    }

    /**
     * Rolls back every server side preparation this class can have made for a swing: the borrowed
     * elytra, the hotbar slot, the sprint flag and the swapped hands.
     *
     * <p>One definition, called from all three places that need it - the normal end of a swing
     * ({@link #afterAttack()}), every early exit that happens after the first preparation
     * ({@link #onAttack}), and the per-tick safety net ({@link #onClientTick}) - so a new exit path
     * cannot silently forget one of them. Every step is a no-op when nothing is pending, which is
     * what makes the unconditional calls safe.</p>
     *
     * <p>The elytra goes first: it was only on for the burst, every server tick it stays on is
     * another chance for {@code updateFallFlying} to hand the glide back, and the chest slot costs
     * durability while it is occupied. The inventory clicks it replays also have to run before
     * anything else touches the container.</p>
     */
    private void revertServerSidePreparations(@Nullable LocalPlayer player, Minecraft minecraft) {
        if (player != null) {
            ElytraAssist.get().restore(player, minecraft);
        }
        preparations.rollback(player, minecraft);
    }

    /**
     * Crit preparation for an attack an add-on sends itself (MaceAura's charge strike). Same rule
     * as the module's own swings: only when forceCrit is on and the server-side crit conditions
     * actually fail for a reason the stop command can fix. The caller must pair a {@code true}
     * with {@link #endExternalCrit} right after the attack packet went out.
     */
    public boolean beginExternalCrit(LocalPlayer player, ClientPacketListener connection) {
        if (!enabled || !forceCrit) {
            return false;
        }
        if (!player.isSprinting() || player.isInWater() || player.onClimbable()
                || player.hasEffect(MobEffects.BLINDNESS)) {
            return false;
        }
        preparations.beginCrit(player, connection);
        return true;
    }

    /** Undoes {@link #beginExternalCrit}; safe to call when nothing was prepared. */
    public void endExternalCrit(@Nullable LocalPlayer player, Minecraft minecraft) {
        preparations.rollback(player, minecraft);
    }

    /** Called from the packet send hook, for every movement packet that leaves the client. */
    public void onMovePacketSent() {
        movePacketsThisTick++;
    }

    /**
     * Called by {@link Diagnostics} when a position correction arrived right after a spoof, i.e.
     * when the server refused the fake fall and teleported the player back to the last rung it
     * accepted.
     *
     * <p>The teleport is followed by a window in which the server discards every move until the
     * client acknowledges the new position. Spoofing inside that window cannot work - the ascent is
     * thrown away, so the swing lands with a fall distance of zero - and every attempt is another
     * chance to be corrected again. Staying quiet for a few ticks costs at most one swing.</p>
     */
    public void onSpoofRejected() {
        rejectStreak = Math.min(6, rejectStreak + 1);
        // 8, 16, 32, 64, 100 ticks: a loop of "spoof -> correction -> spoof" is what the client
        // sees as rubber-banding, so each rejection buys the server more time to settle.
        int cooldown = Math.min(100, REJECT_COOLDOWN_TICKS << Math.min(4, rejectStreak - 1));
        quietUntilTick = clientTicks + cooldown;
    }

    /** A smash sound proves the server kept the fake fall; the streak starts over. */
    public void onSpoofAccepted() {
        rejectStreak = 0;
        quietUntilTick = 0;
    }

    /** True while the server's last correction is still being acknowledged. */
    public boolean isCoolingDown() {
        return clientTicks < quietUntilTick;
    }

    /** Client ticks left in the post-correction quiet window; 0 when not cooling down. */
    public int cooldownTicksRemaining() {
        return Math.max(0, quietUntilTick - clientTicks);
    }

    /** Movement packets this client has sent in the current client tick (all senders). */
    public int movePacketsThisTick() {
        return movePacketsThisTick;
    }

    /** Runs once per client tick, from {@code Minecraft#tick}. */
    public void onClientTick(Minecraft minecraft) {
        // The server's movement budget is counted per tick, so our bookkeeping restarts with it.
        movePacketsThisTick = 0;
        clientTicks++;

        diagnostics.tick();
        keybind.pollToggle(minecraft);

        // Safety net in case an attack path never reached our RETURN hook, and the retry path for a
        // restore that was refused because a screen was open. The elytra part goes through
        // restoreIfIdle: an elytra a consumer holds (MaceAura's charge wears it for the whole climb)
        // must survive this pass, or the server's glide flag drops on the next tick and the climb
        // loses its 300 budget mid-air.
        LocalPlayer player = minecraft.player;
        if (player != null) {
            ElytraAssist.get().restoreIfIdle(player, minecraft);
        }
        preparations.rollback(player, minecraft);
    }

    public void toggle() {
        enabled = !enabled;
        MaceKillConfig.save(this);
        feedback("MaceKill " + (enabled ? "已开启" : "已关闭")
                + " · FallHeight " + fallHeight);
    }

    // --- helpers --------------------------------------------------------------

    /**
     * Describes whether the server will apply its 1.5x critical multiplier to this hit.
     *
     * <p>{@code Player#attack} requires {@code fallDistance > 0}, {@code !onGround},
     * {@code !onClimbable}, {@code !isInWater}, no blindness, no vehicle and
     * {@code !isSprinting()}. The spoof already satisfies the first two; the rest are reported here
     * because they are the difference between a 39 damage hit and a 58 one, and none of them is
     * visible anywhere else.</p>
     */
    private static String critNote(LocalPlayer player, boolean critAttempt) {
        if (player.isInWater()) {
            return "否(水中)";
        }
        if (player.onClimbable()) {
            return "否(攀爬)";
        }
        if (player.hasEffect(MobEffects.BLINDNESS)) {
            return "否(失明)";
        }
        if (critAttempt) {
            return "是(已停疾跑)";
        }
        return player.isSprinting() ? "否(疾跑·开关关闭)" : "是";
    }

    /**
     * @return the heights the spoof climbed and descended through, e.g. {@code 9→13→17→0}
     */
    private static String ladderNote(List<Double> ladder) {
        StringBuilder out = new StringBuilder();
        for (double step : ladder) {
            if (out.length() > 0) {
                out.append('→');
            }
            if (Math.abs(step - Math.rint(step)) < 1.0E-6) {
                out.append((int) Math.rint(step));
            } else {
                out.append(String.format(Locale.ROOT, "%.1f", step));
            }
        }
        return out.toString();
    }

    /** Distance from the eye to the target's hitbox, the same metric the server checks. */
    private static double eyeDistance(LocalPlayer player, Entity target) {
        return Math.sqrt(target.getBoundingBox().distanceToSqr(player.getEyePosition()));
    }

    /**
     * @return the hotbar slot (0-8) holding a mace, or -1 when there is none. The offhand is not
     *         searched here: borrowing from it needs a different packet and is handled by the
     *         caller.
     */
    private static int findMaceSlot(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().items.get(slot);
            if (stack.is(Items.MACE)) {
                return slot;
            }
        }
        return -1;
    }

    /** One status line: the action bar while in game, stdout otherwise. */
    static void feedback(String message) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            System.out.println("[MaceKill] " + message);
            return;
        }
        player.displayClientMessage(Component.literal(message), true);
    }
}
