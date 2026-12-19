package dev.macekill.mixin;

import dev.macekill.api.MaceApi;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Render-only walking animation for the local player while a charge descends.
 *
 * <p>{@link LivingEntity#updateWalkAnimation(float)} feeds the entity's real horizontal motion into
 * {@link WalkAnimationState#update}; a charge only moves the server's copy, so the local limb
 * swing stays at zero and third person looks frozen. While an add-on requests it (MaceAura's
 * descent phase), this redirect feeds a normal walking pace instead. Only the model animation
 * state is touched - position, velocity, physics and packets stay exactly as they are.</p>
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {

    /** Walking cadence target: the same order as the vanilla 4.3 blocks/s walk (speed -> ~0.9). */
    private static final float MACEKILL_WALK_TARGET = 0.9F;

    @Redirect(method = "updateWalkAnimation(F)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/WalkAnimationState;update(FF)V"))
    private void macekill$walkPose(WalkAnimationState state, float target, float scale) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (MaceApi.isWalkPoseForced() && self == Minecraft.getInstance().player) {
            state.update(MACEKILL_WALK_TARGET, scale);
        } else {
            state.update(target, scale);
        }
    }
}
