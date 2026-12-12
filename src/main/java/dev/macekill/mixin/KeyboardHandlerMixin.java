package dev.macekill.mixin;

import dev.macekill.MaceKill;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    /**
     * Feeds the next key press into {@code /macekill key} and swallows it, so binding a key does not
     * also trigger that key's normal action (opening the inventory, dropping an item, ...).
     */
    @Inject(method = "keyPress(JIIII)V", at = @At("HEAD"), cancellable = true)
    private void macekill$captureToggleKey(long window, int key, int scancode, int action, int modifiers,
                                           CallbackInfo ci) {
        if (MaceKill.get().keybind().handleKeyCapture(key, action)) {
            ci.cancel();
        }
    }
}
