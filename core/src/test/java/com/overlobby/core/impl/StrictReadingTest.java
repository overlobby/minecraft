package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What comes from outside is read as its format says, or not at all: JSON, and the list's worlds tag. */
class StrictReadingTest {
    @Test
    void jsonNumbersFollowItsGrammar() throws Exception {
        for (String good : List.of("0", "-0", "12", "-3.25", "1e3", "1E+3", "2.5e-1", "0.5")) {
            assertNotNull(Json.parse(good), good);
        }
        assertEquals(-3.25, Json.parse("-3.25"));
        for (String bad : List.of("+1", "01", "-01", "1.", ".5", "-", "1e", "1e+", "1.e3", "--1", "0x10", "1.5.2")) {
            assertThrows(Bytes.Malformed.class, () -> Json.parse(bad), bad);
        }
    }

    @Test
    void jsonRefusesTwoOfOneKey() throws Exception {
        assertEquals(Map.of("a", 1.0, "b", 2.0), Json.parse("{\"a\":1,\"b\":2}"));
        assertThrows(Bytes.Malformed.class, () -> Json.parse("{\"a\":1,\"a\":2}"));
        assertThrows(Bytes.Malformed.class, () -> Json.parse("{\"a\":{\"b\":1,\"b\":1}}"));
    }

    @Test
    void jsonRefusesHalfASurrogatePair() throws Exception {
        assertEquals("\uD83D\uDE00", Json.parse("\"\\ud83d\\ude00\""));
        assertEquals("\uD83D\uDE00", Json.parse("\"\uD83D\uDE00\""));
        for (String bad : List.of("\"\\ud83d\"", "\"\\ude00\"", "\"\\ud83dx\"", "\"\\ude00\\ud83d\"", "\"\uD83D\"")) {
            assertThrows(Bytes.Malformed.class, () -> Json.parse(bad), bad);
        }
    }

    @Test
    void jsonWritesWhatItReads() throws Exception {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("s", "a\"\\\n\u00e9\uD83D\uDE00");
        m.put("n", 42L);
        m.put("l", List.of("x", "y"));
        m.put("b", true);
        m.put("z", null);
        assertEquals("{\"s\":\"a\\\"\\\\\\u000a\u00e9\\ud83d\\ude00\",\"n\":42,\"l\":[\"x\",\"y\"],\"b\":true,\"z\":null}", Json.encode(m));
        Map<?, ?> back = (Map<?, ?>) Json.parse(Json.encode(m));
        assertEquals(m.get("s"), back.get("s"));
        assertEquals(42.0, back.get("n"));
    }

    private static byte[] str8(String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(1 + b.length).put((byte) b.length).put(b).array();
    }

    /** A list whose extension bytes are tag 1 with this value. */
    private static byte[] listWithWorlds(byte[] value) {
        ByteArrayOutputStream ext = new ByteArrayOutputStream();
        ext.write(1);
        ext.writeBytes(ByteBuffer.allocate(2).putShort((short) value.length).array());
        ext.writeBytes(value);
        byte[] e = ext.toByteArray();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes("GSPL".getBytes(StandardCharsets.US_ASCII));
        b.write(1);
        b.writeBytes(ByteBuffer.allocate(18).putLong(9).putLong(1).putShort((short) e.length).array());
        b.writeBytes(e);
        b.writeBytes(new byte[2]);
        return b.toByteArray();
    }

    @Test
    void bytesAfterTheGateKeysMeanNoSharedWorlds() throws Exception {
        ByteArrayOutputStream v = new ByteArrayOutputStream();
        v.writeBytes(str8("gate.example.net"));
        v.writeBytes(str8("store.example.net"));
        v.write(1);
        v.writeBytes(new byte[32]);
        assertNotNull(PopList.read(listWithWorlds(v.toByteArray())).worlds());
        v.write(0);
        PopList l = PopList.read(listWithWorlds(v.toByteArray()));
        assertNull(l.worlds());
        assertEquals(9, l.serial(), "the locations are used as ever");
    }
}
