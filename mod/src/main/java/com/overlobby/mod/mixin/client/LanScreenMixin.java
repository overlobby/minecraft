package com.overlobby.mod.mixin.client;

import com.overlobby.mod.WorldSide;
import com.overlobby.mod.client.LanButtons;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
//? if >=26.3 {
import com.overlobby.mod.Game;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.WorldOptionsScreen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer.MultiplayerScope;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?} elif >=26.2 {
/*import com.overlobby.mod.Game;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.MultiplayerOptionsScreen;
import net.minecraft.server.MinecraftServer.MultiplayerScope;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
*///?} else {
/*import net.minecraft.client.gui.screens.ShareToLanScreen;
*///?}

//? if >=26.3 {
/** This screen has settings of a world that may already be open, and applies them all at once. */
@Mixin(WorldOptionsScreen.class)
abstract class LanScreenMixin extends Screen {
    @Shadow private MultiplayerScope wantedMultiplayerScope;
    @Shadow private EditBox portEdit;
    @Unique private Button overlobby$friends;
    @Unique private CycleButton<Boolean> overlobby$lan;
    @Unique private boolean overlobby$built;

    private LanScreenMixin(Component title) {
        super(title);
    }

    @Shadow private void updateGuestCommandAccessButton(IntegratedServer server) {}

    @Shadow private void updatePortControlsState() {}

    @Shadow private void updateApplyChangesActiveState() {}

    /** Above the game's own switches, which are too far down to be seen at once. */
    @Inject(method = "multiplayerOptions", at = @At("HEAD"), require = 0)
    private void overlobby$lan(LinearLayout content, IntegratedServer server, CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null) return;
        LanButtons.opened(world, this);
        overlobby$built = false;
        LinearLayout row = content.addChild(LinearLayout.horizontal().spacing(8));
        overlobby$friends = null;
        if (!world.sharing().hostsWorld()) {
            overlobby$friends = row.addChild(LanButtons.friends(world, 0, 0, LanButtons.FRIENDS, () -> {
                if (world.wanted()) overlobby$openToLan(server);
                updateApplyChangesActiveState();
            }));
        }
        row.addChild(LanButtons.ask(world, 0, 0, LanButtons.ASK));
    }

    @Inject(method = "multiplayerOptions", at = @At("TAIL"), require = 0)
    private void overlobby$lanReady(LinearLayout content, IntegratedServer server, CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null) return;
        overlobby$lan = overlobby$find(content);
        if (world.sharing().hostsWorld()) LanButtons.lock(overlobby$lan);
        if (overlobby$friends == null) return;
        overlobby$built = true;
        if (world.wanted()) overlobby$openToLan(server);
    }

    /** The button exists only after the settings above, and starts off. */
    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void overlobby$ready(CallbackInfo info) {
        updateApplyChangesActiveState();
    }

    /** The first on/off button under the screen's own title for other players. */
    @Unique
    @SuppressWarnings("unchecked")
    private static CycleButton<Boolean> overlobby$find(LinearLayout content) {
        String lan = Component.translatable("menu.multiplayerOptions.lan").getString();
        CycleButton<Boolean>[] found = new CycleButton[1];
        content.visitWidgets(widget -> {
            if (found[0] == null && widget instanceof CycleButton<?> button
                    && button.getMessage().getString().startsWith(lan)
                    && button.getValue() instanceof Boolean) {
                found[0] = (CycleButton<Boolean>) button;
            }
        });
        return found[0];
    }

    /** Friends come in through the same door, so it has to be open. */
    @Unique
    private void overlobby$openToLan(IntegratedServer server) {
        if (wantedMultiplayerScope == MultiplayerScope.LAN) return;
        wantedMultiplayerScope = MultiplayerScope.LAN;
        if (overlobby$lan != null) overlobby$lan.setValue(true);
        updateGuestCommandAccessButton(server);
        updatePortControlsState();
        updateApplyChangesActiveState();
    }

    /** Closing the world to the network ends Friends online too. */
    @Inject(method = "updatePortControlsState", at = @At("TAIL"), require = 0)
    private void overlobby$lanOff(CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null) return;
        if (world.sharing().hostsWorld()) {
            // Its players come in through this port.
            if (portEdit != null) portEdit.setEditable(false);
            LanButtons.lock(portEdit);
            return;
        }
        if (!overlobby$built || overlobby$friends == null || wantedMultiplayerScope == MultiplayerScope.LAN) return;
        world.want(false);
        overlobby$friends.setMessage(Game.text(LanButtons.friendsText(world)));
    }

    @Inject(method = "hasSettingsChanges", at = @At("RETURN"), cancellable = true, require = 0)
    private void overlobby$changed(CallbackInfoReturnable<Boolean> info) {
        WorldSide world = WorldSide.current();
        if (world == null || world.sharing().hostsWorld()) return;
        if (world.wanted() != world.sharing().isShared()) info.setReturnValue(true);
    }

    @Inject(method = "applyChanges", at = @At("TAIL"), require = 0)
    private void overlobby$apply(IntegratedServer server, CallbackInfo info) {
        LanButtons.apply();
    }
}
//?} elif >=26.2 {
/*// Settings of a world that may already be open, applied all at once. Only 26.2 has this screen.
@Mixin(MultiplayerOptionsScreen.class)
abstract class LanScreenMixin extends Screen {
    @Shadow private MultiplayerScope wantedMultiplayerScope;
    @Shadow private EditBox portEdit;
    @Unique private LinearLayout overlobby$content;
    @Unique private Button overlobby$friends;
    @Unique private CycleButton<Boolean> overlobby$lan;

    private LanScreenMixin(Component title) {
        super(title);
    }

    @Shadow private void updatePortControlsState() {}

    @Shadow private void updateApplyChangesActiveState() {}

    // Our switches come first. The screen fills this layout after it has added it.
    @ModifyArg(
            method = "init",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/layouts/HeaderAndFooterLayout;addToContents(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"),
            require = 0)
    private LayoutElement overlobby$lan(LayoutElement added) {
        WorldSide world = WorldSide.current();
        if (world == null || !(added instanceof LinearLayout content)) return added;
        LanButtons.opened(world, this);
        overlobby$content = content;
        overlobby$friends = null;
        LinearLayout row = content.addChild(LinearLayout.horizontal().spacing(8));
        overlobby$first = null;
        if (!world.sharing().hostsWorld()) {
            overlobby$first = row.addChild(LanButtons.friends(world, 0, 0, LanButtons.FRIENDS, () -> {
                if (world.wanted()) overlobby$openToLan();
                updateApplyChangesActiveState();
            }));
        }
        row.addChild(LanButtons.ask(world, 0, 0, LanButtons.ASK));
        return added;
    }

    @Unique private Button overlobby$first;

    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void overlobby$ready(CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null || overlobby$content == null) return;
        overlobby$lan = overlobby$find(overlobby$content);
        if (world.sharing().hostsWorld()) LanButtons.lock(overlobby$lan);
        if (overlobby$first == null) return;
        overlobby$friends = overlobby$first;
        if (world.wanted()) overlobby$openToLan();
        updateApplyChangesActiveState();
    }

    @Unique
    @SuppressWarnings("unchecked")
    private static CycleButton<Boolean> overlobby$find(LinearLayout content) {
        String lan = Component.translatable("menu.multiplayerOptions.lan").getString();
        CycleButton<Boolean>[] found = new CycleButton[1];
        content.visitWidgets(widget -> {
            if (found[0] == null && widget instanceof CycleButton<?> button
                    && button.getMessage().getString().startsWith(lan)
                    && button.getValue() instanceof Boolean) {
                found[0] = (CycleButton<Boolean>) button;
            }
        });
        return found[0];
    }

    // Friends come in through the same door, so it has to be open.
    @Unique
    private void overlobby$openToLan() {
        if (wantedMultiplayerScope == MultiplayerScope.LAN) return;
        wantedMultiplayerScope = MultiplayerScope.LAN;
        if (overlobby$lan != null) overlobby$lan.setValue(true);
        updatePortControlsState();
        updateApplyChangesActiveState();
    }

    // Closing the world to the network ends Friends online too.
    @Inject(method = "updatePortControlsState", at = @At("TAIL"), require = 0)
    private void overlobby$lanOff(CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null) return;
        if (world.sharing().hostsWorld()) {
            // Its players come in through this port.
            if (portEdit != null) portEdit.setEditable(false);
            LanButtons.lock(portEdit);
            return;
        }
        if (overlobby$friends == null || wantedMultiplayerScope == MultiplayerScope.LAN) return;
        world.want(false);
        overlobby$friends.setMessage(Game.text(LanButtons.friendsText(world)));
    }

    @Inject(method = "hasSettingsChanges", at = @At("RETURN"), cancellable = true, require = 0)
    private void overlobby$changed(CallbackInfoReturnable<Boolean> info) {
        WorldSide world = WorldSide.current();
        if (world == null || world.sharing().hostsWorld()) return;
        if (world.wanted() != world.sharing().isShared()) info.setReturnValue(true);
    }

    // What "Apply Changes" does. It has no method of its own in this version.
    @Inject(method = "lambda$init$2", at = @At("TAIL"), require = 0)
    private void overlobby$apply(CallbackInfo info) {
        LanButtons.apply();
    }
}
*///?} else {
/*@Mixin(ShareToLanScreen.class)
abstract class LanScreenMixin extends Screen {
    private LanScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void overlobby$lan(CallbackInfo info) {
        WorldSide world = WorldSide.current();
        if (world == null) return;
        LanButtons.opened(world, this);
        // Below the port, which Minecraft asks for since 1.19.3.
        int y = /^? if >=1.19.3 {^/186/^?} else {^//^124^//^?}^/;
        addRenderableWidget(LanButtons.friends(world, width / 2 - 155, y, LanButtons.FRIENDS, () -> {}));
        addRenderableWidget(LanButtons.ask(world, width / 2 + 155 - LanButtons.ASK, y, LanButtons.ASK));
    }
}
*///?}
