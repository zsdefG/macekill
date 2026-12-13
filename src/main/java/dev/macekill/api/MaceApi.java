package dev.macekill.api;

import net.minecraft.client.Minecraft;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Entry point of the shared NightX API that MaceKill publishes for other client mods.
 *
 * <p>Contract, in one place:</p>
 * <ul>
 *   <li>{@link #API_VERSION} identifies the surface. A consumer compiled against a newer major
 *       number must check {@link #isCompatible(int)} before touching anything else, and fall back
 *       to its own UI when the check fails - that is the "degrade, do not crash" rule.</li>
 *   <li>Every method is safe to call from the client thread only; registration methods are also
 *       safe from a mod initialiser.</li>
 *   <li>Nothing here reaches a server, opens a screen on its own or schedules work: the API is a
 *       registry plus two dispatch services.</li>
 * </ul>
 */
public final class MaceApi {

    /**
     * Version of this API surface; bumped when an existing signature changes meaning.
     *
     * <p>v2 added the packet/attack/correction events to {@link EventBus}; every v1 method and its
     * meaning are unchanged, so {@code isCompatible(1)} is still {@code true}.</p>
     */
    public static final int API_VERSION = 2;

    /** Mod id that publishes the API. */
    public static final String MOD_ID = "macekill";

    private static final NightXRegistry REGISTRY = new NightXRegistry();

    /** Extra persistence steps run when the NightX screen closes (e.g. writing a legacy config). */
    private static final List<Runnable> SAVE_HOOKS = new CopyOnWriteArrayList<>();

    private MaceApi() {
    }

    /** {@code true} when this build can serve a consumer that requires {@code requiredVersion}. */
    public static boolean isCompatible(int requiredVersion) {
        return requiredVersion <= API_VERSION;
    }

    /** Registers (or replaces) a tab shown in the NightX screen. */
    /** One add-on that registered itself against this MaceKill surface. */
    public record Addon(String name, String version) {
    }

    private static final java.util.List<Addon> ADDONS = new java.util.ArrayList<>();

    /**
     * Registers an add-on (MaceAura, a Target module, ...). MaceKill is the host: add-ons are listed
     * separately and never pretend to be siblings of the base mod.
     */
    public static void registerAddon(String name, String version) {
        for (Addon addon : ADDONS) {
            if (addon.name().equals(name)) {
                return;
            }
        }
        ADDONS.add(new Addon(name, version));
    }

    private static TargetProvider targetProvider;

    /** Registers the one add-on that owns target selection for every consumer. */
    public static void registerTargetProvider(TargetProvider provider) {
        targetProvider = provider;
    }

    /** The registered target provider, or {@code null} when the Target add-on is absent. */
    public static TargetProvider targetProvider() {
        return targetProvider;
    }

    /** True while MaceKill is waiting out a server position correction. */
    public static boolean spoofCoolingDown() {
        return dev.macekill.MaceKill.get().isCoolingDown();
    }

    /** Every add-on registered so far, in registration order. */
    public static java.util.List<Addon> addons() {
        return java.util.List.copyOf(ADDONS);
    }

    public static void registerTab(NightXTab tab) {
        REGISTRY.registerTab(tab);
    }

    public static List<NightXTab> tabs() {
        return REGISTRY.tabs();
    }

    public static EventBus events() {
        return REGISTRY.events();
    }

    public static HudService hud() {
        return REGISTRY.hud();
    }

    public static CommandService commands() {
        return REGISTRY.commands();
    }

    /**
     * Adds a callback run after the NightX settings file is written. MaceKill uses it to keep the
     * legacy {@code macekill.json} in sync; a consumer mod can use it for its own store.
     */
    public static void onSave(Runnable hook) {
        SAVE_HOOKS.add(hook);
    }

    /** Persists every registered setting to {@code config/macekill/nightx.json}, then runs the hooks. */
    public static void saveAll() {
        REGISTRY.saveAll();
        for (Runnable hook : SAVE_HOOKS) {
            try {
                hook.run();
            } catch (RuntimeException exception) {
                System.err.println("[NightX] save hook failed: " + exception);
            }
        }
    }

    /** Reloads the settings file over the current values. */
    public static void loadAll() {
        REGISTRY.loadAll();
    }

    /** Set by {@link #openScreen()}; consumed once by {@link #tick()} on the next client tick. */
    private static volatile boolean pendingOpen;

    /**
     * Requests the NightX screen. The real {@code setScreen} runs on the next client tick.
     *
     * <p>A command typed into the chat screen is executed while that screen is still open, and the
     * chat screen closes itself (setScreen(null)) right after the command returns and after the key
     * press has been released. On 1.21 {@code Minecraft.execute} from the render thread runs inline,
     * so opening here would be undone immediately - that is why the open is deferred to a tick.</p>
     */
    public static void markExternalAttack() {
        dev.macekill.MaceKill.get().markExternalAttack();
    }

    public static void openScreen() {
        pendingOpen = true;
    }

    /** Runs once per client tick from the mod initialiser and opens a screen requested by {@link #openScreen()}. */
    public static void tick() {
        if (!pendingOpen) {
            return;
        }
        pendingOpen = false;
        Minecraft.getInstance().setScreen(new NightXScreen());
    }
}
