package com.overlobby.mod.client;

import java.net.URI;

/** Our paid plan, as far as the mod tells of it. */
final class Ultra {
    /** How large a world may be with it. A world whose limit is this has it. */
    static final long WORLD = 20L << 30;
    static final URI PAGE = URI.create("https://app.overlobby.com/billing");

    private Ultra() {}
}
