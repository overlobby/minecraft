package com.overlobby.mod;

/** What a player's connection in the game's classes also is, through {@code OwnerMixin}. */
public interface Here {
    /** Whether they play in this very game, not over a network. */
    boolean overlobby$here();
}
