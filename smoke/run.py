#!/usr/bin/env python3
"""Plays the mod in the real game, with a core that has no network.

    smoke/run.sh client 26.4 fabric 0.20.1 [--shots FOLDER] [--mod JAR ...]
    smoke/run.sh bug 26.4 fabric 0.20.1 [--shots FOLDER]
    smoke/run.sh own 26.4 fabric 0.20.1      (also ownlost, ownrace)
    smoke/run.sh voice 26.4 fabric 0.20.1 --mod VOICECHAT.jar
    smoke/run.sh server 26.4 fabric 0.20.1
    smoke/run.sh server 26.4 paper latest
    smoke/run.sh words 26.4 fabric 0.20.1 [--shots FOLDER]
    smoke/run.sh worlds 26.4 fabric 0.20.1 [--shots FOLDER]
    smoke/run.sh again 26.4 fabric 0.20.1
    smoke/run.sh minimap 26.4 neoforge 26.4.0.34-beta --mod JOURNEYMAP.jar --mod FERRITECORE.jar
    smoke/run.sh cleanup 26.4 fabric 0.20.1
    smoke/run.sh lacks 26.4 neoforge 26.4.0.34-beta --mod XAEROMINIMAP.jar
    smoke/run.sh mapless 26.4 fabric 0.20.1 --mod XAEROMINIMAP.jar --mod FABRIC_API.jar [--mod FARMERSDELIGHT.jar]
    smoke/run.sh waypoints 26.4 fabric 0.20.1 --mod XAEROMINIMAP.jar --mod FABRIC_API.jar [--shots FOLDER]

client: one player opens a world; a second one, without any mod, joins, waits, is let in, removed and
blocked. bug: every place that offers a bug report, and the form. own: the host goes on playing from another computer, and back;
ownlost: that one vanishes; ownrace: both want the world at once. voice: the same with the voice chat mod. server: a dedicated server starts and answers its
command. words: the Friends screen in every language, the invite, Discord, and what a friend with another language reads
in the server list and as they are put out. worlds: every screen of co-hosting, against sample worlds, with a second player who has the
mod and a third who is new to it (fresh: only that one). again: a world a friend joined goes online by itself, also after
the game was closed, until the host goes offline; and from 26.2 on, who hosts is said as the game starts, and a world
somebody else just opened is joined. minimap: a player-side mod only the host has is not asked for, and another mod is. lacks: a world played with a
player-side mod is opened without it, and a friend who has it joins. mapless (from 1.21 on): a friend without the
host's minimap joins, though it adds effects to the game, and is never sent one of those; with Farmer's Delight on both
sides, its effects are the same for both, and who lacks it is refused. waypoints: a friend's
waypoints in Xaero's Minimap follow a shared world that they join, host and join again, and no other world's change; two
others have no minimap. cleanup: land the host only passed by is taken out of the open world, what they left stays,
and the game makes the land again. Needs Docker, the JDKs in ~/.jdks, and the jars of :mod:<target>:build and
:mod:<target>:smokeJars.
"""

import argparse
import json
import pathlib
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time

import land
from accounts import Accounts, account_id
from game import Box, CACHE, client_command, server_command

HERE = pathlib.Path(__file__).resolve().parent
# The id FakeWorlds gives the world Anna shares.
OURS_ID = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
TEXTS = HERE.parent / "shared/src/main/resources/com/overlobby/shared"


def text(key, language="en_us"):
    """One of the mod's texts, as the game shows it."""
    for line in (TEXTS / f"{language}.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith(key + "="):
            return line[len(key) + 1:]
    raise KeyError(key)


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Failed(Exception):
    pass


def wait(what, test, seconds=60, every=0.5):
    end = time.time() + seconds
    last = None
    while time.time() < end:
        last = test()
        if last:
            return last
        time.sleep(every)
    raise Failed(f"{what}: not within {seconds} s")


def ok(text):
    print(f"  ok    {text}", flush=True)


def varint(n):
    out = b""
    while True:
        out += bytes([n & 0x7F | (0x80 if n > 0x7F else 0)])
        n >>= 7
        if not n:
            return out


def handshake(port, protocol, then):
    host = b"localhost"
    hello = b"\0" + varint(protocol) + varint(len(host)) + host + struct.pack(">H", port) + varint(then)
    return varint(len(hello)) + hello


def begin_login(port, protocol):
    """Comes as a player, and leaves before saying a name."""
    with socket.create_connection(("127.0.0.1", port), 5) as s:
        s.sendall(handshake(port, protocol, 2))
        time.sleep(1)


def status(port):
    """The server list answer, as text."""
    def read_varint(f):
        n = shift = 0
        while True:
            b = f.read(1)[0]
            n |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                return n

    with socket.create_connection(("127.0.0.1", port), 5) as s:
        s.sendall(handshake(port, 765, 1) + b"\x01\x00")
        f = s.makefile("rb")
        read_varint(f)
        read_varint(f)
        return f.read(read_varint(f)).decode()


class Player:
    def __init__(self, test, name, loader, display, extra=(), remote=False, mods=(), props=None, computer=None, account=None,
                 language="en_us", servers=""):
        self.test, self.name, self.display = test, name, display
        self.folder = test.work / (computer or name)
        (self.folder / "mods").mkdir(parents=True, exist_ok=True)
        (self.folder / "options.txt").write_text(
            f"lang:{language}\n"
            "onboardAccessibility:false\nskipMultiplayerWarning:true\njoinedFirstServer:true\n"
            "tutorialStep:none\nrenderDistance:2\nsimulationDistance:5\nmaxFps:20\nguiScale:2\npauseOnLostFocus:false\n"
            "soundCategory_master:0.0\nnarrator:0\n")
        if servers:
            # As the game writes its list: one entry, without compression.
            put = lambda s: struct.pack(">H", len(s)) + s.encode()
            entry = b"\x08" + put("name") + put("A friend") + b"\x08" + put("ip") + put(servers) + b"\0"
            (self.folder / "servers.dat").write_bytes(b"\x0a\0\0\x09" + put("servers") + b"\x0a" + struct.pack(">i", 1) + entry + b"\0")
        # The loader's own first window needs better graphics than a container has.
        (self.folder / "config").mkdir(exist_ok=True)
        (self.folder / "config/fml.toml").write_text("earlyWindowControl = false\n")
        # 26.x draws with Vulkan, and only in software when told to.
        properties = test.accounts.properties() | {"renderpearl.vulkan.allowcpudevice": "1"} | (props or {})
        if remote:
            self.port = free_port()
            properties |= {"overlobby.smoke.port": self.port}
            mods = test.jars
        for jar in mods:
            shutil.copy(jar, self.folder / "mods")
        command = client_command(test.mc, loader, test.loader_version, self.folder, name, account_id(account or name),
                                 properties, list(extra))
        self.log = test.work / f"{computer or name}.log"
        test.box.screen(display)
        time.sleep(1)
        self.process = test.box.start(command, self.folder, self.log, display)

    def ask(self, line):
        with socket.create_connection(("127.0.0.1", self.port), 5) as s:
            s.settimeout(70)
            s.sendall(line.encode() + b"\n")
            return s.makefile(encoding="utf-8").readline().strip()

    def try_ask(self, line):
        if self.process.poll() is not None:
            raise Failed(f"{self.name}'s game ended, see {self.log}")
        try:
            return self.ask(line)
        except OSError:
            return ""

    def click(self, text, seconds=20):
        wait(f"button {text!r}: {self.try_ask('screen')}", lambda: self.try_ask("click " + text) == "ok", seconds)

    def on_screen(self, text, seconds=60):
        return wait(f"{text!r} on screen: {self.try_ask('screen')}",
                    lambda: text in (seen := self.try_ask("screen")) and seen, seconds)

    def shot(self, name):
        if self.test.shots:
            time.sleep(0.7)
            self.test.box.shot(self.display, self.test.shots / f"{self.test.mc}-{self.test.loader}-{name}.png")

    def key(self, key):
        self.test.box.on(self.display, "xdotool", "search", "--onlyvisible", "--name", "Minecraft", "windowfocus", "--sync")
        self.test.box.on(self.display, "xdotool", "key", key)

    def end(self):
        self.process.terminate()
        try:
            self.process.wait(20)
        except subprocess.TimeoutExpired:
            self.process.kill()


class Test:
    def __init__(self, args):
        self.mc, self.loader, self.loader_version = args.mc, args.loader, args.loader_version
        self.shots = pathlib.Path(args.shots).resolve() if args.shots else None
        self.target = args.target or args.mc
        build = HERE.parent / ("plugin" if self.loader == "paper" else f"mod/versions/{self.target}") / "build"
        mods, smoke = self.jar(build / "libs"), self.jar(build / "smoke")
        self.extra = [pathlib.Path(p) for p in args.mod]
        self.jars = mods + smoke + self.extra
        CACHE.mkdir(parents=True, exist_ok=True)
        self.work = pathlib.Path(tempfile.mkdtemp(prefix=f"{self.mc}-{self.loader}-", dir=CACHE))
        self.accounts = Accounts()
        self.box = Box(self.work)
        print(f"{self.mc} {self.loader}: logs in {self.work}", flush=True)

    def jar(self, folder):
        """The one for this loader, or the only one."""
        jars = list(folder.glob("*.jar"))
        jars = [p for p in jars if p.stem.endswith("-" + self.loader)] or jars
        # Those of earlier versions stay in the folder.
        version = re.search(r"^mod\.version=(.+)$", (HERE.parent / "gradle.properties").read_text(), re.M).group(1).strip()
        jars = [p for p in jars if f"-{version}" in p.stem] or jars
        if len(jars) != 1:
            raise Failed(f"expected one jar in {folder}, found {jars}")
        return jars

    def host(self, props=None):
        """A player with the mod, in a new world."""
        host = Player(self, "BramblePie", self.loader, 91, remote=True, props=props)
        wait("the game starts", lambda: host.try_ask("screen"), 240)
        host.on_screen("Singleplayer", 240)
        ok("started")
        return self.new_world(host)

    def new_world(self, host):
        host.click("Singleplayer", 30)
        self.create_world(host)
        # A world with commands, so we see that nobody is given them.
        self.more_commands(host)
        host.click("Create New World", 240)
        wait("the world", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(5)
        hooks = host.ask("hooks")
        ok("hooks: " + hooks)
        return host

    def client(self):
        host = self.host()

        # Online in one press.
        host.ask("back")
        host.ask("pause")
        host.shot("pause-before")
        host.click("Friends")
        host.shot("friends-offline")
        host.click("Settings")
        host.click("Ask to join: OFF")
        host.on_screen("Ask to join: ON")
        host.click("Done")
        # A world that is refused is not opened to the local network either.
        host.ask("accounts false")
        host.click("Go online")
        time.sleep(2)
        if host.ask("published") != "false" or "open " in host.ask("calls"):
            raise Failed("a refused world was opened")
        host.ask("accounts true")
        ok("a refused world stays closed")
        host.click("Go online")
        host.on_screen("Copied")
        host.shot("friends-online")
        host.on_screen("Copy address", 20)
        host.ask("back")
        port = self.port(host)
        ok(f"shared port {port}: {host.ask('calls')}")
        time.sleep(2)
        host.shot("chat-address")
        answer = status(port)
        if "BramblePie" in answer or "New World" in answer or "favicon" in answer:
            raise Failed("the server list answer tells: " + answer)
        ok("server list answer: " + answer)

        # Going offline lets nobody in who was still waiting, and closes the world to the local network.
        friend = Player(self, "mossy_kay", "vanilla", 90, self.join(port))
        wait("someone waits", lambda: self.waiting(host), 240)
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click("Go offline")
        wait("they are told", lambda: not self.waiting(host), 10)
        time.sleep(2)
        if "mossy_kay" in host.ask("players"):
            raise Failed("they came in when the host went offline")
        friend.shot("friend-went-offline")
        ok("going offline lets nobody in")
        friend.end()
        lan = socket.gethostbyname(socket.gethostname())
        if self.at_least(26, 2):
            try:
                socket.create_connection((lan, port), 5).close()
                raise Failed("the world still listens to the local network")
            except OSError:
                pass
        else:
            # The game can't stop listening before 26.2: the door is closed instead.
            friend = Player(self, "mossy_kay", "vanilla", 97, self.join(port, lan))
            self.refused(friend, host, "mossy_kay")
            friend.end()
        ok("offline, the local network stays out")
        host.click("Done")
        host.click("Go online")
        wait("online again", lambda: host.ask("calls").count("| open ") == 2, 10)
        port = self.port(host)

        # Someone without the mod joins and waits.
        friend = Player(self, "mossy_kay", "vanilla", 92, self.join(port))
        wait("someone waits", lambda: self.waiting(host), 240)
        began = time.time()
        host.ask("back")
        time.sleep(1.5)
        host.shot("toast")
        host.ask("pause")
        host.click("Friends")
        host.shot("friends-waiting")
        host.ask("back")
        wait("the wait ends", lambda: not self.waiting(host, peek=True), 60, 0.1)
        held = time.time() - began
        if "mossy_kay" in host.ask("players"):
            raise Failed("they came in without an answer")
        time.sleep(1.5)
        friend.shot("friend-no-answer")
        host.shot("missed-toast")
        host.ask("pause")
        host.click("Friends")
        host.on_screen("Let in")
        host.shot("missed")
        host.click("Let in")
        time.sleep(1)
        if "Let in" in host.ask("screen"):
            raise Failed("they are still listed after being let in")
        host.shot("missed-let-in")
        ok(f"held {held:.1f} s, then told to ask again")
        friend.end()

        other = Player(self, "cara", "vanilla", 98, self.join(port))
        wait("another one waits", lambda: self.waiting(host, name="cara"), 240)
        host.ask("back")
        time.sleep(1.5)
        host.key("y")
        self.enters(host, "they are in after the Y key", name="cara")
        ok("let in by key")
        other.end()
        wait("they left", lambda: "cara" not in host.ask("players"), 60)

        friend = Player(self, "mossy_kay", "vanilla", 93, self.join(port))
        self.enters(host, "let in after the wait, they don't ask again")
        ok("let in after the wait")
        time.sleep(20)
        host.ask("pause")
        host.click("Friends")
        host.on_screen("mossy_kay")
        host.shot("friends-playing")
        host.click("Settings")
        host.click("Location: Automatic")
        host.shot("location")
        host.click("London")
        host.on_screen("> London <")
        host.click("Done")
        host.on_screen("Location: London")
        host.shot("settings")
        host.click("Done")
        for problem in ("NO_INTERNET", "SERVICE_DOWN", "MOD_TOO_OLD", "FULL", "SUSPENDED", "OPEN_ELSEWHERE", "BAD_CLOCK"):
            host.ask("core problem " + problem)
            time.sleep(0.3)
        host.shot("friends-problem")
        host.ask("core newer 1.2.0")
        host.click("Settings")
        host.on_screen("Update available: 1.2.0")
        host.click("Done")
        host.ask("core SIGN_IN")
        time.sleep(0.5)
        host.shot("friends-signin")
        host.ask("core OPEN")
        # The player's name opens what the host can do about them.
        host.click("mossy_kay")
        host.on_screen("Commands: OFF")
        host.shot("player")
        host.click("Commands: OFF")
        host.on_screen("Commands: ON")
        host.click("Kick")
        wait("removed", lambda: "mossy_kay" not in host.ask("players"), 20)
        time.sleep(1)
        friend.shot("friend-removed")
        ok("removed")
        friend.end()

        # Let in before: no question now. Then blocked, and blocked means out.
        friend = Player(self, "mossy_kay", "vanilla", 94, self.join(port))
        self.enters(host, "in without asking")
        host.click("mossy_kay")
        # The kick took their commands away.
        host.on_screen("Commands: OFF")
        host.click("Block")
        wait("blocked", lambda: "mossy_kay" not in host.ask("players"), 20)
        host.click("Settings")
        host.click("Blocked (1)")
        host.shot("blocked")
        host.click("Done")
        host.click("Done")
        friend.end()
        friend = Player(self, "mossy_kay", "vanilla", 95, self.join(port))
        self.refused(friend, host, "mossy_kay")
        friend.shot("friend-blocked")
        ok("blocked stays out")
        friend.end()

        # The game itself would let this one in.
        friend = Player(self, "bad_actor", "vanilla", 96, self.join(port))
        self.refused(friend, host, "bad_actor")
        friend.shot("friend-unconfirmed")
        ok("an unconfirmed account stays out")
        friend.end()

        # Going offline sends out who came over the local network.
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click("Ask to join: ON")
        host.on_screen("Ask to join: OFF")
        host.click("Blocked (1)")
        host.click("Unblock")
        host.click("Done")
        friend = Player(self, "mossy_kay", "vanilla", 98, self.join(port, lan))
        self.enters(host, "in over the local network")
        host.click("Go offline")
        # The second time: going offline while someone waited was the first.
        wait("closed", lambda: host.ask("calls").count("closeGame") == 2, 10)
        wait("they are sent out", lambda: "mossy_kay" not in host.ask("players"), 10)
        ok("going offline sends out the local network")
        friend.end()
        host.click("Done")
        host.on_screen("Go online")
        host.click("Go online")
        wait("shared again from the pause menu", lambda: host.ask("calls").count("| open ") == 3, 10)
        host.ask("back")
        host.ask("pause")
        host.click("Save and Quit")
        # The core lives as long as the game: leaving the world only takes it offline.
        wait("left", lambda: host.ask("calls").count("closeGame") == 3, 30)
        ok("leaving the world takes it offline")
        host.end()

    def bug(self):
        """Every place that offers a bug report, the form, and that a problem with a reason offers none."""
        # The last game crashed in the mod, as it left its files.
        folder = self.work / "BramblePie"
        ours = folder / ".local/share/overlobby/minecraft"
        ours.mkdir(parents=True)
        (ours / "running").write_text(str(folder))
        (folder / "crash-reports").mkdir()
        (folder / "crash-reports/crash-1-client.txt").write_text("java.lang.Error: x\n\tat com.overlobby.mod.Gate.a(Gate.java:1)\n")
        host = Player(self, "BramblePie", self.loader, 91, remote=True)
        wait("the game starts", lambda: host.try_ask("screen"), 240)
        host.on_screen("CrashPage", 240)
        time.sleep(3)
        host.shot("bug-crash")
        host.click("    Report bug")
        host.on_screen("ReportPage")
        host.shot("bug-form-crash")
        host.click("Send")
        host.on_screen("Ask on Discord")
        host.shot("bug-sent")
        if "report Minecraft crashed /  / crash crash-1-client.txt" not in host.ask("calls"):
            raise Failed("the report was: " + host.ask("calls"))
        host.click("Done")
        time.sleep(2)
        if "Singleplayer" not in host.ask("screen"):
            raise Failed("asked twice: " + host.ask("screen"))
        ok("a crash is asked about once, and sent")

        host = self.new_world(host)
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        host.on_screen("Copied")
        port = self.port(host)
        host.shot("bug-friends")
        host.click("Report a bug")
        if "Send (off)" not in host.on_screen("ReportPage"):
            raise Failed("an empty report can be sent: " + host.ask("screen"))
        for language in sorted(p.stem for p in TEXTS.glob("*.properties")):
            host.ask("language " + language)
            host.ask("back")
            host.ask("pause")
            time.sleep(0.5)
            host.click(text("friends.button", language))
            host.shot("bug-friends-" + language)
            host.click(text("report.title", language))
            host.shot("bug-form-" + language)
        host.ask("language en_us")
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Report a bug")
        host.ask("type Ben clicked my invite but his game said “Connection lost”. The second time it worked.")
        host.shot("bug-form")
        host.ask("core report unreachable")
        host.click("Send")
        time.sleep(1.5)
        host.shot("bug-not-sent")
        host.ask("core report rate_limited")
        host.click("Send")
        time.sleep(1.5)
        host.shot("bug-busy")
        host.ask("core report")
        host.click("Send")
        host.on_screen("Ask on Discord")
        if host.ask("calls").count("/ Ben clicked my invite") != 3:
            raise Failed("what was typed did not stay: " + host.ask("calls"))
        host.click("Done")
        host.on_screen("FriendsPage")
        ok("the form keeps what was typed until it is sent")

        # One link is always there, at the bottom.
        links = lambda: host.ask("screen").count("Report a bug")
        host.ask("core problem BAD_CLOCK")
        time.sleep(1)
        if links() != 1:
            raise Failed("a problem with a reason offers a report: " + host.ask("screen"))
        host.ask("core problem NONE")
        wait("Report at a problem without a reason", lambda: links() == 2, 10)
        host.shot("bug-problem")
        host.ask("core OPEN")
        wait("it goes with the problem", lambda: links() == 1, 10)
        ok("only what has no reason offers a report")

        friend = Player(self, "mossy_kay", "vanilla", 92, self.join(port))
        self.enters(host, "a friend is in")
        host.on_screen("mossy_kay")
        host.click("mossy_kay")
        host.on_screen("PlayerPage")
        host.ask("say failed")
        host.on_screen("Report a bug")
        host.shot("bug-player")
        host.click("Report a bug")
        host.click("Send")
        host.click("Done")
        host.on_screen("PlayerPage")
        if "report PlayerPage, " not in host.ask("calls"):
            raise Failed("the report does not say where: " + host.ask("calls"))
        friend.end()
        host.ask("notice ended.failed")
        host.on_screen("Report bug")
        host.shot("bug-notice")
        host.ask("notice ended.not_shared")
        time.sleep(1)
        if "Report bug" in host.ask("screen"):
            raise Failed("a message with a reason offers a report")
        ok("a failed button and a closed world")
        host.end()

    def again(self):
        host = self.host()
        opened = lambda: host.ask("calls").count("| open ")

        def leave():
            host.ask("back")
            host.ask("pause")
            self.save_and_quit(host)

        def stays_offline(why):
            self.open_first(host)
            time.sleep(8)
            if opened() != before or host.ask("published") != "false":
                raise Failed(f"the world went online by itself: {why}")
            ok(f"stays offline: {why}")

        # Online, but nobody came.
        self.online(host)
        time.sleep(2)
        leave()
        before = opened()
        stays_offline("nobody has joined it")

        # A friend joins: from now on it goes online by itself.
        port = self.online(host)
        friend = Player(self, "mossy_kay", "vanilla", 92, self.join(port))
        self.enters(host, "a friend is in")
        time.sleep(2)
        friend.end()
        wait("they left", lambda: "mossy_kay" not in host.ask("players"), 60)
        leave()
        before = opened()
        self.open_first(host)
        wait("the world goes online by itself", lambda: opened() == before + 1, 20)
        time.sleep(1)
        host.shot("again-online")
        time.sleep(5)
        if opened() != before + 1:
            raise Failed("it went online more than once")
        friend = Player(self, "mossy_kay", "vanilla", 93, self.join(self.port(host)))
        self.enters(host, "the friend is in, and the host pressed nothing")
        ok("a world a friend joined goes online by itself, and they get in")
        friend.end()
        leave()

        # Another world is another matter.
        host.click("Singleplayer")
        host.on_screen("Create New World")
        host.click("Create New World")
        time.sleep(1)
        before = opened()
        host.click("Create New World", 240)
        wait("the second world", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(8)
        if opened() != before or host.ask("published") != "false":
            raise Failed("a new world went online by itself")
        ok("a new world stays offline")
        leave()
        host.end()

        # The game was closed. The first world is remembered; the one played last is not, and is taken away.
        saves = self.work / "BramblePie/saves"
        last = max((p for p in saves.iterdir() if (p / "level.dat").exists()), key=lambda p: (p / "level.dat").stat().st_mtime)
        shutil.rmtree(last)
        host = Player(self, "BramblePie", self.loader, 94, remote=True)
        self.open_first(host)
        wait("online after the game was closed", lambda: "open " in host.ask("calls"), 20)
        ok("also after the game was closed")

        # Until the host goes offline.
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click("Go offline")
        wait("offline", lambda: "closeGame" in host.ask("calls"), 10)
        time.sleep(5)
        if host.ask("calls").count("open ") != 1:
            raise Failed("it went online again in the same world")
        leave()
        before = opened()
        stays_offline("the host went offline")
        if not self.at_least(26, 2):
            host.end()
            return

        # Somebody hosts a world this friend can host: said once, as the game starts.
        port = self.online(host)
        ben = self.member("Ben", 95, {})
        ben.on_screen("Singleplayer", 240)
        time.sleep(12)
        if ben.ask("toasts"):
            raise Failed("a note though nobody hosts: " + ben.ask("toasts"))
        ok("no note while nobody hosts")

        # The list says nobody is on, and somebody opens it before this friend does.
        ben.ask(f"worlds address 127.0.0.1:{port}")
        time.sleep(2)
        ben.click("Singleplayer")
        wait("the world in the list", lambda: ben.try_ask("select") == "ok", 60)
        # Hosted with a mod that he lacks: he is told before his game connects.
        came = lambda: host.log.read_text(errors="replace").count("Ben[")
        before = came()
        ben.ask("worlds hostedby BramblePie")
        time.sleep(1)
        ben.ask("select")
        ben.click("Join Selected World")
        ben.on_screen("MissingModsPage", 20)
        if "Create" not in ben.ask("lines"):
            raise Failed("the page names: " + ben.ask("lines"))
        ben.shot("again-missing-mods")
        if came() != before:
            raise Failed("he joined before he was told")
        ok("a missing mod is named before joining")
        ben.click("Cancel")
        # With the same mods he is in at once.
        ben.ask("worlds samemods true")
        wait("the world in the list again", lambda: ben.try_ask("select") == "ok", 30)
        ben.click("Join Selected World")
        self.enters(host, "joins from the list with the same mods", name="Ben")
        time.sleep(8)
        self.leaves(ben)
        ben.ask("worlds hostedby ")
        time.sleep(1)
        ben.click("Singleplayer")
        wait("the world in the list, nobody on", lambda: ben.try_ask("select") == "ok", 60)
        ben.click("Play Selected")
        # Only then can anyone have been faster.
        wait("the world asked for", lambda: "[fake worlds] host " in ben.log.read_text(errors="replace"), 30)
        ben.on_screen("HostingPage", 30)
        ben.ask("worlds faster BramblePie")
        ben.on_screen("MovingPage", 10)
        ben.shot("again-faster")
        self.enters(host, "joins whoever was faster", name="Ben")
        time.sleep(5)
        if "world true" not in ben.ask("screen"):
            raise Failed("not in the world: " + ben.ask("screen"))
        ok("a world somebody else just opened is joined")
        ben.end()

        anna = self.member("Anna", 96, {}, friend=False)
        said = wait("the note", lambda: anna.try_ask("toasts"), 240, 0.2)
        if anna.ask("loading") != "false":
            raise Failed("the note shows over the loading screen")
        if "Ben is hosting" not in said or "Ben's island" not in said.replace("’", "'") or "|" in said:
            raise Failed("the note says: " + said)
        anna.shot("again-note")
        wait("it goes away", lambda: not anna.try_ask("toasts"), 60)
        time.sleep(5)
        if anna.ask("toasts"):
            raise Failed("the note came back")
        ok("who hosts is said once: " + said)
        anna.end()
        host.end()

    def member(self, name, display, props, friend=True):
        """Someone signed in with the mod, as the last time their game ran."""
        known = self.work / name / ".local/share/overlobby/minecraft/worlds"
        known.mkdir(parents=True, exist_ok=True)
        (known / "account").write_text("")
        props = props | {"overlobby.smoke.account": "acct"} | ({"overlobby.smoke.friend": "true"} if friend else {})
        return Player(self, name, self.loader, display, remote=True, props=props)

    def minimap(self):
        """The host has all of --mod, Ben none: the first is player-side, the second is asked for."""
        host = self.host({"overlobby.smoke.account": "acct"})
        port = self.online(host)
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click("Add a co-host")
        self.turn_on(host)
        print("  open: " + host.ask("worlds open"), flush=True)
        wait("hosted", lambda: "HOSTING" in host.ask("worlds status"), 60)
        others, self.jars = self.jars, [p for p in self.jars if p not in self.extra]
        ben = self.member("Ben", 92, {})
        self.jars = others
        ben.on_screen("Singleplayer", 240)
        time.sleep(15)
        ben.ask(f"worlds address 127.0.0.1:{port}")
        time.sleep(1)
        ben.ask(f"connect 127.0.0.1:{port}")
        wait("the loader lets in who lacks them", lambda: "Ben" in host.ask("players"), 60)
        time.sleep(8)
        ok("the loader lets in who lacks them")
        ident = account_id("Ben")
        both = wait("the mods are counted", lambda: (a := host.ask("worlds sendmods " + ident + " ferritecore")).startswith("ok") and a, 30)
        if len(both.strip("ok []").split(", ")) < 2 or "ferritecore" in both:
            raise Failed("not the list this test is about: " + both)
        time.sleep(6)
        if "world true" not in ben.ask("screen") or "Ben" not in host.ask("players"):
            raise Failed("put out for a minimap: " + ben.ask("screen"))
        ok("a minimap only the host has is not asked for: " + both)
        print("  all: " + host.ask("worlds sendmods " + ident), flush=True)
        # The game drops what waits for its thread as it leaves a world, a question of ours too.
        time.sleep(5)
        ben.on_screen("MissingModsPage", 20)
        lines = ben.ask("lines")
        if lines.count("Mod[id=") != 1 or "FerriteCore" not in lines.replace(" ", ""):
            raise Failed("the page names: " + lines)
        ben.shot("minimap-other-mod")
        ok("another mod is, and only that: " + lines)
        ben.end()
        host.end()

    def lacks(self):
        """A world played with the player-side mod of --mod goes on where that mod isn't, and who has it joins there."""
        host = self.host()
        if self.extra[0].name not in [p.name for p in (self.work / "BramblePie/mods").iterdir()]:
            raise Failed("the mod is not there")
        host.ask("pause")
        self.save_and_quit(host)
        host.end()
        for jar in self.extra:
            (self.work / "BramblePie/mods" / jar.name).unlink()
        every, self.jars = self.jars, [p for p in self.jars if p not in self.extra]
        host = Player(self, "BramblePie", self.loader, 93, remote=True)
        self.jars = every
        self.open_first(host)
        ok("the world opens without it")
        port = self.online(host)
        ben = self.member("Ben", 94, {})
        ben.on_screen("Singleplayer", 240)
        time.sleep(15)
        ben.ask(f"worlds address 127.0.0.1:{port}")
        time.sleep(1)
        ben.ask(f"connect 127.0.0.1:{port}")
        wait("who has it joins", lambda: "Ben" in host.ask("players"), 60)
        wait("the mods are counted", lambda: host.ask("worlds sendmods " + account_id("Ben")).startswith("ok"), 30)
        time.sleep(8)
        if "world true" not in ben.ask("screen") or "Ben" not in host.ask("players"):
            raise Failed("put out: " + ben.ask("screen"))
        ok("who has it joins, and stays")
        ben.end()
        host.end()

    def mapless(self):
        """The host has all of --mod, Ben all but the first, which is Xaero's Minimap; Cleo lacks Farmer's Delight too, if it is there."""
        host = self.host()
        port = self.online(host)
        every, self.jars = self.jars, [p for p in self.jars if p != self.extra[0]]
        ben = self.member("Ben", 92, {})
        self.jars = every
        self.tries(ben, port)
        wait("who lacks the minimap joins", lambda: "Ben" in host.ask("players"), 60)
        time.sleep(20)
        self.plays(ben, host, "without the minimap")
        for entries in ("fabricEntries", "neoForgeEntries"):
            if (entries + "=true" in host.ask("hooks")) != entries.lower().startswith(self.loader):
                raise Failed("the hook is not as it should be: " + entries)

        # The friend's game doesn't know the minimap's effects, and one would end their connection.
        for command in ("give Ben xaerominimap:no_minimap 60", "clear Ben xaerominimap:no_minimap",
                        "give Ben xaerominimap:no_minimap 600"):
            host.ask("console effect " + command)
            time.sleep(1)
        # A fall there would take the effect from them.
        host.ask("console gamemode creative Ben")
        host.ask("console execute in minecraft:the_nether run tp Ben 0 100 0")
        time.sleep(5)
        self.plays(ben, host, "with an effect of the minimap")
        self.leaves(ben)
        self.tries(ben, port)
        wait("they join again", lambda: "Ben" in host.ask("players"), 60)
        time.sleep(5)
        self.plays(ben, host, "again, still with that effect")
        host.ask("console effect clear @a")

        farmers = [p for p in self.extra if "farmersdelight" in p.name.lower()]
        effects = ["minecraft:speed", "minecraft:infested"] + (["farmersdelight:nourishment", "farmersdelight:comfort"] if farmers else [])
        for effect in effects:
            host.ask(f"console effect give @a {effect} 60")
        time.sleep(3)
        theirs = [sorted(p.ask("sees").split(" | ")[0].split()[1:]) for p in (host, ben)]
        if theirs[0] != theirs[1] or sorted(e.split("=")[0] for e in theirs[0]) != sorted(effects):
            raise Failed(f"not the same effects: {theirs}")
        ok("the other effects are the same for both: " + " ".join(theirs[1]))
        ben.end()

        if farmers:
            self.jars = [p for p in self.jars if p not in (self.extra[0], *farmers)]
            cleo = self.member("Cleo", 93, {})
            self.jars = every
            self.tries(cleo, port)
            cleo.on_screen("MissingModsPage", 60)
            if "Cleo" in host.ask("players"):
                raise Failed("Cleo came in")
            named = cleo.ask("lines")
            if "id=farmersdelight" not in named or "id=xaerominimap" in named:
                raise Failed("the page names: " + named)
            ok("who lacks Farmer's Delight is refused, and shown it: " + named)
            self.gets(cleo)
            cleo.end()
        host.end()

    def gets(self, player):
        """The page of missing mods, to its end: the fake finds the first on Modrinth, and any others are dropped on the game."""
        time.sleep(2)
        player.shot("missing-1-named")
        player.click("Get mods")
        time.sleep(1)
        player.shot("missing-2-looked")
        for _ in range(10):
            left = [m for m in re.findall(r"Mod\[id=(\S+), name=.*?sha512=(\w+)\]", player.ask("lines").split(" | ready ")[0])
                    if m[1] not in player.ask("lines").split(" | ready ")[1]]
            if not left:
                break
            player.ask("drop /nowhere/wrong.jar")
            time.sleep(1)
            if "That isn" not in player.ask("lines"):
                raise Failed("a wrong file was taken: " + player.ask("lines"))
            player.shot("missing-3-wrong-file")
            player.ask(f"drop /nowhere/{left[0][0]}.jar")
            time.sleep(1)
        else:
            raise Failed("still missing: " + player.ask("lines"))
        player.shot("missing-4-ready")
        ok("the mods are got one by one")

    def tries(self, player, port):
        """Joins from the title screen, if the host's game lets them."""
        player.on_screen("Singleplayer", 240)
        time.sleep(15)
        player.ask(f"worlds address 127.0.0.1:{port}")
        time.sleep(1)
        player.ask(f"connect 127.0.0.1:{port}")

    def plays(self, player, host, how):
        if "world true" not in player.ask("screen") or player.name not in host.ask("players"):
            raise Failed(f"{player.name} is out, {how}: " + player.ask("screen"))
        ok(f"{player.name} plays {how}")

    def waypoints(self):
        """
        Ben has all of --mod, Anna all but the first, which is the minimap. The world goes from Anna to Ben, back, and to Ben again, as a copy
        of its folder, and what Ben's minimap has and what its files hold are read each time. Before 1.21 no world can be
        shared: there, only that other worlds are left alone.
        """
        every, self.jars = self.jars, [p for p in self.jars if p != self.extra[0]]
        anna = self.host({"overlobby.smoke.account": "acct"})
        anna.hosted_on = self.online(anna)
        shares = self.at_least(1, 21)
        if shares:
            anna.ask("pause")
            anna.click("Friends")
            anna.click("Settings")
            anna.click("Add a co-host")
            self.turn_on(anna)
            self.opens(anna)
        self.jars = every
        ben = self.member("Ben", 92, {})
        ben.on_screen("Singleplayer", 240)
        time.sleep(15)
        saves, maps = ben.folder / "saves", ben.folder / "xaero/minimap"
        record = saves / f".overlobby-waypoints-{OURS_ID}.txt"

        if not shares:
            self.other_server(ben, anna, record)
            self.own_world(ben, record)
            self.no_warning(anna, ben)
            ben.end()
            anna.end()
            return

        # 1. Joined: two pins, and gone at once.
        joined = self.comes(ben, anna)
        self.pins_are(ben, "joined, new", "")
        ben.ask("pins add House 0 12")
        ben.ask("pins add Cave 9 9")
        self.pins_are(ben, "joined, two added", "House Cave")
        self.look_at(ben, "House", "waypoints-1-joined")
        self.leaves(ben)
        self.closes(anna)

        # 2. The same world, opened by Ben.
        ours = self.folder_of_ours(ben)
        shutil.copytree(anna.folder / "saves" / self.folder_of_ours(anna), saves / ours, dirs_exist_ok=True)
        hosted = self.hosts_ours(ben)
        self.pins_are(ben, "hosted, both came along", "House Cave")
        self.look_at(ben, "House", "waypoints-2-hosted")
        ben.ask("pins delete Cave")
        ben.ask("pins add Farm -9 9")
        self.closes(ben)
        ok("left right after one was deleted and one added")

        # 3. Joined again: exactly that.
        self.hosts_ours(anna, pins=False)
        self.comes(ben, anna)
        self.pins_are(ben, "joined again", "House Farm")
        time.sleep(5)
        self.pins_are(ben, "still, 5 s later", "House Farm")
        self.look_at(ben, "Farm", "waypoints-3-joined-again")
        # Leaves before the mod looks again: read after the world is gone.
        ben.ask("pins delete House")
        ben.ask("pins add Dock 9 -9")
        self.leaves(ben)

        # 5. Any other server: nothing of ours is read or written, and it has its own pins only.
        time.sleep(3)
        before = record.read_bytes()
        if b"Dock" not in before or b"House" in before.split(b"seen", 1)[0]:
            raise Failed("the record is not what Ben left: " + before.decode())
        self.other_server(ben, anna, record)

        # 4. Pins from before the mod kept a record: joined first, then hosted first.
        def as_before(there, here):
            record.unlink()
            for file, names in ((joined, there), (hosted, here)):
                lines = [f"waypoint:{n}:{n[0]}:{x}:80:20:3:false:0:gui.xaero_default:false:0:0:false" for n, x in names]
                file.write_text("\n".join(["#", *lines]) + "\n")

        as_before([("House", 5), ("Tower", 25)], [("House", 5), ("Mine", 45)])
        self.comes(ben, anna)
        self.pins_are(ben, "no record, joined first", "House Tower Mine")
        self.leaves(ben)
        self.closes(anna)
        time.sleep(3)
        as_before([("House", 5), ("Lake", 65)], [("House", 5), ("Mill", 85)])
        self.hosts_ours(ben)
        self.pins_are(ben, "no record, hosted first", "House Lake Mill")
        self.closes(ben)

        # The save is deleted, and the minimap's folder with it; then the world is downloaded again.
        aside = self.work / "aside"
        shutil.copytree(saves / ours, aside)
        shutil.rmtree(saves / ours)
        shutil.rmtree(hosted.parent.parent)
        shutil.copytree(aside, saves / ours)
        self.hosts_ours(ben)
        self.pins_are(ben, "the save was deleted and is back", "House Lake Mill")
        self.closes(ben)
        self.hosts_ours(anna, pins=False)
        self.comes(ben, anna)
        self.pins_are(ben, "and joined after that", "House Lake Mill")
        self.leaves(ben)

        # Another shared world has the address for a while.
        self.comes(ben, anna, world="second")
        self.pins_are(ben, "a second world at that address", "")
        ben.ask("pins add Second 0 12")
        self.pins_are(ben, "a second world, one added", "Second")
        self.leaves(ben)
        self.comes(ben, anna)
        self.pins_are(ben, "the first world there again", "House Lake Mill")
        self.leaves(ben)
        self.comes(ben, anna, world="second")
        self.pins_are(ben, "the second world there again", "Second")
        self.leaves(ben)

        # Ours again, but sharing it is off: as any server. On again while Ben plays there: brought then,
        # and a temporary waypoint, which is in no file, stays.
        time.sleep(3)
        before = record.read_bytes()
        ben.ask("worlds address " + f"127.0.0.1:{anna.hosted_on}")
        ben.ask("worlds shared false")
        time.sleep(1)
        ben.ask(f"connect 127.0.0.1:{anna.hosted_on}")
        wait("joined", lambda: "world true" in ben.try_ask("screen"), 120)
        self.map_file(ben)
        ben.ask("pins add Loose 0 15 temporary")
        time.sleep(5)
        self.pins_are(ben, "sharing is off", "Second", temporary="Loose")
        if record.read_bytes() != before:
            raise Failed("a world that is not shared was recorded")
        ben.ask("worlds shared true")
        self.pins_are(ben, "sharing is on again", "House Lake Mill", temporary="Loose")
        self.leaves(ben)

        # 5. A world of Ben's own.
        self.own_world(ben, record)
        ben.end()

        # Cleo has no minimap either, and joins Anna.
        every, self.jars = self.jars, [p for p in self.jars if p != self.extra[0]]
        cleo = self.member("Cleo", 93, {})
        self.jars = every
        cleo.on_screen("Singleplayer", 240)
        time.sleep(15)
        self.comes(cleo, anna, pins=False)
        time.sleep(5)
        if cleo.ask("pins") != "no minimap" or "Cleo" not in anna.ask("players"):
            raise Failed("Cleo is not in without a minimap: " + cleo.ask("pins"))
        self.leaves(cleo)
        time.sleep(3)
        self.no_warning(anna, ben, cleo)
        for player in (anna, cleo):
            if (player.folder / "xaero").exists() or list((player.folder / "saves").glob(".overlobby-waypoints-*")):
                raise Failed("something was written for who has no minimap")
        ok("nothing written without the minimap")
        print("  maps: " + " ; ".join(str(p.relative_to(maps)) for p in sorted(maps.rglob("*.txt"))), flush=True)
        cleo.end()
        anna.end()

    def other_server(self, ben, host, record):
        """Ben joins this host's world at an address that is none of his shared worlds."""
        before = record.exists() and record.read_bytes()
        other = self.comes(ben, host, "localhost", shared=False)
        ben.ask("pins add Alone 0 12")
        time.sleep(3)
        self.pins_are(ben, "a server that is not shared", "Alone")
        self.leaves(ben)
        self.untouched(record, before, other)

    def own_world(self, ben, record):
        """Ben plays a new world that is not shared."""
        time.sleep(3)
        before = record.exists() and record.read_bytes()
        ben.ask("worlds idle")
        ben.click("Singleplayer")
        self.create_world(ben)
        ben.click("Create New World", 240)
        wait("Ben's own world", lambda: "world true" in ben.try_ask("screen"), 240)
        other = self.map_file(ben)
        ben.ask("pins add Alone 0 12")
        time.sleep(3)
        self.pins_are(ben, "a world that is not shared", "Alone")
        ben.ask("pause")
        self.save_and_quit(ben)
        self.untouched(record, before, other)

    def no_warning(self, *players):
        for player in players:
            if "minimap's waypoints" in player.log.read_text(errors="replace"):
                raise Failed(f"a warning of ours in {player.log}")
        ok("nothing logged")

    def opens(self, host):
        """The core lets this game host the shared world."""
        opened = lambda: re.findall(r"\[fake worlds\] opened on ([1-9]\d*)", host.log.read_text(errors="replace"))
        before = len(opened())
        print("  open: " + host.ask("worlds open"), flush=True)
        wait("hosted", lambda: len(opened()) > before and "HOSTING" in host.ask("worlds status"), 120)
        host.hosted_on = opened()[-1]

    def hosts_ours(self, player, pins=True):
        """Opens the shared world from the list, as nobody has it open."""
        player.ask("worlds idle")
        time.sleep(1)
        player.click("Singleplayer")
        wait("a world in the list", lambda: player.try_ask("select") == "ok", 60)
        # The list may have more: only this one is left in it.
        player.ask("type " + self.folder_of_ours(player))
        time.sleep(1)
        wait("our world in the list", lambda: player.try_ask("select") == "ok", 60)
        player.click("Play Selected World", 30)
        player.on_screen("HostingPage")
        self.opens(player)
        wait("in the world", lambda: "world true" in player.try_ask("screen"), 60)
        return self.map_file(player) if pins else None

    def folder_of_ours(self, player):
        """Which of this player's saves is the shared world."""
        known = (player.folder / "saves/.overlobby-shared-worlds.properties").read_text()
        return re.search(rf"^{OURS_ID}=(.+)$", known, re.M).group(1)

    def closes(self, host):
        """Save and quit; the world goes to somebody else."""
        host.ask("back")
        host.ask("pause")
        host.click("Save and quit")
        host.on_screen("LeavingPage")
        host.ask("worlds moved")
        host.on_screen("MovingPage", 120)
        host.click("Cancel")
        host.on_screen("Singleplayer", 60)

    def comes(self, player, host, at="127.0.0.1", shared=True, pins=True, world="address"):
        """Joins the world that this host has open; its list has it at that address, if it is shared."""
        address = f"{at}:{host.hosted_on}"
        player.ask(f"worlds {world} " + (address if shared else "cozy-otter-4821.play.example.com"))
        time.sleep(1)
        player.ask("connect " + address)
        wait("joined", lambda: "world true" in player.try_ask("screen"), 120)
        return self.map_file(player) if pins else None

    def leaves(self, player):
        player.ask("back")
        player.ask("pause")
        player.click("Disconnect")
        wait("left", lambda: "world false" in player.try_ask("screen"), 30)
        if "Singleplayer" not in player.ask("screen"):
            # Left at once, this screen interrupts its search of the local network as that loads its classes, and
            # Forge 1.18.2 can read nothing more from that jar.
            time.sleep(2)
            player.click("Back" if "Back" in player.ask("screen") else "Cancel")
        player.on_screen("Singleplayer", 30)

    def map_file(self, player):
        """The minimap's file for the world on screen."""
        return pathlib.Path(wait(f"the minimap knows the world: {player.ask('pins')}",
                                 lambda: (a := player.ask("pins file")).startswith("/") and a, 60))

    def pins_are(self, player, when, names, temporary=""):
        """In the minimap's memory and in its file; within 10 s, as the mod looks once a second."""
        want = sorted(names.split())
        file = self.map_file(player)
        shown = lambda: [p.split("@")[0] for p in player.ask("pins").split()[1:]]
        lines = lambda: [l for l in file.read_text().splitlines() if l.startswith("waypoint:")] if file.exists() else []
        try:
            wait(when, lambda: sorted(shown()) == sorted(want + temporary.split()) and want == sorted(l.split(":")[1] for l in lines()), 10)
        except Failed:
            raise Failed(f"{when}: wanted {want}; {player.ask('pins')}; {file}: {lines()}") from None
        ok(f"{when}: {player.ask('pins')}; {file.relative_to(player.folder)}:")
        for line in lines():
            print("          " + line, flush=True)

    def look_at(self, player, pin, shot):
        player.ask("back")
        player.ask("pins face " + pin)
        time.sleep(2)
        player.shot(shot)

    def untouched(self, record, before, other):
        time.sleep(3)
        if (record.exists() and record.read_bytes()) != before:
            raise Failed("the record changed: " + record.read_text())
        extra = [p.name for p in other.parent.iterdir() if "overlobby" in p.name]
        lines = [l.split(":")[1] for l in other.read_text().splitlines() if l.startswith("waypoint:")]
        if lines != ["Alone"] or extra:
            raise Failed(f"{other} was touched: {lines} {extra}")
        ok(f"left alone: {other.parent.parent.name}")

    def own(self):
        """The host plays their world from another computer, with the same account, and comes back."""
        first = self.host()
        first.ask("command give @s minecraft:diamond 5")
        wait("diamonds", lambda: "diamond=5" in first.ask("person BramblePie"), 20)
        first.ask("back")
        first.ask("pause")
        first.click("Save and Quit")
        wait("left", lambda: "no server" in first.ask("players"), 60)
        first.end()

        # Someone else opens that world: the game gives them the file of who had it before, and only once.
        home = Player(self, "JuniperFox", self.loader, 92, remote=True)
        shutil.copytree(first.folder / "saves", home.folder / "saves")
        self.open_first(home)
        me = lambda: home.ask("person JuniperFox")
        wait("the last host's things", lambda: "diamond=5" in me(), 20)
        home.ask("command give @s minecraft:emerald 3")
        wait("emeralds", lambda: "emerald=3" in me(), 20)
        port = self.online(home)

        # The name alone is not enough. Started together, as each takes long to start.
        thief = Player(self, "JuniperFox", "vanilla", 94, self.join(port), computer="thief", account="thief")
        friend = Player(self, "mossy_kay", "vanilla", 93, self.join(port))
        self.enters(home, "a friend plays")
        refused = lambda: re.search(r"Disconnecting .*JuniperFox.*confirm", home.log.read_text(errors="replace"))
        wait("the impostor is refused", refused, 240)
        thief.shot("own-thief")
        if "here" not in me() or "world true" not in home.ask("screen"):
            raise Failed("an impostor put the host out: " + me())
        ok("the host's name without the account stays out")
        thief.end()

        laptop = Player(self, "JuniperFox", "vanilla", 95, self.join(port), computer="laptop")
        self.away(home, me, "diamond=5 emerald=3")
        moved = time.time()
        home.shot("own-away")
        laptop.shot("own-laptop")
        ok(f"on the laptop, with what they had: {me()}")
        home.ask("console give JuniperFox minecraft:apple 2")
        wait("apples", lambda: "apple=2" in me(), 20)
        # Of the two loaders' entries at most one is there, and Fabric's only with Fabric API.
        if "=false" in re.sub(r"(status|fabricEntries|neoForgeEntries)=false", "", home.ask("hooks")):
            raise Failed("a hook is missing: " + home.ask("hooks"))
        # Longer than the game waits for an answer: it asks, though this is the host.
        time.sleep(max(0, 35 - (time.time() - moved)))
        if "elsewhere" not in me():
            raise Failed("the laptop was dropped: " + me())
        self.still_in(home)
        if home.ask("place " + account_id("JuniperFox")) != "true" or home.ask("place " + account_id("mossy_kay")) != "false":
            raise Failed("the host's place in a full world")

        # Who asks to join is let in at home, on the page there.
        home.click("Friends")
        home.click("Settings")
        home.click("Ask to join: OFF")
        home.on_screen("Ask to join: ON")
        home.click("Done")
        asks = Player(self, "new_friend", "vanilla", 96, self.join(port))
        wait("someone waits", lambda: "new_friend" in home.ask("waiting"), 240)
        home.shot("own-away-friends")
        home.click("Let in")
        wait("let in", lambda: "new_friend" in home.ask("players"), 60)
        asks.end()
        home.click("Done")
        home.on_screen("Play here", 10)
        ok("a new friend is let in while the host is away")

        home.click("Play here")
        wait("back home", lambda: "here" in me() and "world true" in home.ask("screen"), 60)
        if "diamond=5 emerald=3 apple=2" not in me():
            raise Failed("things are lost: " + me())
        self.still_in(home)
        time.sleep(2)
        home.shot("own-back")
        laptop.shot("own-moved")
        ok(f"back at home: {me()}")

    def ownlost(self):
        """The other computer vanishes; the world stays open, and is saved when the game at home is closed."""
        home, me, port = self.own_home()
        friend = Player(self, "mossy_kay", "vanilla", 93, self.join(port))
        self.enters(home, "a friend plays")
        laptop = Player(self, "BramblePie", "vanilla", 95, self.join(port), computer="laptop")
        self.away(home, me, "diamond=5")
        home.ask("console give BramblePie minecraft:apple 1")
        wait("an apple", lambda: "apple=1" in me(), 20)
        # Killed: nobody says goodbye.
        laptop.process.kill()
        wait("the world goes on without the host", lambda: "nobody" in me(), 60)
        self.still_in(home)
        home.on_screen("AwayPage", 10)
        home.shot("own-open")
        friend.end()
        wait("nobody is in it", lambda: not home.ask("players"), 60)
        ok("the world stays open with nobody in it")
        # This time with the mod there too.
        Player(self, "BramblePie", self.loader, 96, self.join(port), remote=True, computer="laptop2")
        self.away(home, me, "diamond=5 apple=1")
        ok(f"in again: {me()}")

        home.ask("quit")
        home.process.wait(60)
        home = Player(self, "BramblePie", self.loader, 97, remote=True)
        self.open_first(home)
        wait("everything is saved", lambda: "diamond=5 apple=1" in home.ask("person BramblePie"), 20)
        ok("saved when the game at home was closed")

    def ownrace(self):
        """Both computers want the world at once: one has it, it runs on, and nothing is lost."""
        home, me, port = self.own_home()
        for turn in range(3):
            Player(self, "BramblePie", "vanilla", 93 + turn, self.join(port), computer=f"laptop{turn}")
            pressed = 0
            end = time.time() + 240
            joined = lambda: home.log.read_text(errors="replace").count("UUID of player BramblePie") > turn
            # Pressed again and again from before the laptop logs in until after it.
            after = None
            while time.time() < end and (after is None or time.time() < after + 6):
                if "Play here" in home.try_ask("screen"):
                    pressed += home.try_ask("click Play here") == "ok"
                if after is None and joined():
                    after = time.time()
                time.sleep(0.2)
            if after is None:
                raise Failed("the laptop never came")
            wait("somebody has the world", lambda: "diamond=5" in me(), 30)
            time.sleep(3)
            state = me()
            if "diamond=5" not in state or "Stopping" in home.log.read_text(errors="replace"):
                raise Failed("lost: " + state)
            if ("here" in state) != ("world true" in home.ask("screen")):
                raise Failed(f"the game at home shows something else: {state}, {home.ask('screen')}")
            ok(f"turn {turn + 1}: pressed {pressed} times, {state}")

    def own_home(self):
        home = self.host()
        me = lambda: home.ask("person BramblePie")
        home.ask("command give @s minecraft:diamond 5")
        wait("diamonds", lambda: "diamond=5" in me(), 20)
        return home, me, self.online(home)

    def open_first(self, player):
        """The first world of the list."""
        wait("the game starts", lambda: player.try_ask("screen"), 240)
        player.click("Singleplayer", 240)
        wait("the world in the list", lambda: player.try_ask("select") == "ok", 60)
        player.click("Play Selected World", 30)
        wait("the world", lambda: "world true" in player.try_ask("screen"), 240)
        time.sleep(3)

    def online(self, home):
        """The world goes online; returns its port."""
        home.ask("back")
        home.ask("pause")
        home.click("Friends")
        home.click("Go online")
        port = self.port(home)
        home.ask("back")
        return port

    def port(self, host):
        """The game's port that went online last."""
        return int(re.findall(r"\bopen (\d+)", wait("the core is opened", lambda: "open " in (c := host.ask("calls")) and c, 20))[-1])

    def away(self, home, me, things):
        wait("the host plays elsewhere", lambda: "elsewhere" in me(), 240)
        if things not in me():
            raise Failed("things are lost: " + me())
        home.on_screen("AwayPage", 10)

    def still_in(self, home):
        if "mossy_kay" not in home.ask("players") or "mossy_kay left the game" in home.log.read_text(errors="replace"):
            raise Failed("the friend was dropped")

    def worlds(self):
        """
        Walks every screen of co-hosting against sample worlds (FakeWorlds), and shoots each: Anna adds
        a co-host to her open world, Ben, who has the mod too, joins, is asked to host it and is moved on, Anna turns it off
        (a player joins it as any world) and on again, and Cleo, new to the mod, signs in from the world list and finds it there.
        A player without the mod, over the local network, is moved on with the game's transfer; and a world opened from the
        list, put online with the game's own Open to LAN screen, is turned on and off.
        """
        signed = {"overlobby.smoke.account": "acct"}
        host = Player(self, "Anna", self.loader, 91, remote=True, props=signed)
        wait("the game starts", lambda: host.try_ask("screen"), 240)
        host.on_screen("Singleplayer", 240)
        host.click("Singleplayer", 30)
        self.create_world(host)
        ok("name: " + host.ask("type Our base"))
        self.more_commands(host)
        host.click("Create New World", 240)
        wait("the world", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(5)
        ok("hooks: " + host.ask("hooks"))

        # Online, and Ben joins with the mod.
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        port = self.port(host)
        host.ask("back")
        ben = Player(self, "Ben", self.loader, 92, remote=True, props=signed)
        ben.on_screen("Singleplayer", 240)
        # The title screen shows before the game has loaded all it draws with; joining then may fail on 1.18.
        time.sleep(15)
        ben.ask(f"connect 127.0.0.1:{port}")
        wait("Ben is in", lambda: "Ben" in host.ask("players"), 300)
        time.sleep(8)
        if "Ben" not in host.ask("players"):
            raise Failed(f"Ben's game left as it joined, see {ben.log}")
        ok("Ben is in")

        host.ask("pause")
        host.click("Friends")
        host.on_screen("Copy address")
        host.shot("01-friends")
        # A new account's email is not confirmed yet: it waits, and goes on by itself.
        host.ask("worlds unconfirmed")
        host.click("Settings")
        host.click("Add a co-host")
        host.on_screen("AskPage")
        host.shot("02-turn-on")
        host.click("Add a co-host")
        host.on_screen("FriendsPage")
        host.on_screen("Cancel")
        time.sleep(12)
        host.on_screen("Cancel")
        host.shot("02b-confirm-email")
        # Confirmed, but the answer gets lost: that world is turned off, and shared once more.
        shares = lambda: host.log.read_text(errors="replace").count("[fake worlds] share ")
        asked = shares()
        host.ask("worlds lose")
        wait("the lost world is turned off", lambda: "[fake worlds] off" in host.log.read_text(errors="replace"), 40)
        if shares() != asked + 1:
            raise Failed("a second world was shared before the lost one was off")
        ok("a lost answer leaves no second world")
        host.on_screen(text("status.closed"), 30)
        time.sleep(1)
        host.shot("03-getting-ready")
        print("  open: " + host.ask("worlds open"), flush=True)
        wait("hosted", lambda: "HOSTING" in host.ask("worlds status"), 60)
        # What was pressed goes on by itself once the world is shared.
        host.on_screen("Copy link", 30)
        host.shot("03b-share-link")
        host.click("Done")
        host.ask("worlds upload 40")
        time.sleep(1.5)
        host.shot("04-uploading")
        host.ask("worlds failing")
        time.sleep(1.5)
        host.shot("05-not-saved")
        host.ask("worlds hosting 20")
        time.sleep(1.5)
        host.shot("06-saved")

        # Kai can open the world, and is not in it.
        host.click("Kai")
        host.on_screen("Co-host: ON")
        host.shot("08-member")
        host.click("Make owner")
        host.on_screen("AskPage")
        host.shot("09-make-owner")
        host.click("Cancel")
        host.click("Co-host: ON")
        host.on_screen("AskPage")
        host.shot("09b-stop-sharing-with")
        host.click("Cancel")
        host.click("Done")
        host.click("Settings")
        host.click("Add a co-host")
        host.on_screen("Copy link")
        time.sleep(1)
        host.shot("10-invite")
        host.click("Done")
        host.on_screen("Remove co-hosts")
        host.shot("07-settings")
        host.click("Rewind")
        host.on_screen("10 minutes ago")
        host.shot("11-rewind-pick")
        host.click("Before a")
        host.on_screen("Everything")
        host.click("Everything")
        # FakeWorlds says something else is under way: the refusal shows.
        host.on_screen("NoticePage")
        time.sleep(1)
        host.shot("11b-rewind-refused")
        host.click("Done")
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click("Rewind")
        host.on_screen("10 minutes ago")
        host.click("10 minutes ago")
        host.on_screen("Everything")
        host.shot("12-rewind-what")
        host.click("Only one player")
        host.on_screen("Ben")
        host.shot("13-rewind-who")
        host.click("Cancel")
        host.click("Cancel")
        host.click("Cancel")
        host.click("Remove co-hosts")
        host.on_screen("AskPage")
        host.shot("14-turn-off")
        host.click("Cancel")
        host.click("Done")

        # The player menu: Anna lets Ben host; Ben is asked, signs in, and takes it.
        ben.ask("worlds unavailable NOT_SIGNED_IN")
        host.on_screen("FriendsPage")
        host.click("Ben")
        host.on_screen("Co-host: OFF")
        host.shot("15-player-menu")
        host.click("Co-host: OFF")
        host.on_screen("AskPage")
        host.shot("15b-make-co-host")
        host.click("Make co-host")
        host.on_screen("Co-host: Asked")
        host.shot("16-asked")
        ben.on_screen("InviteAskPage", 30)
        time.sleep(1)
        ben.shot("17-ben-asked-signed-out")
        ben.click("Sign in")
        time.sleep(2)
        ben.shot("18-ben-sign-in-link")
        if "accept the code" in ben.log.read_text(errors="replace"):
            raise Failed("the invite was taken before signing in")
        ben.ask("worlds available")
        wait("Ben takes the invite once signed in",
             lambda: "[fake worlds] accept the code" in ben.log.read_text(errors="replace"), 30)
        ben.ask("back")
        time.sleep(0.5)
        ben.shot("19-ben-toast")
        ok("Ben is asked, signs in, and takes the invite")
        host.ask("worlds accepted " + str(account_id("Ben")))
        host.click("Done")
        host.click("Ben")
        host.on_screen("Co-host: ON", 30)
        host.shot("20-can-host")

        # Off again, then asked again: "Not now" takes nothing, and that server asks no more.
        host.click("Co-host: ON")
        host.on_screen("AskPage")
        host.click("Remove co-host")
        host.on_screen("Co-host: OFF", 30)
        time.sleep(11)
        host.click("Co-host: OFF")
        host.click("Make co-host")
        host.on_screen("Co-host: Asked")
        ben.on_screen("InviteAskPage", 30)
        time.sleep(1)
        ben.shot("21-ben-asked")
        ben.click("Not now")
        host.click("Co-host: Asked")
        host.on_screen("Co-host: OFF")
        wait("the invite is cancelled", lambda: "cancelInvite" in host.log.read_text(errors="replace"), 10)
        time.sleep(11)
        host.click("Co-host: OFF")
        host.click("Make co-host")
        host.on_screen("Co-host: Asked")
        time.sleep(6)
        if "InviteAskPage" in ben.ask("screen"):
            raise Failed("asked again after Not now")
        if ben.log.read_text(errors="replace").count("accept the code") != 1:
            raise Failed("an invite was taken without a yes")
        ok("Not now takes nothing, and asks no more")
        # Gone and back, he is asked once more: the invite is still open.
        self.leaves(ben)
        wait("Ben left", lambda: "Ben" not in host.ask("players"), 30)
        ben.ask(f"connect 127.0.0.1:{port}")
        wait("Ben is back", lambda: "Ben" in host.ask("players"), 120)
        ben.on_screen("InviteAskPage", 60)
        time.sleep(1)
        ben.shot("21b-ben-asked-again")
        ben.click("Not now")
        time.sleep(15)
        if "InviteAskPage" in ben.ask("screen"):
            raise Failed("asked twice after coming back")
        ok("back in the world, Ben is asked once more")
        host.click("Ben")
        host.click("Co-host: Asked")
        # A player without the mod who came over the local network is moved on with the game's transfer
        # (1.20.5 and newer), or told to join again.
        lan = socket.gethostbyname(socket.gethostname())
        friend = Player(self, "mossy_kay", "vanilla", 98, self.join(port, lan))
        self.enters(host, "a player joins over the local network")
        # Moved on as at a hand-over: Ben came over this computer, so his mod gets MOVING, waits, and joins
        # again at the address he came by.
        print("  move away: " + host.ask("worlds moveaway"), flush=True)
        # The page is up for a few seconds only: that Ben's game comes back by itself says it was there.
        wait("Ben's game left", lambda: "Ben" not in host.ask("players"), 30)
        wait("Ben is back", lambda: "Ben" in host.ask("players"), 90)
        ok("MOVING reaches Ben, who joins again")
        wait("mossy_kay is moved on", lambda: "mossy_kay" not in host.ask("players"), 30)
        if self.at_least(1, 20, 5):
            wait(f"mossy_kay's game goes to the world's address, see {friend.log}",
                 lambda: "cozy-otter-4821.play.example.com" in friend.log.read_text(errors="replace"), 30)
            ok("the game's transfer reaches a player over the local network")
        else:
            wait("mossy_kay is told", lambda: text("closing.moved") in host.log.read_text(errors="replace"), 30)
            ok("a player over the local network is told to join again")
        friend.end()
        ben.end()
        wait("Ben left", lambda: "Ben" not in host.ask("players"), 30)

        # Remove co-hosts: the world stays open here, at the same address.
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.on_screen("FriendsPage")
        host.click("Settings")
        host.click("Remove co-hosts")
        host.on_screen("AskPage")
        host.click("Remove co-hosts")
        host.on_screen("Go offline", 30)
        time.sleep(2)
        if "world true" not in host.ask("screen"):
            raise Failed("the world closed on Remove co-hosts")
        host.shot("22-turned-off")
        ok("turned off, the world stays open")
        # Online as any world at the same address: someone without the mod joins.
        friend = Player(self, "mossy_kay", "vanilla", 97, self.join(port))
        self.enters(host, "a player joins after Remove co-hosts")
        friend.end()
        wait("mossy_kay left", lambda: "mossy_kay" not in host.ask("players"), 30)
        ok("joinable after Remove co-hosts")
        host.click("Done") if "SettingsPage" in host.ask("screen") else None
        host.click("Settings")
        host.click("Add a co-host")
        self.turn_on(host)
        print("  open: " + host.ask("worlds open"), flush=True)
        wait("hosted again", lambda: "HOSTING" in host.ask("worlds status"), 60)
        host.ask("worlds hosting 20")
        host.on_screen("Copy link", 30)
        host.click("Done")
        # Ben can host again; the page reads who can every 10 seconds.
        host.ask("worlds accepted " + str(account_id("Ben")))
        time.sleep(12)

        # Save and quit: the world goes to Ben by itself.
        host.ask("back")
        host.ask("pause")
        host.click("Save and quit")
        host.on_screen("LeavingPage")
        host.ask("worlds leaving 60")
        time.sleep(1.5)
        host.shot("23-taking-over")
        host.ask("worlds anyway")
        host.on_screen("Quit anyway")
        host.shot("24-quit-anyway")
        host.ask("worlds handing")
        time.sleep(1.5)
        host.shot("25-handing-over")
        host.ask("worlds hosting 5")
        wait("back in the world", lambda: host.try_ask("screen").startswith("none"), 20)
        print("  moved: " + host.ask("worlds moved"), flush=True)
        host.on_screen("MovingPage", 120)
        time.sleep(2)
        host.shot("26-ben-is-opening")
        host.click("Cancel")
        host.on_screen("Singleplayer", 60)

        # The world list: who is on, and opening it when nobody is.
        host.ask("worlds hostedby Ben")
        time.sleep(1)
        host.click("Singleplayer")
        host.on_screen("Create New World")
        host.ask("select")
        time.sleep(1.5)
        host.shot("27-list-playing")
        host.click("Back") if "Back" in host.ask("screen") else host.click("Cancel")
        host.ask("worlds hostedby ")
        time.sleep(1)
        host.click("Singleplayer")
        host.on_screen("Create New World")
        host.ask("select")
        time.sleep(1.5)
        host.shot("28-list-nobody")
        host.click("Play Selected")
        host.on_screen("HostingPage")
        host.ask("worlds progress 35")
        time.sleep(1.5)
        host.shot("29-opening")
        host.ask("worlds question")
        host.on_screen("Continue from")
        time.sleep(1)
        host.shot("30-takeover-question")
        host.click("Wait for Ben")
        host.on_screen("MovingPage")
        time.sleep(1)
        host.shot("31-waiting-for-ben")
        host.click("Cancel")
        host.on_screen("Singleplayer", 30)

        # Mods differ: the owner's question, and what a host lacks.
        host.ask("worlds idle")
        time.sleep(0.5)
        host.ask("worlds modsdiffer owner")
        host.on_screen("Use new mods")
        time.sleep(1)
        host.shot("32-use-new-mods")
        host.click("Not now")
        host.ask("worlds idle")
        time.sleep(0.5)
        host.ask("worlds modsdiffer trusted")
        host.on_screen("Get mods")
        time.sleep(1)
        host.shot("33-missing-mods")
        host.click("Cancel")
        # Last: Remove co-hosts takes our world off the fake list.
        self.from_the_list(host)
        host.end()
        self.fresh()

    def cleanup(self):
        """Free up space, on a world that is open: checked in the world's files, not by what the mod says."""
        host = Player(self, "Anna", self.loader, 91, remote=True, props={"overlobby.smoke.account": "acct"})
        wait("the game starts", lambda: host.try_ask("screen"), 240)
        host.on_screen("Singleplayer", 240)
        host.click("Singleplayer", 30)
        self.create_world(host)
        host.ask("type Our base")
        self.more_commands(host)
        host.click("Create New World", 240)
        wait("the world", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(3)
        hooks = host.ask("hooks")
        if "chunkFiles=true" not in hooks:
            raise Failed("the game's writers of chunks are not seen: " + hooks)
        host.ask("back")
        host.ask("console gamemode creative Anna")

        # Passed by: eight places far away, a few seconds each. A chest is left at one, a named pig at another.
        passed = [(5000 + 700 * i, 5000) for i in range(8)]
        chest, pig = passed[3], passed[6]
        for x, z in passed:
            host.ask(f"console tp Anna {x} 200 {z}")
            time.sleep(4)
            if (x, z) == chest:
                host.ask(f"console setblock {x} 180 {z} minecraft:chest")
            if (x, z) == pig:
                host.ask(f"console summon minecraft:pig {x} 200 {z} {{CustomName:'\"Rosa\"',NoGravity:1b,NoAI:1b}}")
            time.sleep(1)
        host.ask("console execute in minecraft:the_nether run tp Anna 6000 100 6000")
        time.sleep(8)
        # And a home, where a minute goes by.
        home = (3000, 3000)
        host.ask(f"console execute in minecraft:overworld run tp Anna {home[0]} 200 {home[1]}")
        time.sleep(3)
        if self.at_least(1, 20, 5):
            host.ask("console tick sprint 1300")
            time.sleep(20)
        else:
            time.sleep(70)

        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        self.port(host)
        host.click("Settings")
        host.click("Add a co-host")
        host.on_screen("AskPage")
        host.click("Add a co-host")
        host.on_screen(text("status.closed"), 30)
        # Only then: being asked to host it says "preparing" again.
        asked = lambda: host.log.read_text(errors="replace").count("[fake worlds] host ")
        wait("asked to host", asked, 30)
        time.sleep(1)
        host.ask("worlds open")
        wait("hosted", lambda: "HOSTING" in host.ask("worlds status"), 60)
        # What was pressed goes on by itself: the link.
        host.on_screen("InvitePage", 30)
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.ask("worlds size 1229")
        time.sleep(1.5)
        if "Free up space" in host.on_screen("FriendsPage"):
            raise Failed("it is offered with plenty of room")
        host.shot("50-size")
        host.click("Settings")
        host.shot("50b-size-in-settings")
        host.click("Done")
        host.ask("worlds size 2867")
        host.on_screen("Free up space")
        host.shot("51-almost-full")
        host.ask("worlds full")
        time.sleep(1.5)
        host.shot("52-full")
        host.ask("worlds size 2867")
        time.sleep(1)

        root = self.work / "Anna/saves/Our base"
        base = root if (root / "region").exists() else root / "dimensions/minecraft/overworld"
        host.click("Free up space")
        host.on_screen("CleanUpPage")
        began = time.time()
        screen = wait("what goes", lambda: re.search(r"Free up \d+ MB", host.try_ask("screen")), 60)
        ok(f"looked at in {time.time() - began:.1f} s")
        time.sleep(1)
        host.shot("53-what-goes")
        near = lambda at, spot, r: max(abs(at[0] - (spot[0] >> 4)), abs(at[1] - (spot[1] >> 4))) <= r
        before = {f: land.chunks(base / f) for f in ("region", "entities", "poi")}
        times = {at: land.time_spent(land.chunk(base / "region", *at)) for at in before["region"]}
        shapes = {at: land.ground(land.chunk(base / "region", *at)) for at in before["region"] if near(at, passed[0], 1)}
        host.click(screen.group(0))
        host.on_screen("Rewind", 60)
        time.sleep(1)
        host.shot("54-done")

        after = {f: land.chunks(base / f) for f in before}
        gone = before["region"].keys() - after["region"].keys()
        if [at for at in gone if times[at] >= 1200]:
            raise Failed("land where time was spent is gone")
        for what, spot in (("the chest", chest), ("the pig", pig), ("home", home)):
            if [at for at in gone if near(at, spot, 2)]:
                raise Failed(f"land near {what} is gone")
        # Some of it may stay for what the game itself put there: a village's beds, say.
        by = {at for at in before["region"] for spot in passed if spot not in (chest, pig) and near(at, spot, 8)}
        if len(by & gone) < 0.8 * len(by):
            raise Failed(f"only {len(by & gone)} of {len(by)} chunks that were passed by are gone")
        for f in ("entities", "poi"):
            if gone & after[f].keys():
                raise Failed(f"{f} of land that is gone are still there")
        ok(f"{len(gone)} of {len(before['region'])} chunks are gone, and only those passed by")
        nether = root / "DIM-1" if (root / "DIM-1").exists() else root / "dimensions/minecraft/the_nether"
        if len(land.chunks(nether / "region")) and (375, 375) in land.chunks(nether / "region"):
            raise Failed("the Nether passed by is still there")
        wait("the core is told", lambda: "[fake worlds] shrunk" in host.log.read_text(errors="replace"), 10)

        # Back there: the game makes the same land again, and keeps it.
        host.ask("back")
        host.ask(f"console tp Anna {passed[0][0]} 200 {passed[0][1]}")
        time.sleep(8)
        host.shot("55-made-again")
        host.ask(f"console tp Anna {chest[0]} 200 {chest[1]}")
        time.sleep(4)
        # Written as it is left behind, in the game's own time.
        def written():
            now = {at: land.chunk(base / "region", *at) for at in shapes}
            return now if all(c and land.ground(c) for c in now.values()) else None

        again = wait("the land is made again", written, 90)
        same = [land.alike(land.ground(again[at]), shape) for at, shape in shapes.items()]
        kept = land.chunk(base / "region", chest[0] >> 4, chest[1] >> 4)
        kept = kept.get("Level", kept)
        if "chest" not in str(kept.get("block_entities", kept.get("TileEntities"))):
            raise Failed("the chest is gone")
        if sum(same) < len(same) - 1:
            raise Failed(f"the land made again has another shape: {same}")
        ok(f"the land is made again as it was ({sum(same)} of {len(same)} chunks), and the chest is still there")
        log = host.log.read_text(errors="replace")
        bad = [l for l in log.splitlines() if re.search(
            r"Failed to (store|save|load|read) chunk|Couldn't (save|load) chunk|Chunk file at .* is|at (com\.overlobby|net\.minecraft\.world\.level\.chunk)|Freeing up space .* did not work", l)]
        if bad:
            raise Failed("the log has: " + bad[0])

        # The same land under another seed, as in a map somebody else made: it would not come back, so all stays.
        def offered():
            host.ask("worlds size 2867")
            host.ask("back")
            host.ask("pause")
            host.click("Friends")
            host.on_screen("Free up space")
            host.click("Free up space")
            host.on_screen("CleanUpPage")
            found = wait("the look", lambda: re.search(r"Free up [\d.]+ [KMG]B|CleanUpPage[^;]*\| Done", host.try_ask("screen")), 60).group(0)
            if re.search(r"Freeing up space .* did not work", host.log.read_text(errors="replace")):
                raise Failed("looking did not work")
            return "nothing" if "Done" in found else found

        # More land passed by: less than a megabyte is not offered.
        for x, z in ((-5000, 5000), (-6000, 5000), (-7000, 5000)):
            host.ask(f"console tp Anna {x} 200 {z}")
            time.sleep(5)
        host.ask(f"console tp Anna {home[0]} 200 {home[1]}")
        time.sleep(5)
        first = offered()
        if not first.startswith("Free up"):
            raise Failed("the land made again is not offered: " + first)
        host.ask("back")
        host.ask("back")
        # Hosted by nobody: the game's own button.
        host.ask("worlds idle")
        time.sleep(1)
        host.ask("pause")
        self.save_and_quit(host)
        time.sleep(3)
        land.change_seed(root)
        host.click("Singleplayer")
        wait("a world selected", lambda: host.try_ask("select") == "ok", 30)
        host.click("Play Selected")
        wait("asked to host it again", lambda: asked() > 1, 60)
        time.sleep(1)
        host.ask("worlds open")
        wait("the world", lambda: "world true" in host.try_ask("screen"), 240)
        wait("hosted again", lambda: "HOSTING" in host.ask("worlds status"), 60)
        time.sleep(5)
        before = land.chunks(base / "region").keys()
        second = offered()
        host.shot("56-another-seed")
        if "nothing" not in second:
            raise Failed("land the seed doesn't make is offered: " + second)
        if before - land.chunks(base / "region").keys():
            raise Failed("land the seed doesn't make is gone")
        ok(f"with its own seed: {first}; with another: nothing")
        host.end()

    def fresh(self):
        """A friend new to the mod, with no worlds: the list stays, they sign in there, and Anna's is listed."""
        cleo = Player(self, "Cleo", self.loader, 93, remote=True, props={"overlobby.smoke.friend": "true"})
        cleo.on_screen("Singleplayer", 240)
        time.sleep(15)
        cleo.click("Singleplayer", 30)
        cleo.on_screen("Sign in", 60)
        time.sleep(1.5)
        cleo.shot("34-cleo-sign-in")
        cleo.click("Sign in")
        time.sleep(2)
        cleo.shot("35-cleo-link")
        cleo.ask("core account cleo")
        wait("Our base is listed", lambda: cleo.try_ask("select") == "ok", 30)
        time.sleep(1.5)
        cleo.shot("36-cleo-list")
        if (self.work / "Cleo/saves").exists():
            ok("saves: " + ", ".join(p.name for p in (self.work / "Cleo/saves").iterdir()))
        cleo.click("Play Selected")
        cleo.on_screen("HostingPage", 30)
        time.sleep(1)
        cleo.shot("37-cleo-opening")
        if "host " + OURS_ID not in cleo.log.read_text(errors="replace"):
            raise Failed("opening the listed world did not download it")
        ok("a friend new to the mod finds the world and opens it")
        cleo.click("Cancel")
        cleo.end()

    def from_the_list(self, host):
        """
        A world opened from the Singleplayer list, and put online with the game's own Open to LAN screen,
        not with the Friends screen: shared, then not, and the world stays open.
        """
        host.ask("worlds idle")
        time.sleep(1)
        if "Create New World" not in host.ask("screen"):
            host.click("Singleplayer")
        host.on_screen("Create New World")
        host.click("Create New World")
        time.sleep(1)
        ok("name: " + host.ask("type Second base"))
        host.click("Create New World", 240)
        wait("the second world", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(5)
        host.ask("pause")
        self.save_and_quit(host)
        host.click("Singleplayer")
        host.on_screen("Create New World")
        # Played last, so first in the list.
        wait("a world selected", lambda: host.ask("select") == "ok", 10)
        host.click("Play Selected")
        wait("the world from the list", lambda: "world true" in host.try_ask("screen"), 240)
        time.sleep(5)
        opened = host.ask("calls").count("| open ")
        host.ask("pause")
        self.open_lan(host)
        host.click("Friends online: OFF")
        host.on_screen("Friends online: ON")
        self.start_lan(host)
        wait("online", lambda: host.ask("calls").count("| open ") > opened, 20)
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Done") if "SettingsPage" in host.ask("screen") else None
        host.click("Settings")
        host.click("Add a co-host")
        self.turn_on(host)
        print("  open: " + host.ask("worlds open"), flush=True)
        wait("hosted", lambda: "HOSTING" in host.ask("worlds status"), 60)
        if "share Second base" not in host.log.read_text(errors="replace"):
            raise Failed("the world from the list was not the one shared")
        ok("a world from the list, online by the game's own screen, is shared")
        host.on_screen("Copy link", 30)
        host.click("Done")
        host.click("Settings")
        host.click("Remove co-hosts")
        host.on_screen("AskPage")
        host.click("Remove co-hosts")
        host.on_screen("Go offline", 30)
        time.sleep(2)
        if "world true" not in host.ask("screen"):
            raise Failed("the world from the list closed on Remove co-hosts")
        host.shot("22b-list-world-turned-off")
        ok("and turned off, it stays open")
        # The host opened it to the local network, where it stays open.
        port, lan = self.port(host), socket.gethostbyname(socket.gethostname())
        host.click("Go offline")
        friend = Player(self, "mossy_kay", "vanilla", 97, self.join(port, lan))
        self.enters(host, "offline, a world the host opened still takes the local network")
        friend.end()
        host.ask("back")
        host.ask("pause")
        self.save_and_quit(host)

    def create_world(self, host):
        """
        From Singleplayer to the game's Create World screen. Signed out, the mod keeps the empty list
        of worlds on screen, for its Sign in button: its Create New World leads on.
        """
        host.on_screen("Create New World", 60)
        time.sleep(1)
        screen = host.ask("screen")
        if "Select World" in screen or "Play Selected" in screen:
            host.click("Create New World")
        time.sleep(1)

    def save_and_quit(self, host):
        """The game's own button, from the pause menu, back to the title."""
        host.click("Save and Quit")
        host.on_screen("Singleplayer", 60)

    def at_least(self, *version):
        return tuple(int(n) for n in self.mc.split(".")) >= version

    def turn_on(self, host):
        host.on_screen("AskPage")
        # Ours come last, so this is the page's own button.
        host.click("Add a co-host")
        host.on_screen(text("status.closed"))
        time.sleep(1)

    def voice(self):
        """With the voice chat mod on both sides, given with --mod."""
        host = self.host()
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        calls = wait("a voice port", lambda: "beside simple-voice-chat " in (c := host.ask("calls")) and c, 30)
        port = int(re.findall(r"beside simple-voice-chat (\d+)", calls)[-1])
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            try:
                s.bind(("0.0.0.0", port))
                raise Failed(f"nothing listens on {port}")
            except OSError:
                ok(f"voice port {port}")
        game = int(re.search(r"\| open (\d+)", calls).group(1))
        # The core says it is open again once it knows the voice port.
        host.ask("core OPEN")
        friend = Player(self, "mossy_kay", self.loader, 92, self.join(game), mods=self.extra)
        wait(f"the voice address, see {friend.log}",
             lambda: "voice.example.com" in friend.log.read_text(errors="replace"), 240)
        ok("a friend's voice chat is told our address")
        friend.end()
        host.ask("back")
        host.ask("pause")
        host.click("Save and Quit")
        wait("left", lambda: "beside simple-voice-chat gone" in host.ask("calls"), 30)
        ok("the voice port is taken back")
        host.end()

    def open_lan(self, host):
        """The game's own screen that opens the world to the network, from the pause menu."""
        screen = host.ask("screen")
        if "Open to LAN" in screen:
            host.click("Open to LAN")
        else:
            host.click("World Options" if self.at_least(26, 3) else "Other Players")

    def start_lan(self, host):
        host.click("Start LAN World" if "Start LAN World" in host.ask("screen") else "Apply")

    def more_commands(self, host):
        screen = host.ask("screen")
        for label in ("Allow Commands: OFF", "Allow Cheats: OFF"):
            if label in screen:
                host.click(label)

    def join(self, port, at="127.0.0.1"):
        newer = tuple(int(n) for n in self.mc.split(".")[:2]) >= (1, 20)
        return ["--quickPlayMultiplayer", f"{at}:{port}"] if newer else ["--server", at, "--port", str(port)]

    def enters(self, host, what, name="mossy_kay"):
        """At the first try: NeoForge 26.4 beta drops many players without mods here, which our mod prevents."""
        wait(what, lambda: name in host.ask("players"), 240)

    def waiting(self, host, peek=False, name="mossy_kay"):
        """Asked through the page, as the host would look."""
        answer = host.try_ask("waiting")
        return name in answer

    def refused(self, friend, host, name):
        text = re.compile(rf"Disconnecting .*{name}")
        seen = len(text.findall(host.log.read_text(errors="replace")))
        wait(f"{name} is refused", lambda: len(text.findall(host.log.read_text(errors="replace"))) > seen, 240)
        if name in host.ask("players"):
            raise Failed(f"{name} came in")
        time.sleep(1.5)

    def words(self):
        host = self.host()
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        port = self.port(host)
        host.on_screen("Copied")
        address = host.ask("clipboard")
        host.on_screen("Copy address", 20)
        host.click("Copy invite")
        host.on_screen("Copied")
        invite = host.ask("clipboard")
        if invite != f"Join my Minecraft world: https://join.example.com/cozy-otter-4821 / Or add this under Multiplayer, in Minecraft Java {self.mc}: / {address}":
            raise Failed("the invite reads: " + invite)
        host.on_screen("Copy invite", 20)
        ok("invite copied")

        for language in sorted(p.stem for p in TEXTS.glob("*.properties")):
            host.ask("language " + language)
            time.sleep(0.5)
            # A screen has its texts from when it was opened.
            host.ask("back")
            host.ask("pause")
            time.sleep(0.5)
            host.click(text("friends.button", language))
            host.shot("words-friends-" + language)
            host.click(text("friends.settings", language))
            host.on_screen(text("settings.discord", language))
            host.shot("words-settings-" + language)
        ok("every language")
        host.ask("language en_us")
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Settings")
        host.click(text("settings.discord"))
        host.on_screen("AskPage") if self.at_least(26, 1) else time.sleep(1)
        host.shot("words-discord")
        host.click("Sign in")
        wait("signs in for Discord", lambda: "signIn for Discord" in host.ask("calls"), 10)
        ok("Discord asks a guest to sign in")

        # The friend's game is Polish, the host's German.
        host.ask("language de_de")
        answer = status(port)
        for part in (text("join.motd", "de_de"), "Powered by ", "overlobby.com"):
            if part not in json.dumps(json.loads(answer), ensure_ascii=False):
                raise Failed(f"{part!r} is not in the server list: {answer}")
        host.ask("core powered false")
        if "Powered" in status(port):
            raise Failed("the server list shows it for a host who pays")
        host.ask("core powered true")
        ok("server list")
        looks = Player(self, "cara", "vanilla", 94, servers=f"127.0.0.1:{port}")
        friend = Player(self, "mossy_kay", self.loader, 92, remote=True, language="pl_pl")
        friend.on_screen("Minecraft Realms", 240)
        time.sleep(15)
        for what, key, powered in (("kicked", "join.removed", False), ("closed", "closing.quit", True)):
            friend.ask(f"connect 127.0.0.1:{port}")
            self.enters(host, "the friend is in")
            time.sleep(6)
            if what == "kicked":
                # Multiplayer is the button under Singleplayer.
                looks.shot("words-title")
                looks.key("Tab")
                looks.key("Tab")
                looks.key("Return")
                time.sleep(12)
                looks.shot("words-server-list")
                host.ask("language en_us")
                host.ask("back")
                host.ask("pause")
                host.click("Friends")
                host.click("mossy_kay")
                host.click("Kick")
            else:
                host.ask("back")
                host.ask("pause")
                host.click("Save and Quit")
            reads = text(key, "pl_pl")
            # Not the host's log: a game that closes often ends before it writes who left.
            shown = wait(f"{what}: {reads!r}", lambda: reads in (seen := friend.try_ask("texts")) and seen, 30)
            if ("Powered by overlobby.com" in shown) != powered:
                raise Failed(f"{what}: the friend reads {shown!r}")
            time.sleep(1.5)
            friend.shot("words-friend-" + what)
            ok(f"{what}: {reads}")

    def server(self):
        folder = self.work / "server"
        mods = folder / ("plugins" if self.loader == "paper" else "mods")
        mods.mkdir(parents=True)
        for jar in self.jars:
            shutil.copy(jar, mods)
        (folder / "eula.txt").write_text("eula=true\n")
        port = free_port()
        for online in (False, True):
            (folder / "server.properties").write_text(
                f"server-port={port}\nonline-mode={str(online).lower()}\nview-distance=3\n")
            log = self.work / f"server-online-{online}.log"
            command = server_command(self.mc, self.loader, self.loader_version, folder, self.accounts.properties())
            server = self.box.start(command, folder, log, stdin=subprocess.PIPE)
            seen = lambda text: text in log.read_text(errors="replace")

            def line(text, expect):
                server.stdin.write(text + "\n")
                server.stdin.flush()
                wait(f"{text!r} answers {expect!r}, see {log}", lambda: seen(expect), 20)

            try:
                wait(f"the server starts, see {log}", lambda: seen("Done (") or server.poll() is not None, 300)
                if server.poll() is not None:
                    raise Failed(f"the server ended, see {log}")
                if not online:
                    wait("refused without accounts", lambda: seen("Set online-mode=true"), 10)
                    if seen("[fake core] open"):
                        raise Failed("shared without accounts")
                    ok("refuses in offline mode")
                else:
                    wait("shared", lambda: seen(f"[fake core] open {port}"), 10)
                    wait("the address", lambda: seen("Friends join with: cozy-otter-4821"), 10)
                    wait("the way to sign in", lambda: seen("/overlobby link"), 10)
                    if seen("link/example"):
                        raise Failed("the sign-in link is shown without asking")
                    begin_login(port, json.loads(status(port))["version"]["protocol"])
                    wait("the player's own address", lambda: "/198.51.100.7:5000" in log.read_text(errors="replace"), 20)
                    ok("sees where players come from")
                    line("overlobby", "Location: London")
                    line("overlobby location fra", "Location: Frankfurt")
                    line("overlobby block " + account_id("mossy_kay"), "Blocked " + account_id("mossy_kay"))
                    line("overlobby unblock " + account_id("mossy_kay"), "Unblocked")
                    line("overlobby block nobody", "We don")
                    line("ban-ip 127.0.0.1", "can’t be banned")
                    line("overlobby link", "Don’t share it: https://overlobby.com/link/example")
                    if "link/example" in (folder / "logs/latest.log").read_text():
                        raise Failed("the sign-in link is in the log file")
                    if not [f for f in folder.rglob("sign-in-link.txt") if "link/example" in f.read_text()]:
                        raise Failed("the sign-in link is in no file")
                    ok("shares, and answers /overlobby")
                line("stop", "Stopping")
                server.wait(60)
                if online:
                    wait("closed", lambda: seen("[fake core] close"), 5)
                    ok("stops")
            finally:
                server.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("side", choices=["client", "bug", "own", "ownlost", "ownrace", "voice", "server", "words", "worlds", "fresh", "again", "minimap", "lacks", "mapless",
                                         "waypoints", "cleanup"])
    parser.add_argument("mc")
    parser.add_argument("loader", choices=["fabric", "neoforge", "forge", "paper"])
    parser.add_argument("loader_version", help="for paper: latest")
    parser.add_argument("--target", help="folder in mod/versions, if not the version")
    parser.add_argument("--shots")
    parser.add_argument("--mod", action="append", default=[])
    parser.add_argument("--keep", action="store_true", help="keep the game's folder")
    args = parser.parse_args()
    test = None
    try:
        test = Test(args)
        getattr(test, args.side)()
        print(f"{args.mc} {args.loader} {args.side}: passed")
        if not args.keep:
            shutil.rmtree(test.work, ignore_errors=True)
    except Failed as e:
        print(f"{args.mc} {args.loader} {args.side}: FAILED: {e}")
        sys.exit(1)
    finally:
        if test:
            test.box.end()


if __name__ == "__main__":
    main()
