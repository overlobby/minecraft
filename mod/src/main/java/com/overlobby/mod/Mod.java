package com.overlobby.mod;

import com.overlobby.core.Overlobby.Kind;
import com.overlobby.core.Overlobby.Log;
import com.overlobby.core.Overlobby.Setup;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** What every part needs. A loader's start-up only says its own name. */
public final class Mod {
    public static final Logger LOG = LogManager.getLogger("Overlobby");
    private static volatile String loader = "unknown";

    private Mod() {}

    public static void start(String loaderName) {
        loader = loaderName;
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
                LOG.info(message);
            }

            @Override
            public void warn(String message) {
                LOG.warn(message);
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
