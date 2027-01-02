package com.overlobby.mod;

import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.Log;
import com.overlobby.core.Overlobby.Setup;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import net.minecraft.SharedConstants;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.message.ParameterizedMessage;

/** What every part needs. A loader's start-up only says its own name. */
public final class Mod {
    private static final Logger LOG = LogManager.getLogger("Overlobby");
    private static final int KEPT_LINES = 400;
    private static final int KEPT_LINE = 500;
    /** The newest lines we wrote into the game's log, for a bug report. That log has the chat in it, and is never sent. */
    private static final Deque<String> KEPT = new ArrayDeque<>();
    private static volatile String loader = "unknown";

    private Mod() {}

    public static void start(String loaderName) {
        loader = loaderName;
    }

    public static void info(String message, Object... with) {
        String line = ParameterizedMessage.format(message, with);
        LOG.info(line);
        keep(line);
    }

    public static void warn(String message, Object... with) {
        String line = ParameterizedMessage.format(message, with);
        LOG.warn(line);
        keep("! " + line);
    }

    private static void keep(String line) {
        String at = LocalTime.now().truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_LOCAL_TIME);
        synchronized (KEPT) {
            if (KEPT.size() == KEPT_LINES) KEPT.removeFirst();
            KEPT.add(at + " " + (line.length() > KEPT_LINE ? line.substring(0, KEPT_LINE) : line));
        }
    }

    static List<String> kept() {
        synchronized (KEPT) {
            return List.copyOf(KEPT);
        }
    }

    static String loader() {
        return loader;
    }

    public static String gameVersion() {
        //? if >=1.21.6 {
        return SharedConstants.getCurrentVersion().name();
        //?} else {
        /*return SharedConstants.getCurrentVersion().getName();
        *///?}
    }

    /** The game's data version, which its files carry. */
    public static int dataVersion() {
        //? if >=1.21.6 {
        return SharedConstants.getCurrentVersion().dataVersion().version();
        //?} else {
        /*return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
        *///?}
    }

    static Setup setup(Kind kind, Path folder) {
        String game = gameVersion();
        return new Setup(kind, folder, version(), game, loader, new Log() {
            @Override
            public void info(String message) {
                Mod.info("{}", message);
            }

            @Override
            public void warn(String message) {
                Mod.warn("{}", message);
            }
        });
    }

    private static String version() {
        try (InputStream in = Mod.class.getResourceAsStream("version.txt")) {
            return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }
}
