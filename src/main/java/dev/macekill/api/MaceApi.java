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
                // A duplicate name hides one of the two add-ons from /macekill addons and the GUI.
                // Keep the first registration (stable order) but make the collision visible.
                System.err.println("[NightX] duplicate add-on name '" + name + "' (v" + version
                        + ") ignored; already registered as v" + addon.version());
                return;
            }
        }
        ADDONS.add(new Addon(name, version));
    }

    /** {@code true} when an add-on with this exact name has registered against this host. */
    public static boolean isAddonLoaded(String name) {
        for (Addon addon : ADDONS) {
            if (addon.name().equals(name)) {
                return true;
            }
        }
        return false;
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

    /** Built-in presets shown in the NightX footer. */
    public static java.util.List<NightXPresets.Preset> presets() {
        return NightXPresets.ALL;
    }

    /**
     * Applies one preset by id to every registered tab.
     *
     * @return the number of rows that accepted a value (0 when the id is unknown)
     */
    public static int applyPreset(String presetId) {
        for (NightXPresets.Preset preset : NightXPresets.ALL) {
            if (!preset.id().equals(presetId)) {
                continue;
            }
            int applied = 0;
            for (NightXTab tab : REGISTRY.tabs()) {
                java.util.Map<String, String> values = preset.values().get(tab.id());
                if (values == null) {
                    continue;
                }
                for (SettingGroup group : tab.groups()) {
                    for (Setting<?> setting : group.settings()) {
                        String raw = values.get(setting.id());
                        if (raw != null && setting.applyText(raw)) {
                            applied++;
                        }
                    }
                }
            }
            return applied;
        }
        return 0;
    }

    public static void registerTab(NightXTab tab) {
        REGISTRY.registerTab(tab);
    }

    public static List<NightXTab> tabs() {
        return REGISTRY.tabs();
    }

    // ---------------------------------------------------------------- named config files

    /** Registers a module's config codec; add-ons call this from their own project. */
    public static void registerConfigModule(ConfigModule module) {
        ConfigManager.register(module);
    }

    /** Registered config modules in the family display order (MaceKill, Aura, Target, MaceGUI). */
    public static List<ConfigModule> configModules() {
        return ConfigManager.modules();
    }

    /** Saves only {@code moduleId}'s config into {@code Mace_config/<fileName>.json}. */
    public static String saveModuleConfig(String moduleId, String fileName) {
        return ConfigManager.saveModule(moduleId, fileName);
    }

    /**
     * Loads {@code moduleId} from {@code Mace_config/<fileName>.json}: accepts its own module file,
     * or extracts that module from an all-module bundle. Auto-backs up, rolls back on failure and
     * persists on success.
     */
    public static String loadModuleConfig(String moduleId, String fileName) {
        return ConfigManager.loadModule(moduleId, fileName);
    }

    /** Saves every registered module into one all-module bundle (MaceGUI's save scope). */
    public static String saveAllConfig(String fileName) {
        return ConfigManager.saveAll(fileName);
    }

    /**
     * Loads any config file, recognising both kinds: a module file restores its module; an
     * all-module bundle restores every loadable module it contains. Used by MaceGUI's command.
     */
    public static String loadConfig(String fileName) {
        return ConfigManager.loadAll(fileName);
    }

    /** Files currently in {@code config/Mace_config}, with kind/summary and entries count. */
    public static List<ConfigEngine.ConfigFileInfo> configFiles() {
        return ConfigManager.listFiles();
    }

    /**
     * Builds a metadata-only preview (modules, change counts, changed keys, schema migration and
     * per-module errors) without modifying anything. Used by the MaceGUI preview.
     */
    public static ConfigEngine.Plan planConfig(String fileName) {
        return ConfigManager.plan(fileName);
    }

    /**
     * Applies the selected modules from {@code fileName} (null = every loadable module), backing up
     * current settings first and rolling back on failure; persists on success.
     */
    public static String applyConfigPlan(String fileName, java.util.Collection<String> moduleIds) {
        return ConfigManager.applyPlan(fileName, moduleIds);
    }

    /** Normalises a typed file name (trim, validate, append {@code .json}) or throws ConfigException. */
    public static String normalizeConfigFileName(String fileName) {
        return ConfigManager.normalizeName(fileName);
    }

    /** True when {@code fileName} resolves to an existing file in {@code Mace_config}. */
    public static boolean configFileExists(String fileName) {
        return ConfigManager.exists(fileName);
    }

    public static String renameConfigFile(String oldFileName, String newFileName) {
        return ConfigManager.rename(oldFileName, newFileName);
    }

    public static String deleteConfigFile(String fileName) {
        return ConfigManager.delete(fileName);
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
     * Add-ons: plays the normal walking limb animation on the local player for rendering only.
     * MaceAura sets this during a charge's descent so third person reads as ordinary walking
     * instead of a frozen stance; position, velocity, physics and packets are untouched.
     */
    public static void setWalkPose(boolean active) {
        WALK_POSE_FORCED = active;
    }

    /** True while the render-only walking animation is requested; read by LivingEntityMixin. */
    public static boolean isWalkPoseForced() {
        return WALK_POSE_FORCED;
    }

    /** Written on the client tick, read on the render thread. */
    private static volatile boolean WALK_POSE_FORCED;

    /**
     * Requests the NightX screen. The real {@code setScreen} runs on the next client tick.
     *
     * <p>A command typed into the chat screen is executed while that screen is still open, and the
     * chat screen closes itself (setScreen(null)) right after the command returns and after the key
     * press has been released. On 1.21 {@code Minecraft.execute} from the render thread runs inline,
     * so opening here would be undone immediately - that is why the open is deferred to a tick.</p>
     */
    public static void markExternalAttack() {
        dev.macekill.MaceKill.get().markExternalAttack(null);
    }

    /**
     * Marks the next outgoing attack against {@code target} as externally managed. The token
     * expires after this client tick, so a swing that never reaches the attack hook cannot poison
     * a later, unrelated hit.
     */
    public static void markExternalAttack(net.minecraft.world.entity.Entity target) {
        dev.macekill.MaceKill.get().markExternalAttack(target);
    }

    /**
     * Tells the server to stop sprinting around the next attack an add-on sends itself, so the
     * 1.5x crit applies (Player#attack requires !isSprinting()). Gated by MaceKill's forceCrit
     * setting; returns {@code true} when a command was sent and {@link #endExternalCrit} is due.
     */
    public static boolean beginExternalCrit() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.getConnection() == null) {
            return false;
        }
        return dev.macekill.MaceKill.get().beginExternalCrit(minecraft.player, minecraft.getConnection());
    }

    /** Undoes {@link #beginExternalCrit} after the attack packet went out; harmless otherwise. */
    public static void endExternalCrit() {
        Minecraft minecraft = Minecraft.getInstance();
        dev.macekill.MaceKill.get().endExternalCrit(minecraft.player, minecraft);
    }

    /**
     * Queues a server-side look direction (silent aim) for the next outgoing attack. The host folds
     * it into the fall-spoof burst as {@code PosRot} packets - or sends one {@code Rot} packet when
     * the burst is skipped - so add-ons no longer spend a movement packet on rotation every tick.
     *
     * @return {@code false} when MaceKill is switched off; the caller must send its own rotation
     */
    public static boolean setServerRotation(float yaw, float pitch) {
        return dev.macekill.MaceKill.get().setPendingRotation(yaw, pitch);
    }

    /** Movement packets still available in the server's five-packet budget for this tick. */
    public static int remainingMoveBudget() {
        return Math.max(0, 5 - dev.macekill.MaceKill.get().movePacketsThisTick());
    }

    /**
     * Writes a diagnostics line to chat only while MaceKill's debug switch is on
     * ({@code /macekill debug}); add-ons use it to echo HUD events without needing access to
     * the host's Diagnostics class.
     */
    public static void debugMessage(String message) {
        dev.macekill.MaceKill.get().diagnostics().message(message);
    }

    public static void openScreen() {
        pendingOpen = true;
    }

    /** Runs once per client tick from the mod initialiser and opens a screen requested by {@link #openScreen()}. */
    public static void tick() {
        if (Minecraft.getInstance().player == null) {
            WALK_POSE_FORCED = false;
        }
        if (!pendingOpen) {
            return;
        }
        pendingOpen = false;
        Minecraft.getInstance().setScreen(new NightXScreen());
    }
}
