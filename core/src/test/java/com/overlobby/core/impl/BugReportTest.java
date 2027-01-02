package com.overlobby.core.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Report;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BugReportTest extends WholeCore {
    private static String send(Overlobby o, Report r) throws Exception {
        CompletableFuture<String> sent = new CompletableFuture<>();
        o.report(r, sent::complete);
        return sent.get(20, TimeUnit.SECONDS);
    }

    @Test
    void goesToTheApiWithoutGoingOnline() throws Exception {
        net("fra");
        Path crash = Files.writeString(folder.resolve("crash-1-client.txt"), "java.lang.Error: x\n\tat com.overlobby.mod.Gate.a(Gate.java:1)\n");
        Overlobby o = net.core();
        assertEquals("", send(o, new Report("FriendsPage, Go online", " ", List.of("12:00:00 hello"), List.of("sodium 1.2.3"), crash)));
        assertEquals(List.of("POST /agent/v1/bug-reports"), net.api.calls, "no session, no guest");
        Map<?, ?> m = (Map<?, ?>) Json.parse(net.api.reports.get(0));
        assertEquals("Minecraft mod 1.2.0", m.get("agent_version"));
        assertEquals("No message. FriendsPage, Go online", m.get("message"));
        assertEquals(List.of("sodium 1.2.3"), ((Map<?, ?>) m.get("data")).get("mods"));
        List<?> logs = (List<?>) m.get("logs");
        assertEquals("12:00:00 hello", ((Map<?, ?>) logs.get(0)).get("text"));
        assertTrue(((Map<?, ?>) logs.get(1)).get("text").toString().startsWith("java.lang.Error: x\n"));
    }

    @Test
    void saysWhyItWasNotSent() throws Exception {
        net("fra");
        net.api.fail = "429 rate_limited";
        assertEquals("rate_limited", send(net.core(), new Report("x", "y", List.of(), List.of(), null)));
    }

    @Test
    void theLargestFitsTheApi() throws Exception {
        Path crash = Files.writeString(folder.resolve("crash-1-client.txt"), "\"\n\u0001".repeat(200_000));
        List<String> mods = java.util.Collections.nCopies(5_000, "m".repeat(130));
        Report r = new Report("p".repeat(500), "\u4e16".repeat(3_000), List.of("\"".repeat(200_000)), mods, crash);
        Api.Self self = new Api.Self("world", "Minecraft", "linux", "9".repeat(32), "26.4", "fabric");
        String json = Json.encode(BugReport.body(r, self, new byte[32], new Overlobby.State(Overlobby.Phase.CLOSED,
                Overlobby.Problem.NONE, "", 0, "", List.of(), "", List.of(), "")));
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length < 1 << 20);
    }

    @Test
    void namesAddressesAndTokensAreTakenOut() {
        String clean = BugReport.clean("C:\\Users\\Tom Smith\\mods\\a.jar /home/tom/x "
                + "from /203.0.113.7:51234 and /[2001:db8:0:0:0:0:0:1]:25565 --accessToken abc.def eyJhbGciOiJIUzI1.NiJ9\u0000"
                + " playerdata/069a79f4-44e9-4726-a5be-fca90e38aaf5.dat"
                + " [Render thread/INFO] 1.20.1/47.4.32 a/b:12 sodium 1.2.3.4");
        for (String gone : List.of("Tom", "tom", "203.0", "2001:db8", "abc.def", "069a79f4", "eyJ", "\u0000")) assertFalse(clean.contains(gone), clean);
        for (String kept : List.of("\\mods\\a.jar", "/x ", "[Render thread/INFO]", "1.20.1/47.4.32", "a/b:12", "1.2.3.4")) assertTrue(clean.contains(kept), clean);
    }
}
