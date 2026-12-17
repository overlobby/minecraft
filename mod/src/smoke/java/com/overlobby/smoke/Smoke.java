package com.overlobby.smoke;

import com.overlobby.shared.Sharing;

/** A second mod, only for tests: puts the fake core in and opens the remote control. */
public final class Smoke {
    private Smoke() {}

    static void start() {
        if (!Boolean.getBoolean("overlobby.smoke.real")) Sharing.factory = FakeCore::new;
        Integer port = Integer.getInteger("overlobby.smoke.port");
        if (port != null) Remote.listen(port);
    }
}
