#!/usr/bin/env python3
"""Plays the mod in the real game, with a core that has no network.

    smoke/run.sh client 26.4 fabric 0.20.1 [--shots FOLDER] [--mod JAR ...]
    smoke/run.sh voice 26.4 fabric 0.20.1 --mod VOICECHAT.jar
    smoke/run.sh server 26.4 fabric 0.20.1
    smoke/run.sh server 26.4 paper latest

client: one player opens a world; a second one, without any mod, joins, waits, is let in, removed and
blocked. voice: the same with the voice chat mod. server: a dedicated server starts and answers its command. Needs Docker, the JDKs in ~/.jdks,
and the jars of :mod:<target>:build and :mod:<target>:smokeJars.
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

from accounts import Accounts, account_id
from game import Box, CACHE, client_command, server_command

HERE = pathlib.Path(__file__).resolve().parent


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
    def __init__(self, test, name, loader, display, extra=(), remote=False, mods=()):
        self.test, self.name, self.display = test, name, display
        self.folder = test.work / name
        (self.folder / "mods").mkdir(parents=True, exist_ok=True)
        (self.folder / "options.txt").write_text(
            "lang:en_us\nonboardAccessibility:false\nskipMultiplayerWarning:true\njoinedFirstServer:true\n"
            "tutorialStep:none\nrenderDistance:2\nsimulationDistance:5\nmaxFps:20\nguiScale:2\npauseOnLostFocus:false\n"
            "soundCategory_master:0.0\nnarrator:0\n")
        # The loader's own first window needs better graphics than a container has.
        (self.folder / "config").mkdir(exist_ok=True)
        (self.folder / "config/fml.toml").write_text("earlyWindowControl = false\n")
        # 26.x draws with Vulkan, and only in software when told to.
        properties = test.accounts.properties() | {"renderpearl.vulkan.allowcpudevice": "1"}
        if remote:
            self.port = free_port()
            properties |= {"overlobby.smoke.port": self.port}
            mods = test.jars
        for jar in mods:
            shutil.copy(jar, self.folder / "mods")
        command = client_command(test.mc, loader, test.loader_version, self.folder, name, account_id(name),
                                 properties, list(extra))
        self.log = test.work / f"{name}.log"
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
        if len(jars) != 1:
            raise Failed(f"expected one jar in {folder}, found {jars}")
        return jars

    def host(self):
        """A player with the mod, in a new world."""
        host = Player(self, "BramblePie", self.loader, 91, remote=True)
        wait("the game starts", lambda: host.try_ask("screen"), 240)
        host.on_screen("Singleplayer", 240)
        ok("started")
        host.click("Singleplayer", 30)
        host.on_screen("Create New World", 60)
        time.sleep(1)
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

        # Open to LAN.
        host.ask("back")
        host.ask("pause")
        host.shot("pause-before")
        host.click("Friends")
        host.shot("friends-offline")
        host.click("Go online")
        host.on_screen("Friends online: ON")
        host.shot("open-to-lan")
        host.click("Ask to join: OFF")
        host.on_screen("Ask to join: ON")
        self.start_lan(host)
        host.ask("back")
        calls = wait("the core is opened", lambda: "open " in (c := host.ask("calls")) and c, 20)
        port = int(re.search(r"open (\d+)", calls).group(1))
        ok(f"shared port {port}: {calls}")
        time.sleep(2)
        host.shot("chat-address")
        answer = status(port)
        if "BramblePie" in answer or "New World" in answer or "favicon" in answer:
            raise Failed("the server list answer tells: " + answer)
        ok("server list answer: " + answer)

        # Going offline lets nobody in who was still waiting, though the world stays open to the network.
        friend = Player(self, "mossy_kay", "vanilla", 90, self.join(port))
        wait("someone waits", lambda: self.waiting(host), 240)
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go offline")
        wait("they are told", lambda: not self.waiting(host), 10)
        time.sleep(2)
        if "mossy_kay" in host.ask("players"):
            raise Failed("they came in when the host went offline")
        friend.shot("friend-went-offline")
        ok("going offline lets nobody in")
        friend.end()
        host.click("Go online")
        wait("online again", lambda: host.ask("calls").count("| open ") == 2, 10)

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
        ok(f"held {held:.1f} s, then told to ask again")
        friend.end()

        friend = Player(self, "mossy_kay", "vanilla", 93, self.join(port))
        wait("they wait again", lambda: self.waiting(host), 240)
        host.ask("back")
        time.sleep(1.5)
        host.key("y")
        friend = self.enters(host, friend, port, "they are in after the Y key")
        ok("let in by key")
        time.sleep(20)
        host.ask("pause")
        host.click("Friends")
        screen = host.on_screen("Commands: OFF")
        host.shot("friends-playing")
        host.click("Location: Automatic")
        host.shot("location")
        host.click("London")
        host.on_screen("> London <")
        host.click("Done")
        host.on_screen("Location: London")
        for problem in ("NO_INTERNET", "SERVICE_DOWN", "MOD_TOO_OLD", "FULL", "SUSPENDED", "OPEN_ELSEWHERE", "BAD_CLOCK"):
            host.ask("core problem " + problem)
            time.sleep(0.3)
        host.shot("friends-problem")
        host.ask("core newer 1.2.0")
        host.on_screen("Update available: 1.2.0")
        host.ask("core SIGN_IN")
        time.sleep(0.5)
        host.shot("friends-signin")
        host.ask("core OPEN")
        host.click("Commands: OFF")
        host.on_screen("Commands: ON")
        host.click("Remove")
        wait("removed", lambda: "mossy_kay" not in host.ask("players"), 20)
        time.sleep(1)
        friend.shot("friend-removed")
        ok("removed")
        friend.end()

        # Let in before: no question now. Then blocked, and blocked means out.
        friend = Player(self, "mossy_kay", "vanilla", 94, self.join(port))
        friend = self.enters(host, friend, port, "in without asking")
        host.on_screen("Commands: ON")
        host.click("Block")
        wait("blocked", lambda: "mossy_kay" not in host.ask("players"), 20)
        host.on_screen("Blocked (1)")
        host.click("Blocked (1)")
        host.shot("blocked")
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

        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go offline")
        wait("closed", lambda: "closeGame" in host.ask("calls"), 10)
        host.on_screen("Go online")
        host.click("Go online")
        wait("shared again from the pause menu", lambda: host.ask("calls").count("| open ") == 3, 10)
        host.ask("back")
        host.ask("pause")
        host.click("Save and Quit")
        wait("left", lambda: host.ask("calls").endswith("| close"), 30)
        ok("leaving the world closes everything")
        host.end()

    def voice(self):
        """With the voice chat mod on both sides, given with --mod."""
        host = self.host()
        host.ask("back")
        host.ask("pause")
        host.click("Friends")
        host.click("Go online")
        self.start_lan(host)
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

    def start_lan(self, host):
        host.click("Start LAN World" if "Start LAN World" in host.ask("screen") else "Apply")

    def more_commands(self, host):
        screen = host.ask("screen")
        for label in ("Allow Commands: OFF", "Allow Cheats: OFF"):
            if label in screen:
                host.click(label)

    def join(self, port):
        newer = tuple(int(n) for n in self.mc.split(".")[:2]) >= (1, 20)
        return ["--quickPlayMultiplayer", f"127.0.0.1:{port}"] if newer else ["--server", "127.0.0.1", "--port", str(port)]

    def enters(self, host, friend, port, what):
        """
        NeoForge 26.4 beta drops some players without mods at this point, also in a world that only
        the local network sees: two of its threads add or remove the same filter. They join again, as people do.
        """
        faults = ("Duplicate handler name: neoforge:vanilla_filter", "NoSuchElementException: neoforge:vanilla_filter")
        dropped = lambda: sum(host.log.read_text(errors="replace").count(fault) for fault in faults)
        for display in range(101, 106):
            before = dropped()
            wait(what, lambda: "mossy_kay" in host.ask("players") or dropped() > before, 240)
            if dropped() == before:
                return friend
            print("  note  dropped by a fault of NeoForge, joins again", flush=True)
            friend.end()
            friend = Player(self, "mossy_kay", "vanilla", display, self.join(port))
        raise Failed(what + ": dropped every time")

    def waiting(self, host, peek=False):
        """Asked through the page, as the host would look."""
        answer = host.try_ask("waiting")
        return "mossy_kay" in answer

    def refused(self, friend, host, name):
        text = re.compile(rf"Disconnecting .*{name}")
        seen = len(text.findall(host.log.read_text(errors="replace")))
        wait(f"{name} is refused", lambda: len(text.findall(host.log.read_text(errors="replace"))) > seen, 240)
        if name in host.ask("players"):
            raise Failed(f"{name} came in")
        time.sleep(1.5)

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
    parser.add_argument("side", choices=["client", "voice", "server"])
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
