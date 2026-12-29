package com.overlobby.mod.client;

import com.overlobby.mod.Local;
import java.net.URI;

/** Our paid plan, as far as the mod tells of it. */
final class Ultra {
    /** How large a world may be with it. A world whose limit is this has it. */
    static long world() {
        return Local.sharing().offer().ultraWorld();
    }

    static final URI PAGE = URI.create("https://app.overlobby.com/billing");

    private Ultra() {}
}
