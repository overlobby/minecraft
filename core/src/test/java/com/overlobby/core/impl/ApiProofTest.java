package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The proof to the API, against values the API's own code wrote. */
class ApiProofTest {
    @Test
    void vectors() throws Exception {
        Map<?, ?> file;
        try (var in = ApiProofTest.class.getResourceAsStream("/vectors-api.json")) {
            file = (Map<?, ?>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        List<?> proofs = (List<?>) file.get("proofs");
        assertFalse(proofs.isEmpty());
        for (Object o : proofs) {
            Map<?, ?> v = (Map<?, ?>) o;
            String name = (String) v.get("name");
            Keys.Pair mod = new Keys.Pair(bytes(v, "mod_private_key"));
            assertArrayEquals(bytes(v, "mod_public_key"), mod.publicKey(), name);
            byte[] shared = mod.shared(bytes(v, "server_key"));
            assertArrayEquals(bytes(v, "shared_secret"), shared, name);
            assertEquals(Link.GAME, v.get("game"), name);
            Api.Self self = new Api.Self((String) v.get("kind"), (String) v.get("device_name"), (String) v.get("os"),
                    (String) v.get("mod_version"), (String) v.get("game_version"), (String) v.get("loader"));
            assertArrayEquals(bytes(v, "proof"), Api.proof(shared, (String) v.get("challenge_id"), bytes(v, "nonce"), self), name);
        }
    }

    private static byte[] bytes(Map<?, ?> v, String field) {
        return Base64.getDecoder().decode((String) v.get(field));
    }
}
