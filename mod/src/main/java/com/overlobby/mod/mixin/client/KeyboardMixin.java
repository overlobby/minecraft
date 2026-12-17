package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.Screens;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=1.21.9
import net.minecraft.client.input.KeyEvent;

@Mixin(KeyboardHandler.class)
abstract class KeyboardMixin {
    //? if >=1.21.9 {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$keys(long window, int action, KeyEvent event, CallbackInfo info) {
        if (action == 1 && Screens.key(event.key())) info.cancel();
    }
    //?} else {
    /*@Inject(method = "keyPress", at = @At("HEAD"), cancellable = true, require = 0)
    private void overlobby$keys(long window, int key, int scan, int action, int modifiers, CallbackInfo info) {
        if (action == 1 && Screens.key(key)) info.cancel();
    }
    *///?}
}
