package com.overlobby.core.impl;

import com.overlobby.core.Overlobby;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * Newer lists come from the locations themselves, so they do not depend on the API. While none can
 * be reached they come from elsewhere, so an old jar finds locations that have all moved.
 */
final class ListRefresh {
    private ListRefresh() {}

    static URI at(PopList.Pop p) {
        return URI.create("https://" + p.host() + ":" + p.port() + "/v1/poplist");
    }

    /** The first newer list that is signed by us, already kept in its file; null if there is none. Waits. */
    static PopList newer(Http http, List<URI> from, long serial, List<byte[]> keys, Store store, Overlobby.Log log)
            throws IOException {
        IOException last = null;
        for (URI uri : from) {
            try {
                Http.Answer a = http.send(uri, new Http.Request("GET", Map.of(), null, null, 0), PopList.MAX_BYTES, null, 0);
                if (a.status() != 200) continue;
                PopList l = PopList.open(a.body(), keys);
                if (l.serial() <= serial) continue;
                store.keepList(a.body());
                return l;
            } catch (Bytes.Malformed e) {
                log.warn("A list of locations that isn't signed by us was ignored.");
            } catch (IOException e) {
                last = e;
            }
        }
        if (last != null) throw last;
        return null;
    }
}
