package dev.macekill;

import com.mojang.blaze3d.platform.InputConstants;
import dev.macekill.api.MaceApi;
import net.fabricmc.api.ClientModInitializer;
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

    @Override
    public void onInitializeClient() {
        KeyBindingHelper.registerKeyBinding(GUI_KEY);
        MaceKillConfig.load(MaceKill.get());
        NightXSettings.install();
        MaceApi.registerAddon("GUI", net.fabricmc.loader.api.FabricLoader.getInstance()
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
        WorldRenderEvents.LAST.register(context ->
                MaceApi.hud().emit3D(context.matrixStack(), context.camera(),
                        context.tickCounter().getGameTimeDeltaPartialTick(false)));

        MaceKill module = MaceKill.get();
        System.out.println("[MaceKill] v" + VERSION + " ready (fallHeight="
                + module.getFallHeight() + ", key=" + module.keybind().get().getName() + ")");
    }
}
