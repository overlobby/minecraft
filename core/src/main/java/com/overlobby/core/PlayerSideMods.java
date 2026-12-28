package com.overlobby.core;

import java.util.Set;

/**
 * Mods that only change what their player sees or presses, by id: a world has nothing of theirs, so who hosts
 * it may have them or not, in any version (PROTOCOL 13.7). A list, because Forge's and NeoForge's mods seldom
 * say so themselves. A mod that adds anything to a world must never be here: opened without it, the world
 * loses that. One that is missing here is only asked for as any mod is.
 */
final class PlayerSideMods {
    private static final Set<String> IDS = Set.of(
            "xaerominimap", "xaerominimapfair", "xaeroworldmap", "journeymap",
            "sodium", "sodium_extra", "reeses_sodium_options", "sodium_options_api", "sodium_dynamic_lights", "sodiumdynamiclights", "embeddium", "rubidium", "iris", "oculus", "euphoria_patcher",
            "entityculling", "immediatelyfast", "moreculling", "dynamic_fps", "badoptimizations", "particle_core",
            "entity_texture_features", "entity_model_features", "continuity", "lambdynlights",
            "notenoughanimations", "skinlayers3d", "waveycapes", "firstperson", "betterthirdperson", "chat_heads", "chatanimation", "capes",
            "mousetweaks", "controlling", "searchables", "inventoryprofilesnext", "libipn", "invmove",
            "betterf3", "betteradvancements", "paginatedadvancements", "advancementplaques", "cherishedworlds", "cwb", "rrls", "drippyloadingscreen",
            "dynamiccrosshair", "cutthrough", "freecam", "litematica", "malilib", "craftpresence", "resourcify");

    private PlayerSideMods() {}

    static boolean has(String id) {
        return IDS.contains(id);
    }
}
