package com.overlobby.mod;

//? if >=1.20.5 {
import com.overlobby.shared.WorldChannel;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * A message on {@code overlobby:world} as the game's packets carry it. The game has no codec for it:
 * the one for payloads it doesn't know gives ours for this channel ({@code mixin.PayloadMixin}).
 */
public record WorldPayload(byte[] bytes) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<WorldPayload> TYPE = new CustomPacketPayload.Type<>(Channel.ID);

    @Override
    public CustomPacketPayload.Type<WorldPayload> type() {
        return TYPE;
    }

    /** As the game's own codec for unknown payloads: the rest of the packet, up to its limit and ours. */
    public static <B extends FriendlyByteBuf> StreamCodec<B, WorldPayload> codec(int max) {
        int limit = Math.min(max, WorldChannel.MAX);
        return CustomPacketPayload.codec((payload, out) -> out.writeBytes(payload.bytes()), in -> {
            int n = in.readableBytes();
            if (n > limit) throw new IllegalArgumentException("Payload may not be larger than " + limit + " bytes");
            byte[] b = new byte[n];
            in.readBytes(b);
            return new WorldPayload(b);
        });
    }
}
//?} else {
/*/^* Only 1.20.5 and newer have payloads of their own type. ^/
final class WorldPayload {
    private WorldPayload() {}
}
*///?}
