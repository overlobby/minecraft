package com.overlobby.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.overlobby.core.Overlobby;
import com.overlobby.core.Overlobby.Extra;
import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.Phase;
import com.overlobby.core.Overlobby.Problem;
import com.overlobby.core.Overlobby.Setup;
import com.overlobby.core.Overlobby.State;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What friends' voice chat is told, whatever the game is online as. */
class VoicePortTest {
    private static final UUID HOST = new UUID(0, 1);
    private static final UUID FRIEND = new UUID(0, 2);

    @TempDir
    Path folder;

    private final Function<Setup, Overlobby> real = Sharing.factory;
    private Consumer<State> core;
    private Sharing sharing;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void start() {
        Sharing.factory = setup -> (Overlobby) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Overlobby.class}, (self, method, args) -> {
            if (method.getName().equals("onChange")) core = (Consumer<State>) args[0];
            return null;
        });
        Setup setup = new Setup(Kind.WORLD, folder, "1.0.0", "26.4", "fabric", null);
        sharing = new Sharing(setup, new Settings(folder.resolve("settings.txt"), Runnable::run, false), Runnable::run, state -> {});
        VoicePort.use(sharing, HOST::equals);
        sharing.worlds();
    }

    @AfterEach
    void stop() {
        VoicePort.use(null);
        Sharing.factory = real;
    }

    private void says(Phase phase, String voice) {
        List<Extra> extras = voice.isEmpty() ? List.of() : List.of(new Extra(Overlobby.VOICE, voice, true));
        core.accept(new State(phase, Problem.NONE, "", 0, "", List.of(), "", extras, ""));
    }

    @Test
    void aHostedWorldsAddressIsToldThoughTheComputersOwnGameIsClosed() {
        says(Phase.CLOSED, "world.example.net:31042");
        assertEquals("", VoicePort.address(), "nothing is hosted yet");
        sharing.hostedWorld(25_600);
        assertEquals("world.example.net:31042", VoicePort.address());
        says(Phase.CLOSED, "");
        assertEquals("", VoicePort.address(), "no location has a port for it");
        says(Phase.CLOSED, "world.example.net:31042");
        sharing.hostedWorld(0);
        assertEquals("", VoicePort.address(), "somebody else hosts it");
    }

    @Test
    void theHostsOwnGameNeedsNoAddress() {
        assertTrue(VoicePort.playsHere(HOST));
        assertFalse(VoicePort.playsHere(FRIEND));
        VoicePort.use(sharing);
        assertFalse(VoicePort.playsHere(HOST), "on a server everybody comes from elsewhere");
    }
}
