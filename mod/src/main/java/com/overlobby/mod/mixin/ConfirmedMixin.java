package com.overlobby.mod.mixin;

//? if >=26.4 {
import com.mojang.authlib.minecraft.SessionService;
import com.mojang.authlib.services.ProfileResult;
import com.overlobby.mod.Confirms;
import java.net.InetAddress;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
*///?}

/** What Minecraft itself answers about an account. Without an answer the game goes on with a made-up id. */
//? if >=26.4 {
@Mixin(targets = "net.minecraft.server.network.ServerLoginPacketListenerImpl$1")
abstract class ConfirmedMixin {
    @Shadow @Final ServerLoginPacketListenerImpl this$0;

    @Redirect(method = "run", at = @At(value = "INVOKE",
            target = "Lcom/mojang/authlib/minecraft/SessionService;hasJoinedServer(Ljava/lang/String;Ljava/lang/String;Ljava/net/InetAddress;)Lcom/mojang/authlib/services/ProfileResult;"),
            require = 0)
    private ProfileResult overlobby$answered(SessionService service, String name, String id, InetAddress address)
            throws com.mojang.authlib.exceptions.AuthenticationUnavailableException {
        ProfileResult result = service.hasJoinedServer(name, id, address);
        if (result != null && (Object) this$0 instanceof Confirms login) login.overlobby$isReal(result.profile());
        return result;
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.server.network.ServerLoginPacketListenerImpl$1")
abstract class ConfirmedMixin {}
*///?}
