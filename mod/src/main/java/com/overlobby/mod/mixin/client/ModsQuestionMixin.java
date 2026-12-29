package com.overlobby.mod.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
//? if >=1.21 {
import com.overlobby.mod.HostMods;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=1.21.11 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}
//?} else {
/*import org.spongepowered.asm.mixin.Pseudo;
*///?}

/**
 * The game reads a question of the login that it doesn't know as nothing: ours keeps its bytes. Before
 * Fabric's own hook there, which takes every question.
 */
//? if >=1.21 {
@Mixin(value = ClientboundCustomQueryPacket.class, priority = 500)
abstract class ModsQuestionMixin {
    @Inject(method = "readPayload", at = @At("HEAD"), cancellable = true, require = 0)
    //? if >=1.21.11 {
    private static void overlobby$readMods(Identifier id, FriendlyByteBuf in, CallbackInfoReturnable<CustomQueryPayload> info) {
    //?} else {
    /*private static void overlobby$readMods(ResourceLocation id, FriendlyByteBuf in, CallbackInfoReturnable<CustomQueryPayload> info) {
    *///?}
        HostMods.Question ours = HostMods.read(id, in);
        if (ours != null) info.setReturnValue(ours);
    }
}
//?} else {
/*@Pseudo
@Mixin(targets = "net.minecraft.network.protocol.login.ClientboundCustomQueryPacket")
abstract class ModsQuestionMixin {}
*///?}
