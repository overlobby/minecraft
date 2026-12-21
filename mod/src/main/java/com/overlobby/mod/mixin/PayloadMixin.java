package com.overlobby.mod.mixin;

//? if >=1.20.5 {
import com.overlobby.mod.Channel;
import com.overlobby.mod.WorldPayload;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//? if >=1.21.11 {
import net.minecraft.resources.Identifier;
//?} else {
/*import net.minecraft.resources.ResourceLocation;
*///?}

/**
 * The game reads a payload it has no codec for as nothing. For {@code overlobby:world}, in each
 * direction whose reading hook is in place ({@code Channel.codecFor}), ours keeps the bytes. A loader with
 * a codec of its own for the channel would come first.
 */
@Mixin(DiscardedPayload.class)
abstract class PayloadMixin {
    // The game asks for a codec of DiscardedPayload, but the packet takes any CustomPacketPayload: generics
    // are erased, so the raw cast lets ours stand in.
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Inject(method = "codec", at = @At("HEAD"), cancellable = true, require = 0)
    //? if >=1.21.11 {
    private static <T extends FriendlyByteBuf> void overlobby$payload(Identifier id, int max, CallbackInfoReturnable<StreamCodec<T, DiscardedPayload>> info) {
    //?} else {
    /*private static <T extends FriendlyByteBuf> void overlobby$payload(ResourceLocation id, int max, CallbackInfoReturnable<StreamCodec<T, DiscardedPayload>> info) {
    *///?}
        if (Channel.ID.equals(id) && Channel.codecFor(max)) info.setReturnValue((StreamCodec) WorldPayload.codec(max));
    }
}
//?} else {
/*import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/^* Before 1.20.5 the game keeps the bytes of every payload: nothing to change. ^/
@Pseudo
@Mixin(targets = "net.minecraft.network.protocol.common.custom.DiscardedPayload")
abstract class PayloadMixin {}
*///?}
