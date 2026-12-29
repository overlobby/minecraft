package com.overlobby.mod;

//? if >=1.21 {
import com.overlobby.core.PlayerSideMods;
import io.netty.buffer.Unpooled;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.Holder;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.world.effect.MobEffect;

/**
 * The loaders tell each friend every entry the host's mods add to the game, and a friend whose game lacks
 * one is refused. A map that only the host looks at adds effects too, so that servers can turn it off: those
 * are left out here, and never sent. Only effects, as these are all that such mods add, and only of mods in
 * {@link PlayerSideMods}: anything else a friend's game may really need. And only when theirs have the last
 * numbers, as a gap between the others breaks a friend's game later: with one, friends are refused as without us.
 */
public final class HostOnly {
    private static final String EFFECTS = "minecraft:mob_effect";
    /** The world they were left out in for someone, whose game has no number for these. */
    private static volatile WeakReference<WorldSide> leftOutIn = new WeakReference<>(null);

    private HostOnly() {}

    /** Whether an entry, such as {@code xaerominimap:no_minimap}, is the host's alone. */
    private static boolean hostOnly(Object id) {
        String name = String.valueOf(id);
        int colon = name.indexOf(':');
        return colon > 0 && PlayerSideMods.has(name.substring(0, colon));
    }

    /** Whether some of these are the host's alone, and come after all others. */
    private static boolean canLeaveOut(Map<Integer, ?> byNumber) {
        int first = Integer.MAX_VALUE;
        int last = -1;
        for (Map.Entry<Integer, ?> e : byNumber.entrySet()) {
            if (hostOnly(e.getValue())) first = Math.min(first, e.getKey());
            else last = Math.max(last, e.getKey());
        }
        return first != Integer.MAX_VALUE && last < first;
    }

    private static void leftOut() {
        leftOutIn = new WeakReference<>(WorldSide.current());
    }

    /** What Fabric tells friends: the number of each entry, by registry. Made anew for each of them. */
    public static <K> void fabric(Map<K, ? extends Map<?, Integer>> registries) {
        if (registries == null || !WorldSide.isShared()) return;
        registries.entrySet().removeIf(e -> {
            if (!EFFECTS.equals(String.valueOf(e.getKey()))) return false;
            Map<Integer, Object> byNumber = new HashMap<>();
            e.getValue().forEach((id, number) -> byNumber.put(number, id));
            if (!canLeaveOut(byNumber)) return false;
            e.getValue().keySet().removeIf(HostOnly::hostOnly);
            leftOut();
            // Only the game's own are left, which Fabric tells nobody about.
            return e.getValue().keySet().stream().allMatch(id -> String.valueOf(id).startsWith("minecraft:"));
        });
    }

    /** What NeoForge tells a friend, one registry at a time. */
    public static <P> Consumer<P> neoForge(Consumer<P> sender) {
        return WorldSide.isShared() ? payload -> sender.accept(without(payload)) : sender;
    }

    @SuppressWarnings("unchecked")
    private static <P> P without(P payload) {
        if (!payload.getClass().getSimpleName().equals("FrozenRegistryPayload")) return payload;
        try {
            Object registry = payload.getClass().getMethod("registryName").invoke(payload);
            if (!EFFECTS.equals(String.valueOf(registry))) return payload;
            Object all = payload.getClass().getMethod("snapshot").invoke(payload);
            Map<Integer, Object> ids = new LinkedHashMap<>((Map<Integer, Object>) all.getClass().getMethod("getIds").invoke(all));
            if (!canLeaveOut(ids)) return payload;
            ids.values().removeIf(HostOnly::hostOnly);
            Map<Object, Object> aliases = (Map<Object, Object>) all.getClass().getMethod("getAliases").invoke(all);
            // A snapshot is only made from a registry, or from what one sent.
            FriendlyByteBuf sent = new FriendlyByteBuf(Unpooled.buffer());
            sent.writeVarInt(ids.size());
            ids.forEach((number, id) -> sent.writeVarInt(number).writeUtf(String.valueOf(id)));
            sent.writeVarInt(aliases.size());
            aliases.forEach((from, to) -> sent.writeUtf(String.valueOf(from)).writeUtf(String.valueOf(to)));
            Object some = ((StreamCodec<FriendlyByteBuf, ?>) all.getClass().getField("STREAM_CODEC").get(null)).decode(sent);
            if (!ids.equals(all.getClass().getMethod("getIds").invoke(some))) throw new IllegalStateException();
            Constructor<?> make = payload.getClass().getConstructor(registry.getClass(), all.getClass());
            P result = (P) make.newInstance(registry, some);
            leftOut();
            return result;
        } catch (ReflectiveOperationException | RuntimeException e) {
            // As without us: a friend who lacks the mod is refused.
            Mod.LOG.warn("The host's own mods could not be left out ({}).", e.getClass().getSimpleName());
            return payload;
        }
    }

    /**
     * Whether this must not go to a friend: an effect their game was not told of would end their connection.
     * Whoever has no loader is told of none, so all are kept back while the world is online.
     */
    public static boolean hides(Packet<?> packet) {
        Holder<MobEffect> effect = packet instanceof ClientboundUpdateMobEffectPacket update ? update.getEffect()
                : packet instanceof ClientboundRemoveMobEffectPacket remove ? remove.effect() : null;
        if (effect == null) return false;
        WorldSide world = WorldSide.current();
        if (world == null || !world.sharing().isShared() && leftOutIn.get() != world) return false;
        return effect.unwrapKey().filter(key -> {
            //? if >=1.21.11 {
            return hostOnly(key.identifier());
            //?} else {
            /*return hostOnly(key.location());
            *///?}
        }).isPresent();
    }
}
//?} else {
/*final class HostOnly {
    private HostOnly() {}
}
*///?}
