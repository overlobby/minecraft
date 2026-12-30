package com.overlobby.mod;

import java.net.SocketAddress;

/** What a connection in the game's classes also is, through {@code ConnectionMixin}. */
public interface Seen {
    /** The address its socket has, also where the game is told the player's own; null before it is connected. */
    SocketAddress overlobby$seen();
}
