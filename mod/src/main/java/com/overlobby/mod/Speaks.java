package com.overlobby.mod;

/** What a player also is before Minecraft 1.20.2, through {@code LanguageMixin}: newer games keep the language themselves. */
public interface Speaks {
    /** As their game said it, {@code pt_br}; empty until it did. */
    String overlobby$language();
}
