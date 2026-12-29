package com.overlobby.shared;

import com.overlobby.core.Worlds.Save;

/** What the host is told about saving, before it goes wrong. */
public final class SaveLines {
    private SaveLines() {}

    /** Whether the world is near its size limit: from 80 % of it, until it is over and saving fails. */
    public static boolean nearLimit(Save save) {
        return nearlyFull(save) && save.size() <= save.limit();
    }

    /** From 80 % of its size limit, also when it is over. */
    public static boolean nearlyFull(Save save) {
        return save.limit() > 0 && save.size() >= save.limit() - save.limit() / 5;
    }

    /** Saving stopped because the world is over its limit. */
    public static boolean full(Save save) {
        return save.failing() && save.reason().equals("too_large");
    }

    /** "This world uses 2.8 GB of its 3 GB. ..."; empty when it is not near. */
    public static String nearLimitLine(Save save) {
        return nearLimit(save) ? Words.get("save.near_limit", Words.size(save.size()), Words.size(save.limit())) : "";
    }
}
