package com.overlobby.plugin;

import com.overlobby.shared.VoicePlugin;
import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import org.bukkit.Server;

/** Only loaded when the voice chat plugin is there. */
final class Voice {
    private Voice() {}

    static void register(Server server) {
        BukkitVoicechatService voice = server.getServicesManager().load(BukkitVoicechatService.class);
        if (voice != null) voice.registerPlugin(new VoicePlugin());
    }
}
