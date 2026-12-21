package com.overlobby.mod.client;

import com.overlobby.mod.WorldSide;
import com.overlobby.mod.WorldSide.Guest;
import com.overlobby.shared.Person;
import com.overlobby.shared.Words;
import java.util.Arrays;
import net.minecraft.client.gui.screens.Screen;

/** One player in the world, from their name on the Friends screen: what the host can do about them. */
final class PlayerPage extends Page {
    private static final int W = 200;

    private final Person person;
    private String problem = "";
    private int titleY;

    PlayerPage(WorldSide world, Person person, Screen back) {
        super(world, back, Words.clean(person.name(), 32));
        this.person = person;
    }

    private boolean commands() {
        return world.guests().stream().anyMatch(g -> g.person().id().equals(person.id()) && g.commands());
    }

    private boolean here() {
        for (Guest g : world.guests()) if (g.person().id().equals(person.id())) return true;
        return false;
    }

    /** "Let Ben host" is offered to the owner of the shared world, for a player whose mod can be told. */
    private boolean offerHost() {
        return Hosts.mayLetHost(person.id());
    }

    @Override
    Object contents() {
        return Arrays.asList(here(), commands(), world.canGiveCommands(), offerHost(), Hosts.canHost(person.id()), problem);
    }

    @Override
    public void tick() {
        // Gone from the world: nothing is left to do about them.
        if (!here() && Ui.shown() == this) {
            onClose();
            return;
        }
        Hosts.people();
        super.tick();
    }

    @Override
    int titleY() {
        return titleY;
    }

    @Override
    void build(int left) {
        String name = title.getString();
        int x = width / 2 - W / 2;
        int rows = 2 + (offerHost() ? 1 : 0) + (world.canGiveCommands() ? 1 : 0);
        int y = Math.max(28, height / 2 - rows * ROW / 2 - (offerHost() ? 12 : 0));
        titleY = y - 16;
        if (offerHost()) {
            // ON only once they accepted: until then the invite waits for them, and OFF takes it back.
            Hosts.CanHost now = Hosts.canHost(person.id());
            String state = Words.get(now == Hosts.CanHost.ON ? "on" : now == Hosts.CanHost.ASKED ? "player.asked" : "off");
            button(x, y, W, fit(Words.get("player.host", name, state), W - 10), () -> {
                problem = "";
                Hosts.letHost(person.id(), now == Hosts.CanHost.OFF, said -> problem = said);
            });
            y += ROW;
            y = lines(y, Words.get("player.host.line", name), Ui.GREY, W) + 6;
        }
        if (world.canGiveCommands()) {
            boolean on = commands();
            button(x, y, W, Words.get("friends.commands", Words.get(on ? "on" : "off")), Words.get("friends.commands.hint"),
                    () -> world.allowCommands(person.id(), !on));
            y += ROW;
        }
        int half = W / 2 - 4;
        button(x, y, half, Words.get("friends.remove"), () -> {
            world.remove(person);
            onClose();
        });
        button(x + W - half, y, half, Words.get("friends.block"), () -> {
            world.block(person);
            onClose();
        });
        y += ROW;
        if (!problem.isEmpty()) y = lines(y, problem, Ui.AMBER, W) + 2;
        button(x, y + 4, W, Words.get("friends.done"), this::onClose);
    }
}
