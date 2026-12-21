package com.overlobby.shared;

import com.overlobby.core.Worlds.Save;

/** What the host is told about saving, before it goes wrong. */
public final class SaveLines {
    private SaveLines() {}

    /** Whether the world is near its size limit: from 90 % of it, until it is over and saving fails. */
    public static boolean nearLimit(Save save) {
        long limit = save.limit();
        return limit > 0 && save.size() <= limit && save.size() >= limit - limit / 10;
    }

    /** "This world uses 2.8 GB of its 3 GB. ..."; empty when it is not near. */
    public static String nearLimitLine(Save save) {
        return nearLimit(save) ? Words.get("save.near_limit", Words.size(save.size()), Words.size(save.limit())) : "";
    }
}
