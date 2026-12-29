package com.overlobby.core;

import com.overlobby.core.impl.Core;

/**
 * JSON from outside, read by the core's own reader, so that the game's side takes exactly what the core
 * takes: RFC 8259's grammar, each key once in an object, and nested 16 deep at most. The caller bounds
 * the length.
 */
public final class JsonReader {
    /** Not JSON as this reader takes it. */
    public static final class Malformed extends Exception {
        public Malformed() {
            super("JSON");
        }
    }

    private JsonReader() {}

    /** Objects as maps, arrays as lists, numbers as Double, text, booleans and null. */
    public static Object read(String text) throws Malformed {
        return Core.readJson(text);
    }

    /** The mod list of PROTOCOL 13.7, as MODS carries it; null if anything in it breaks the rules there. */
    public static Worlds.ModList modList(String text) throws Malformed {
        return Core.readModList(read(text));
    }

    /** The list as {@link #modList} reads it. */
    public static String text(Worlds.ModList list) {
        return Core.modListText(list);
    }
}
