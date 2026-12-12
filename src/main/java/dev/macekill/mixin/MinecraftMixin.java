package dev.macekill.mixin;

import dev.macekill.MaceKill;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void macekill$clientTick(CallbackInfo ci) {
        MaceKill.get().onClientTick((Minecraft) (Object) this);
    }

    /**
     * 蓄力闸门的客户端入口，必须挡在 {@code startAttack} 之前。
     *
     * <p>为什么不能只在发包层取消：{@code MultiPlayerGameMode#attack} 的顺序是「先 send，再
     * player.attack，最后 resetAttackStrengthTicker」。在 send 处取消只能拦住包，本地那一套照跑，
     * 攻击槽被重置回 0——蓄力条永远攒不满，闸门会一直关着，自动打击等于被彻底关掉。挡在这里，
     * 挥臂、本地伤害预测、音效和蓄力槽重置一起都不会发生。</p>
     *
     * <p>只有 {@code hitResult} 是实体时才拦：对着方块按住左键是挖方块，{@code startAttack} 走的
     * 是另一条分支，不能被蓄力闸门吞掉。</p>
     */
    @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
    private void macekill$holdBackUnchargedAttack(CallbackInfoReturnable<Boolean> cir) {
        Minecraft minecraft = (Minecraft) (Object) this;
        if (minecraft.hitResult instanceof EntityHitResult
                && MaceKill.get().suppressUnchargedAttack()) {
            // startAttack()Z returns a value, so cancellation has to go through the return value;
            // ci.cancel() without one is exactly what failed mixin apply at startup.
            cir.setReturnValue(false);
        }
    }
}
