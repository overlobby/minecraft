package com.overlobby.core;

import java.util.Set;

/**
 * Mods that only change what their player sees or presses, by id: a world has nothing of theirs, so who hosts
 * it may have them or not, in any version (PROTOCOL 13.7). A list, because Forge's and NeoForge's mods seldom
 * say so themselves. A mod that adds anything to a world must never be here: opened without it, the world
 * loses that. The effects these add are not told to friends who join, either. One that is missing here is only
 * asked for as any mod is.
 */
public final class PlayerSideMods {
    private static final Set<String> IDS = Set.of(
            "xaerominimap", "xaerominimapfair", "xaeroworldmap", "journeymap",
            "sodium", "sodium_extra", "reeses_sodium_options", "sodium_options_api", "sodium_dynamic_lights", "sodiumdynamiclights", "embeddium", "rubidium", "iris", "oculus", "euphoria_patcher",
            "entityculling", "immediatelyfast", "moreculling", "dynamic_fps", "badoptimizations", "particle_core",
            "entity_texture_features", "entity_model_features", "continuity", "lambdynlights",
            "notenoughanimations", "skinlayers3d", "waveycapes", "firstperson", "betterthirdperson", "chat_heads", "chatanimation", "capes",
            "mousetweaks", "controlling", "searchables", "inventoryprofilesnext", "libipn", "invmove",
            "betterf3", "betteradvancements", "paginatedadvancements", "advancementplaques", "cherishedworlds", "cwb", "rrls", "drippyloadingscreen",
            "dynamiccrosshair", "cutthrough", "freecam", "litematica", "malilib", "craftpresence", "resourcify",
            // What these bring or need, which NeoForge lists as mods of their own. Nothing of a world's either.
            "xaerolib", "commonnetworking", "journeymap_api", "transition", "trender", "conditional_mixin", "dynamic_fps_common", "libbamboo",
            "fabric_api_base", "fabric_block_view_api_v2", "fabric_renderer_api_v1", "fabric_rendering_data_attachment_v1",
            "cloth_config", "iceberg", "konkrete", "melody", "fzzy_config", "unilib", "txnilib", "fancymenu");

    /** Those the API named since this version (PROTOCOL 6). */
    private static volatile Set<String> since = Set.of();

    private PlayerSideMods() {}

    public static boolean has(String id) {
        return IDS.contains(id) || since.contains(id);
    }

    public static void alsoThese(Set<String> ids) {
        since = Set.copyOf(ids);
    }
}
