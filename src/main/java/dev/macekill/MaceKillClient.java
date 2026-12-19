package dev.macekill;

import com.mojang.blaze3d.platform.InputConstants;
import dev.macekill.api.ConfigManager;
import dev.macekill.api.MaceApi;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;

public final class MaceKillClient implements ClientModInitializer {

    /**
     * The single source of truth for the version is {@code gradle.properties}, read back from the
     * mod metadata so it can never drift from what the jar reports.
     */
    public static final String VERSION = FabricLoader.getInstance()
            .getModContainer("macekill")
            .map(container -> container.getMetadata().getVersion().getFriendlyString())
            .orElse("dev");

    /** Real key mapping, so the shared screen can be opened from any screen state and the key shows up in the binding UI. */
    public static final KeyMapping GUI_KEY = new KeyMapping("key.macekill.gui",
            org.lwjgl.glfw.GLFW.GLFW_KEY_F12, "category.macekill");

    /** The binding as shown and edited in the screen; kept in sync with {@link #GUI_KEY}. */
    public static InputConstants.Key guiBinding =
            InputConstants.Type.KEYSYM.getOrCreate(org.lwjgl.glfw.GLFW.GLFW_KEY_F12);

    // Cached status line for the always-on HUD row and the inputs it was built from. The HUD
    // callback runs once per frame; rebuilding the string there allocated a StringBuilder and a
    // String for a line that only changes when a countdown tick flips or a skip reason appears.
    private static boolean hudEnabled;
    private static int hudCooldown = Integer.MIN_VALUE;
    private static String hudSkip = "";
    private static String hudLine = "";

    private static String statusLine(boolean enabled, int cooldown, String skip) {
        if (enabled != hudEnabled || cooldown != hudCooldown || !skip.equals(hudSkip)) {
            hudEnabled = enabled;
            hudCooldown = cooldown;
            hudSkip = skip;
            StringBuilder line = new StringBuilder("MaceKill ").append(enabled ? "开" : "关");
            if (cooldown >= 0) {
                line.append(" · 冷却 ").append(cooldown).append('t');
            }
            if (!skip.isEmpty()) {
                line.append(" · ").append(skip);
            }
            hudLine = line.toString();
        }
        return hudLine;
    }

    @Override
    public void onInitializeClient() {
        // Named config profiles live in config/Mace_config; create the folder at startup so it
        // exists even before the first save (folder + storage code belongs to the host).
        ConfigManager.directory();
        KeyBindingHelper.registerKeyBinding(GUI_KEY);
        MaceKillConfig.load(MaceKill.get());
        NightXSettings.install();
        MaceApi.registerAddon("NightX", net.fabricmc.loader.api.FabricLoader.getInstance()
                .getModContainer("macekill")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev"));
        MaceKillCommand.register();

        // Shared NightX services: one tick dispatch and the two render passes every consumer
        // draws into. Registering them here keeps the API free of its own mixins.
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            MaceApi.events().emitTick();
            while (GUI_KEY.consumeClick()) {
                MaceApi.openScreen();
            }
            MaceApi.tick();
        });
        HudRenderCallback.EVENT.register((graphics, tickCounter) ->
                MaceApi.hud().emit2D(graphics, tickCounter.getGameTimeDeltaPartialTick(false)));
        WorldRenderEvents.LAST.register(context -> {
            // Snapshot the transforms this frame was rendered with so HUD listeners project
            // through the client's real matrices (dynamic FOV, view bobbing, zoom) instead of a
            // rebuilt FOV formula; see HudService.Projector.
            MaceApi.hud().captureWorld(context.positionMatrix(), context.projectionMatrix(),
                    context.camera().getPosition());
            MaceApi.hud().emit3D(context.matrixStack(), context.camera(),
                    context.tickCounter().getGameTimeDeltaPartialTick(false));
        });

        // Compact always-on HUD status so the player can see why a swing was held without opening
        // chat debug: module switch, post-correction cooldown, and the latest skip reason.
        MaceApi.hud().register2D((graphics, tickDelta) -> {
            Minecraft client = Minecraft.getInstance();
            if (client.font == null) {
                return;
            }
            MaceKill module = MaceKill.get();
            boolean enabled = module.isEnabled();
            int cooldown = module.isCoolingDown() ? module.cooldownTicksRemaining() : -1;
            String skip = enabled ? module.diagnostics().lastSkipReason() : "";
            graphics.drawString(client.font, statusLine(enabled, cooldown, skip), 6,
                    graphics.guiHeight() - 12, 0xFFB9C2D0, true);
        });

        MaceKill module = MaceKill.get();
        System.out.println("[MaceKill] v" + VERSION + " ready (fallHeight="
                + module.getFallHeight() + ", key=" + module.keybind().get().getName() + ")");
    }
}
