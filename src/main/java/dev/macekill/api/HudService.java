package dev.macekill.api;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shared rendering surface: 2D HUD overlays, 3D world line passes and the world-to-screen
 * projection the two of them need to agree on.
 *
 * <p>The service only dispatches - it owns no render pipeline of its own. MaceKill installs the two
 * Fabric hooks once (HUD callback and the world render event) and calls
 * {@link #captureWorld(Matrix4f, Matrix4f, Vec3)} / {@link #emit2D} / {@link #emit3D}; every
 * registered listener then draws into the buffer it was handed. That keeps the ordering vanilla
 * (HUD after the vanilla overlays, world pass last) and means a consumer mod never has to register
 * render events itself.</p>
 *
 * <h2>Projection</h2>
 * <p>The projection has to be the one the world was actually rendered with, exactly like Meteor's
 * {@code NametagUtils.to2D}: the modelview matrix and the projection matrix the client used this
 * frame, applied to the camera-relative world position. Rebuilding it from
 * {@code options.fov()} was wrong in two ways. First the horizontal axis was divided by the aspect
 * ratio a second time (the perspective matrix already folds the aspect into the x scale, so the
 * pixel focal length is the same on both axes) - boxes came out squeezed towards the screen centre
 * and did not line up with the entity. Second the option value ignores the dynamic FOV the client
 * actually rendered with (sprinting, speed effects, flying, spyglass, zoom mods), so the error
 * changed whenever the camera FOV changed.</p>
 *
 * <p>{@link #projector()} snapshots one frame's projection state so a renderer that projects dozens
 * of points - a box has eight corners, a ring twenty five - reuses one set of matrices and its own
 * float buffers instead of allocating per point.</p>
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

    /**
     * Camera-space depth used only by the fallback projection (no world frame captured yet).
     * Anything at or behind it projects to an exploded, mirrored coordinate.
     */
    private static final float FALLBACK_NEAR_Z = -0.03F;

    /**
     * One frame's projection state. Create it once per HUD pass with {@link HudService#projector()}
     * and call it for every point; it keeps its scratch vectors and float buffer, so projecting a
     * corner costs no allocation. Render thread only - the scratch state is not thread safe, and
     * the matrix references point at the service's per-frame snapshot (valid until the next
     * {@link #captureWorld}).
     */
    public static final class Projector {

        // Matrix-backed path: what the world was actually rendered with.
        private final Matrix4f view;
        private final Matrix4f projection;
        private final Matrix4f viewProjection;
        private final double camX;
        private final double camY;
        private final double camZ;

        // Fallback path (world frame not captured yet): camera orientation + configured FOV.
        private final Vec3 eye;
        private final Quaternionf inverse;
        private final double verticalScale;

        private final double width;
        private final double height;
        private final boolean matrixBacked;
        private final Vector4f clip = new Vector4f();
        private final Vector3f scratch = new Vector3f();
        private final float[] camera = new float[3];

        private Projector(Matrix4f view, Matrix4f projection, Matrix4f viewProjection,
                          double camX, double camY, double camZ, double width, double height) {
            this.view = view;
            this.projection = projection;
            this.viewProjection = viewProjection;
            this.camX = camX;
            this.camY = camY;
            this.camZ = camZ;
            this.eye = null;
            this.inverse = null;
            this.verticalScale = 0.0D;
            this.width = width;
            this.height = height;
            this.matrixBacked = true;
        }

        private Projector(Vec3 eye, Quaternionf inverse, double verticalScale,
                          double width, double height) {
            this.view = null;
            this.projection = null;
            this.viewProjection = null;
            this.camX = 0.0D;
            this.camY = 0.0D;
            this.camZ = 0.0D;
            this.eye = eye;
            this.inverse = inverse;
            this.verticalScale = verticalScale;
            this.width = width;
            this.height = height;
            this.matrixBacked = false;
        }

        /**
         * Rotates a world point into camera space: +x right, +y up, -z forward. Unlike
         * {@link #project} this never rejects a point, so callers that clip an edge at the near
         * plane themselves can ask for both ends in camera space first.
         *
         * @param out three floats, written as {x, y, z}
         */
        public void cameraSpace(double wx, double wy, double wz, float[] out) {
            if (matrixBacked) {
                clip.set((float) (wx - camX), (float) (wy - camY), (float) (wz - camZ), 1.0F)
                        .mul(view);
                out[0] = clip.x;
                out[1] = clip.y;
                out[2] = clip.z;
                return;
            }
            scratch.set((float) (wx - eye.x), (float) (wy - eye.y), (float) (wz - eye.z));
            scratch.rotate(inverse);
            out[0] = scratch.x();
            out[1] = scratch.y();
            out[2] = scratch.z();
        }

        /**
         * Projects a camera-space point to GUI-scaled screen pixels.
         *
         * @param out two floats, written as {x, y}
         * @return {@code false} when the point is behind the near plane (nothing written)
         */
        public boolean screen(float cx, float cy, float cz, float[] out) {
            if (matrixBacked) {
                // camera space -> clip space with the real projection matrix; the near test is the
                // clip-space one (z_ndc below -1), so a caller clipping at CLIP_Z well in front of
                // the near plane always passes.
                clip.set(cx, cy, cz, 1.0F).mul(projection);
                float w = clip.w;
                if (w <= 1.0E-4F || clip.z + w <= 0.0F) {
                    return false;
                }
                out[0] = (float) (((clip.x / w) * 0.5D + 0.5D) * width);
                out[1] = (float) ((0.5D - (clip.y / w) * 0.5D) * height);
                return true;
            }
            if (cz >= FALLBACK_NEAR_Z) {
                return false;
            }
            // The perspective matrix folds the aspect into the x scale, so both axes share the
            // same pixel focal length; dividing x by the aspect again (what this used to do)
            // squeezed every projected shape towards the screen centre.
            out[0] = (float) (width / 2.0D + (cx / -cz) * verticalScale);
            out[1] = (float) (height / 2.0D - (cy / -cz) * verticalScale);
            return true;
        }

        /**
         * Projects a world point to GUI-scaled screen pixels in one call.
         *
         * @param out two floats, written as {x, y}
         * @return {@code false} when the point is behind the near plane (nothing written)
         */
        public boolean project(double wx, double wy, double wz, float[] out) {
            if (matrixBacked) {
                clip.set((float) (wx - camX), (float) (wy - camY), (float) (wz - camZ), 1.0F)
                        .mul(viewProjection);
                float w = clip.w;
                if (w <= 1.0E-4F || clip.z + w <= 0.0F) {
                    return false;
                }
                out[0] = (float) (((clip.x / w) * 0.5D + 0.5D) * width);
                out[1] = (float) ((0.5D - (clip.y / w) * 0.5D) * height);
                return true;
            }
            cameraSpace(wx, wy, wz, camera);
            return screen(camera[0], camera[1], camera[2], out);
        }

        /** Convenience overload for a {@link Vec3} point. */
        public boolean project(Vec3 world, float[] out) {
            return project(world.x, world.y, world.z, out);
        }
    }

    private final List<Hud2D> hud2D = new CopyOnWriteArrayList<>();
    private final List<World3D> world3D = new CopyOnWriteArrayList<>();

    // Last world frame's transforms. Copied from the render context because the matrices handed
    // to the world render event belong to the caller and may be reused.
    private final Matrix4f worldView = new Matrix4f();
    private final Matrix4f worldProjection = new Matrix4f();
    private final Matrix4f worldViewProjection = new Matrix4f();
    private double worldCameraX;
    private double worldCameraY;
    private double worldCameraZ;
    private boolean worldCaptured;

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

    /**
     * Records the transforms the current frame's world was rendered with. Called from the world
     * render pass (Fabric's {@code WorldRenderEvents.LAST}) with the camera-relative modelview
     * rotation ({@code WorldRenderContext#positionMatrix()}), the projection matrix
     * ({@code WorldRenderContext#projectionMatrix()}) and the camera position; HUD listeners run
     * later in the same frame and project through them.
     *
     * @param view       camera rotation matrix as passed to the level renderer (no translation)
     * @param projection perspective projection matrix the frame used
     * @param cameraPos  camera position in world space
     */
    public void captureWorld(Matrix4f view, Matrix4f projection, Vec3 cameraPos) {
        worldView.set(view);
        worldProjection.set(projection);
        worldViewProjection.set(projection).mul(view);
        worldCameraX = cameraPos.x;
        worldCameraY = cameraPos.y;
        worldCameraZ = cameraPos.z;
        worldCaptured = true;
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
     * Snapshot of the current frame's projection state: the matrices captured by
     * {@link #captureWorld} when a world frame has been drawn, otherwise a fallback built from the
     * camera and the configured FOV.
     *
     * @return the projector, or {@code null} when no player/world is loaded
     */
    public @Nullable Projector projector() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return null;
        }
        int width = minecraft.getWindow().getGuiScaledWidth();
        int height = minecraft.getWindow().getGuiScaledHeight();
        if (width <= 0 || height <= 0) {
            return null;
        }
        if (worldCaptured) {
            return new Projector(worldView, worldProjection, worldViewProjection,
                    worldCameraX, worldCameraY, worldCameraZ, width, height);
        }
        Camera camera = minecraft.gameRenderer.getMainCamera();
        double fov = Math.toRadians(minecraft.options.fov().get());
        double verticalScale = (height / 2.0D) / Math.tan(fov / 2.0D);
        return new Projector(camera.getPosition(), new Quaternionf(camera.rotation()).conjugate(),
                verticalScale, width, height);
    }

    /**
     * Draws a 1 GUI-pixel line as a single rotated quad.
     *
     * <p>The obvious implementation walks the segment in one-pixel steps calling
     * {@code graphics.fill(x, y, x + 1, y + 1, colour)} for each step. Every fill is a full
     * {@code MultiBufferSource.getBuffer} lookup plus four transformed vertices, so a box edge of a
     * hundred pixels was a hundred of them and the Aura charge HUD (two landing rings, the charge
     * box and the Target box) reached thousands of fills per frame - worse still when a segment
     * crossed the near plane and projected to screen coordinates thousands of pixels off-screen.
     * One rotated quad is one fill whatever its length, and the GPU clips it. Callers that used to
     * clamp or step the line no longer need to.</p>
     */
    public static void line(GuiGraphics graphics, float x1, float y1, float x2, float y2, int argb) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length < 0.01F) {
            return;
        }
        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x1, y1, 0.0F);
        pose.mulPose(Axis.ZP.rotation((float) Math.atan2(dy, dx)));
        graphics.fill(0, 0, Math.max(1, (int) Math.ceil(length)), 1, argb);
        pose.popPose();
    }

    /**
     * Projects a world position into GUI-scaled screen coordinates.
     *
     * @return the on-screen position, or {@code null} when the point is behind the camera or no
     *         player/world is loaded
     */
    public @Nullable ScreenPos worldToScreen(Vec3 world) {
        Projector projector = projector();
        if (projector == null) {
            return null;
        }
        float[] out = new float[2];
        if (!projector.project(world, out)) {
            return null;
        }
        return new ScreenPos(out[0], out[1]);
    }
}
