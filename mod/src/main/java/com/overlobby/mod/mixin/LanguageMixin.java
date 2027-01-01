package com.overlobby.mod.mixin;

import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
//? if <1.20.2 {
/*import com.overlobby.mod.Speaks;
import net.minecraft.network.protocol.game.ServerboundClientInformationPacket;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?}

/** Before 1.20.2 the game forgets which language a player's game is set to. */
@Mixin(ServerPlayer.class)
//? if <1.20.2 {
/*abstract class LanguageMixin implements Speaks {
    @Unique private String overlobby$language = "";

    @Inject(method = "updateOptions", at = @At("HEAD"), require = 0)
    private void overlobby$options(ServerboundClientInformationPacket packet, CallbackInfo info) {
        overlobby$language = packet.language();
    }

    @Override
    public String overlobby$language() {
        return overlobby$language;
    }
}
*///?} else {
abstract class LanguageMixin {}
//?}
