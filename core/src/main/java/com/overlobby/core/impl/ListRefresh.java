package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.net.URI;
import java.util.List;

/** Newer lists come from the locations themselves, so they do not depend on the API. */
final class ListRefresh {
    private ListRefresh() {}

    /** The first newer list that is signed by us, already kept in its file; null if there is none. Waits. */
    static PopList newer(Http http, List<PopList.Pop> from, long serial, List<byte[]> keys, Store store, Overlobby.Log log)
            throws IOException {
        IOException last = null;
        for (PopList.Pop p : from) {
            try {
                Http.Answer a = http.request(URI.create("https://" + p.host() + ":" + p.port() + "/v1/poplist"), null, null, PopList.MAX_BYTES);
                if (a.status() != 200) continue;
                PopList l = PopList.open(a.body(), keys);
                if (l.serial() <= serial) continue;
                store.keepList(a.body());
                return l;
            } catch (Bytes.Malformed e) {
                log.warn("A location gave a list that isn't signed by us. It is ignored.");
            } catch (IOException e) {
                last = e;
            }
        }
        if (last != null) throw last;
        return null;
    }
}
