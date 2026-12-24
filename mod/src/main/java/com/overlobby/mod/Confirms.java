package com.overlobby.mod;

import com.mojang.authlib.GameProfile;

/** What a login in the game's classes also is, through {@code LoginMixin}. */
public interface Confirms {
    /** Minecraft confirmed this account for the login. */
    void overlobby$isReal(GameProfile profile);
}
