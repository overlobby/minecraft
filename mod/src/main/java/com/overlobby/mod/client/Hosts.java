package com.overlobby.mod.client;

import com.overlobby.core.Worlds;
import com.overlobby.core.Worlds.Member;
import com.overlobby.core.Worlds.People;
import com.overlobby.core.Worlds.Role;
import com.overlobby.core.Worlds.Unavailable;
import com.overlobby.core.Worlds.World;
import com.overlobby.mod.Local;
import com.overlobby.mod.WorldPlayers;
import com.overlobby.mod.WorldSide;
import com.overlobby.shared.BrowserLink;
import com.overlobby.shared.Friends;
import com.overlobby.shared.Person;
import com.overlobby.shared.WorldChannel;
import com.overlobby.shared.Words;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;

/**
 * Who can host a shared world: its people as last read, the owner letting a player host it, invites that
 * come from the server this game plays on, and signing in, which taking one needs. On the game's thread.
 */
final class Hosts {
    /** How often the people of the hosted world are read again while a page shows them. */
    private static final long PEOPLE_EVERY_MS = 10_000;
    /** In {@link #asked} while the invite is made. */
    private static final String INVITING = "";

    /** The people of the hosted world, as last read; null until then. */
    private static volatile People people;
    private static String peopleOf = "";
    private static long peopleAt;
    /** Players the owner asked to host, by the invite sent to them, until they are among who can host. */
    private static final Map<UUID, String> asked = new ConcurrentHashMap<>();
    /** The world {@link #asked} is about: another one's are forgotten. */
    private static volatile String askedOf = "";
    /** The invites in {@link #asked} that were sent, to send again to who comes back without having taken one. */
    private static final Map<UUID, Sent> sent = new HashMap<>();
    /**
     * How long somebody is back before they are asked again: their game has shown the world by then, and its
     * mod takes a second question 10 seconds after the first (PROTOCOL 15).
     */
    private static final long BACK_MS = 12_000;
    /** An invite the person accepted while not signed in: taken once they are, unless they leave first. */
    private static WorldChannel.Message accepted;
    /** The sign-in for an accepted invite was asked for: once. */
    private static boolean signInAsked;
    /** "Not now" to an invite: no other is shown until this game joins another server. */
    private static boolean refusedHere;
    private static long lastInviteMs;
    /** How long another press of "Sign in" does nothing: the browser takes a moment to show. */
    private static final long SIGN_IN_AGAIN_MS = 3_000;
    private static long signInAt;
    /** The page with the sign-in link to copy, while it may show. */
    private static AskPage signInPage;

    /** An invite as it was sent. */
    private static final class Sent {
        final String world;
        final String invite;
        final byte[] message;
        /** They left since it was sent. */
        boolean left;
        /** When they were first seen back; 0: not yet. */
        long backAt;

        Sent(String world, String invite, byte[] message) {
            this.world = world;
            this.invite = invite;
            this.message = message;
        }
    }

    private Hosts() {}

    /**
     * On every tick of the game: a player who left without taking their invite, by closing the question or
     * missing it, is asked once more each time they come back, while the invite is still open.
     */
    static void askAgain() {
        if (sent.isEmpty()) return;
        sent.entrySet().removeIf(e -> !e.getValue().invite.equals(asked.get(e.getKey())));
        World w = SharedScreens.hosted();
        long now = System.currentTimeMillis();
        sent.forEach((player, s) -> {
            if (w == null || !w.id().equals(s.world) || !WorldPlayers.hasMod(player)) {
                s.left = true;
                s.backAt = 0;
            } else if (s.left && s.backAt == 0) {
                s.backAt = now;
            } else if (s.left && now - s.backAt >= BACK_MS) {
                s.left = false;
                s.backAt = 0;
                sendAgain(player, s);
            }
        });
    }

    /** They may have taken it since, on the website too: the API says whether it is still open. */
    private static void sendAgain(UUID player, Sent s) {
        Local.worlds().people(s.world, a -> Ui.game().execute(() -> {
            if (!s.invite.equals(asked.get(player)) || !a.ok() || a.value() == null) return;
            if (a.value().invites().stream().anyMatch(i -> i.id().equals(s.invite))) WorldPlayers.send(player, s.message);
            else asked.remove(player, s.invite);
        }));
    }

    /** The people of the hosted world, read again now and then while a page asks; null until read once. */
    static People people() {
        World w = SharedScreens.hosted();
        if (w == null) return null;
        long now = System.currentTimeMillis();
        if (!w.id().equals(peopleOf) || now - peopleAt > PEOPLE_EVERY_MS) {
            if (!w.id().equals(peopleOf)) people = null;
            peopleOf = w.id();
            peopleAt = now;
            String id = w.id();
            Local.worlds().people(id, a -> Ui.game().execute(() -> {
                if (!id.equals(peopleOf) || !a.ok() || a.value() == null) return;
                people = a.value();
                if (id.equals(askedOf)) for (Member m : a.value().members()) asked.keySet().removeAll(m.minecraft());
            }));
        }
        return people;
    }

    /** Reads the people again at once, after a change. */
    static void peopleChanged() {
        peopleAt = 0;
    }

    /** As last read, null for any world but the one hosted now. */
    private static People known() {
        World w = SharedScreens.hosted();
        return w != null && w.id().equals(peopleOf) ? people : null;
    }

    /** The member whose Minecraft account this is, or null. */
    static Member memberOf(UUID player) {
        People p = known();
        if (p == null) return null;
        for (Member m : p.members()) if (player != null && m.minecraft().contains(player)) return m;
        return null;
    }

    /** The person at this computer owns the world it hosts, so only they share it. */
    static boolean owns() {
        World w = SharedScreens.hosted();
        return w != null && w.role() == Role.OWNER && w.shared();
    }

    /** The member with this id, or null. */
    static Member member(String id) {
        People p = known();
        if (p == null) return null;
        for (Member m : p.members()) if (m.member().equals(id)) return m;
        return null;
    }

    /** Who can only join the world open here, and who can open it; {@code p} null: not shared, or not read yet. */
    static Friends friends(WorldSide world, People p) {
        Person host = new Person(SharedScreens.me(), Ui.game().getUser().getName());
        List<Person> playing = world.guests().stream().map(WorldSide.Guest::person).toList();
        return p == null ? Friends.of(host, playing, List.of(), "", List.of())
                : Friends.of(host, playing, p.members(), p.me(), SharedScreens.status().inWorld());
    }

    /** The owner takes it back from somebody: they can't open the world any more. */
    static void remove(Member m, Consumer<String> problem) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        asked.keySet().removeAll(m.minecraft());
        Local.worlds().remove(w.id(), m.member(), a -> Ui.game().execute(() -> {
            peopleChanged();
            problem.accept(a.ok() ? "" : Words.get("failed"));
        }));
    }

    /** A member's name: the player's own while they are in the world, else their account's. */
    static String nameOf(Member m) {
        for (WorldPlayers.InGame p : WorldPlayers.inGame()) {
            if (m.minecraft().contains(p.id())) return Words.clean(p.name(), 32);
        }
        return Words.clean(m.name(), 32);
    }

    /** Whether the owner may let this player host from the Friends screen: their mod can be told. */
    static boolean mayLetHost(UUID player) {
        return owns() && WorldPlayers.hasMod(player);
    }

    /** Whether a player can host the hosted world: OFF, asked and not accepted yet, or ON. */
    enum CanHost { OFF, ASKED, ON }

    static CanHost canHost(UUID player) {
        if (memberOf(player) != null) return CanHost.ON;
        World w = SharedScreens.hosted();
        return player != null && w != null && w.id().equals(askedOf) && asked.containsKey(player) ? CanHost.ASKED : CanHost.OFF;
    }

    /**
     * The owner lets a player in the world host it: an invite of their own, sent to their mod, which asks
     * them. Off again before they accepted, the invite is cancelled; after, they are removed.
     */
    static void letHost(UUID player, boolean on, Consumer<String> problem) {
        World w = SharedScreens.hosted();
        if (w == null) return;
        String world = w.id();
        if (!world.equals(askedOf)) {
            asked.clear();
            sent.clear();
            askedOf = world;
        }
        Worlds worlds = Local.worlds();
        if (!on) {
            String invite = asked.remove(player);
            Member m = memberOf(player);
            if (m != null) {
                remove(m, problem);
            } else if (invite != null && !invite.equals(INVITING)) {
                worlds.cancelInvite(w.id(), invite, a -> Ui.game().execute(() -> problem.accept(a.ok() ? "" : Words.get("failed"))));
            }
            // One still on its way is not sent to them.
            return;
        }
        // Asked at once: a second click turns it off rather than making a second invite.
        if (asked.containsKey(player)) return;
        asked.put(player, INVITING);
        String owner = Words.clean(Ui.game().getUser().getName(), 64);
        worlds.invite(w.id(), player, a -> Ui.game().execute(() -> {
            boolean wanted = world.equals(askedOf) && INVITING.equals(asked.get(player));
            // Taken back before it was sent to them.
            if (!wanted) return;
            if (!a.ok() || a.value() == null) {
                asked.remove(player);
                problem.accept(notMade(a));
                return;
            }
            String link = a.value().url().toString();
            String code = link.substring(link.lastIndexOf('#') + 1);
            asked.put(player, a.value().id());
            byte[] message = WorldChannel.invite(owner, w.name(), code);
            sent.put(player, new Sent(w.id(), a.value().id(), message));
            WorldPlayers.send(player, message);
            problem.accept("");
        }));
    }

    /** Why no invite was made. */
    static String notMade(Worlds.Answer<?> a) {
        return Words.get(a.code().equals("limit_reached") ? "invite.failed.full" : "failed");
    }

    /** INVITE from the server this game plays on: the owner would let this person host the world. Asked first. */
    static void invited(WorldChannel.Message m) {
        long now = System.currentTimeMillis();
        // Any server may send it: one question at a time, and none after "Not now" on this server.
        if (refusedHere || Ui.shown() instanceof InviteAskPage || now - lastInviteMs < 10_000) return;
        lastInviteMs = now;
        // Nothing goes online for a question: the core is made once the person accepts.
        Ui.show(new InviteAskPage(m, Ui.shown()));
    }

    /** "Accept": taken now, or once this game is signed in, if it is still on this server then. */
    static void acceptInvite(WorldChannel.Message m) {
        SharedScreens.watch();
        accepted = m;
        signInAsked = false;
        takeAccepted();
    }

    /**
     * The accepted invite, taken as soon as it can be. Taking it needs the account only, not this version
     * of the game: without one, the person signs in first. On every tick of the game.
     */
    static void takeAccepted() {
        WorldChannel.Message m = accepted;
        if (m == null) return;
        Worlds.Availability a = Local.worldsIfMade().availability();
        if (a.why() == Unavailable.STARTING) return;
        if (a.available() || a.why() != Unavailable.NOT_SIGNED_IN && Local.signedIn()) {
            accepted = null;
            accept(m, a);
        } else if (!signInAsked) {
            signInAsked = true;
            signIn();
        }
    }

    /** "Not now": nothing is taken, and this server asks no more. */
    static void refuseInvite() {
        accepted = null;
        refusedHere = true;
    }

    /** This game joined a server, or left one: an invite of the last one is not taken any more. */
    static void serverChanged() {
        accepted = null;
        refusedHere = false;
    }

    private static void accept(WorldChannel.Message m, Worlds.Availability a) {
        Local.worlds().accept(m.code(), r -> Ui.game().execute(() -> {
            if (!r.ok() || r.value() == null) {
                String why = switch (r.code()) {
                    case "invite_used" -> "invite.failed.used";
                    case "invite_expired" -> "invite.failed.expired";
                    // The invite is to a world this account already hosts, its own or another's.
                    case "conflict" -> "invite.failed.own";
                    case "limit_reached" -> "invite.failed.full";
                    default -> "invite.failed.line";
                };
                Ui.toast(new NoteToast(Words.get("invite.failed"), Words.get(why)));
                return;
            }
            Local.worlds().refresh(SharedScreens.me());
            // Taken, but this game can't host it: why, in the place of where to find it.
            String line = a.available() ? Words.get("invite.toast.line") : SharedScreens.why(a);
            Ui.toast(new NoteToast(Words.get("invite.toast", Words.clean(r.value().name(), 64)), line));
        }));
    }

    /** Opens the sign-in in the browser; without one, a page with the link to copy. */
    static void signIn() {
        signIn(false);
    }

    /** @param thenDiscord the website goes on to posting this game in Discord */
    static void signIn(boolean thenDiscord) {
        long now = System.currentTimeMillis();
        if (Math.abs(now - signInAt) < SIGN_IN_AGAIN_MS) return;
        signInAt = now;
        Screen back = Ui.shown();
        Local.sharing().signIn(link -> BrowserLink.open(link, page -> Ui.game().execute(() -> Ui.browse(page)),
                // No browser came: the link to copy, as the Friends screen offers it.
                () -> Ui.game().execute(() -> {
                    // Signed in some other way meanwhile: no page over what the person does now.
                    if (Local.signedIn() && !signedOut()) return;
                    signInPage = new AskPage(Words.get("friends.no_browser"), Words.get("friends.no_browser.line"),
                            Words.get("friends.copy_link"), () -> {
                                Ui.copy(link.toString());
                                Ui.show(back);
                            }, back);
                    Ui.show(signInPage);
                })), () -> Ui.game().execute(Hosts::signInFailed), thenDiscord);
    }

    /** No link came to sign in with: said where they pressed, and they may press again at once. */
    private static void signInFailed() {
        signInAt = 0;
        if (Local.signedIn() && !signedOut()) return;
        String failed = Words.get("failed");
        if (Ui.shown() instanceof FriendsPage page) page.say(failed);
        else Ui.toast(new NoteToast(Words.get("sign_in"), failed));
    }

    /** This computer has just signed in. */
    static void signedIn() {
        // The link to copy has done its work: back to what was under it.
        Screen now = Ui.shown();
        if (now != null && now == signInPage) {
            now = signInPage.back();
            if (!(now instanceof SelectWorldScreen)) Ui.show(now);
        }
        // The list's "Sign in" goes.
        if (now instanceof SelectWorldScreen) Ui.show(Ui.worldList());
        signInPage = null;
    }

    /** Whether this computer is known to be signed out, in a game that could share worlds: others are asked with {@link Local#signedIn}. */
    static boolean signedOut() {
        Worlds made = Local.worldsIfMade();
        return made != Worlds.NONE ? made.availability().why() == Unavailable.NOT_SIGNED_IN
                : !Local.signedIn() && !Local.neverAsked();
    }
}
