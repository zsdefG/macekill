package dev.macekill.mixin;

import dev.macekill.MaceKill;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 蓄力闸门的第二道入口，给不经过 {@code Minecraft#startAttack} 的攻击用。
 *
 * <p>原版点击走 {@code startAttack} → {@code attack}，前者已经拦住了。但自动点击器常见做法是直接调
 * {@code gameMode.attack(player, target)}，那样既不会挥臂也不会经过 {@link MinecraftMixin} 的钩子；
 * 而 {@code attack} 内部是「send → player.attack → resetAttackStrengthTicker」，在发包层取消又会
 * 把蓄力槽重置成 0。拦在这里，包和本地预测一起取消，蓄力继续累积。</p>
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {

    @Inject(method = "attack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true)
    private void macekill$holdBackUnchargedAttack(Player player, Entity target, CallbackInfo ci) {
        if (MaceKill.get().suppressUnchargedAttack()) {
            ci.cancel();
        }
    }
}
