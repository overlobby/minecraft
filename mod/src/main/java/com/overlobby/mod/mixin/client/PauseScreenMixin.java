package com.overlobby.mod.mixin.client;

import com.overlobby.mod.client.Logo;
import com.overlobby.mod.client.Screens;
import com.overlobby.mod.client.SharedScreens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PauseScreen.class)
abstract class PauseScreenMixin extends Screen {
    private PauseScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void overlobby$pause(CallbackInfo info) {
        Button button = Screens.pauseButton(this, children());
        if (button != null) {
            addRenderableWidget(button);
            //? if >=26.4 {
            addRenderableWidget(new Logo(button));
            //?} else {
            /*addRenderableOnly(new Logo(button));
            *///?}
        }
        // No lambda or method reference here: on NeoForge 1.21.1 it names this mixin class, which can't be loaded.
        AbstractWidget quit = SharedScreens.pauseQuit(children());
        if (quit != null) {
            removeWidget(quit);
            addRenderableWidget(SharedScreens.pauseLeave(quit));
        }
    }
}
