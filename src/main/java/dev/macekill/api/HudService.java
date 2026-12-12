package dev.macekill.api;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared rendering surface: 2D HUD overlays, 3D world line passes and the world-to-screen
 * projection the two of them need to agree on.
 *
 * <p>The service only dispatches - it owns no render pipeline of its own. MaceKill installs the two
 * Fabric hooks once (HUD callback and the world render event) and calls {@link #emit2D} /
 * {@link #emit3D}; every registered listener then draws into the buffer it was handed. That keeps
 * the ordering vanilla (HUD after the vanilla overlays, world pass last) and means a consumer mod
 * never has to register render events itself.</p>
 *
 * <p>{@link #worldToScreen(Vec3)} is the same projection the client uses for its own overlays:
 * rotate the world delta into camera space with the camera's rotation, then divide by the
 * perspective factor derived from the configured FOV and the GUI-scaled viewport. Points behind
 * the camera return {@code null} instead of a mirrored coordinate, which is the mistake that makes
 * nametag-style overlays appear on the wrong side of the screen.</p>
 */
public final class HudService {

    /** 2D overlay listener; runs inside the HUD pass, GUI-scaled coordinates. */
    public interface Hud2D {
        void render(GuiGraphics graphics, float tickDelta);
    }

    /** 3D listener; runs in the world pass with the camera-relative pose stack. */
    public interface World3D {
        void render(PoseStack poseStack, Camera camera, float tickDelta);
    }

    /** Result of {@link #worldToScreen}: GUI-scaled pixel coordinates. */
    public record ScreenPos(float x, float y) {
    }

    private final List<Hud2D> hud2D = new CopyOnWriteArrayList<>();
    private final List<World3D> world3D = new CopyOnWriteArrayList<>();

    public Hud2D register2D(Hud2D listener) {
        hud2D.add(listener);
        return listener;
    }

    public World3D register3D(World3D listener) {
        world3D.add(listener);
        return listener;
    }

    public void remove2D(Hud2D listener) {
        hud2D.remove(listener);
    }

    public void remove3D(World3D listener) {
        world3D.remove(listener);
    }

    public void emit2D(GuiGraphics graphics, float tickDelta) {
        for (Hud2D listener : hud2D) {
            try {
                listener.render(graphics, tickDelta);
            } catch (RuntimeException exception) {
                hud2D.remove(listener);
                System.err.println("[NightX] HUD listener failed and was removed: " + exception);
            }
        }
    }

    public void emit3D(PoseStack poseStack, Camera camera, float tickDelta) {
        for (World3D listener : world3D) {
            try {
                listener.render(poseStack, camera, tickDelta);
            } catch (RuntimeException exception) {
                world3D.remove(listener);
                System.err.println("[NightX] world listener failed and was removed: " + exception);
            }
        }
    }

    public int hudListenerCount() {
        return hud2D.size();
    }

    public int worldListenerCount() {
        return world3D.size();
    }

    /**
     * Projects a world position into GUI-scaled screen coordinates.
     *
     * @return the on-screen position, or {@code null} when the point is behind the camera or no
     *         player/world is loaded
     */
    public @Nullable ScreenPos worldToScreen(Vec3 world) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return null;
        }
        Camera camera = minecraft.gameRenderer.getMainCamera();
        Vec3 eye = camera.getPosition();

        Vector3f delta = new Vector3f(
                (float) (world.x - eye.x), (float) (world.y - eye.y), (float) (world.z - eye.z));
        // Camera space: +x right, +y up, -z forward.
        delta.rotate(new Quaternionf(camera.rotation()).conjugate());
        if (delta.z >= -0.03F) {
            return null;
        }

        int width = minecraft.getWindow().getGuiScaledWidth();
        int height = minecraft.getWindow().getGuiScaledHeight();
        double fov = Math.toRadians(minecraft.options.fov().get());
        double tanHalf = Math.tan(fov / 2.0D);
        double verticalScale = (height / 2.0D) / tanHalf;
        double aspect = (double) width / (double) height;

        float screenX = (float) (width / 2.0D + (delta.x / -delta.z) * verticalScale / aspect);
        float screenY = (float) (height / 2.0D - (delta.y / -delta.z) * verticalScale);
        return new ScreenPos(screenX, screenY);
    }
}
