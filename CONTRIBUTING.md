# Contributing

Fixes and new Minecraft versions are welcome. For anything larger, or anything that changes
[PROTOCOL.md](PROTOCOL.md), open an issue first: the other side of the protocol is the Overlobby
service, which is not in this repository, so the two have to change together.

A security problem goes to security@overlobby.com, not into an issue: [SECURITY.md](SECURITY.md).

## Layout

| Folder | What | Minecraft classes |
|---|---|---|
| `core` | Keys, files, the connections to our locations, the API, shared worlds (the gate, storage, the world's files). Its interface is `com.overlobby.core.Overlobby`, with `Worlds`, the game's side `WorldHooks`, and `JsonReader` for the JSON the game's side reads | none; only the JDK, Java 17 |
| `shared` | What the mod and the plugin have in common: who may join, the texts, the server's command, finding what runs next to the game; and the mod's parts of shared worlds that need no game (level.dat's bytes, the `overlobby:world` messages, the mod list) | none |
| `mod` | Fabric, NeoForge and Forge, one source for every version | yes |
| `plugin` | Paper and Spigot, one jar from 1.18.2 on: only their stable API | Bukkit's |
| `smoke` | Tests in the real game | |

`mod` is built once for each folder in `mod/versions`, by [Stonecutter](https://stonecutter.kikugie.dev).
A comment such as `//? if >=26.4 {` keeps the lines after it for those versions only; the lines
for the others are there too, commented out. The sources as committed are those of 26.4
(`stonecutter active` in `mod/stonecutter.gradle.kts`); leave it there.

## Commands

A JDK, 21 or newer, starts `./gradlew`. It downloads the others it needs; those in `~/.jdks` are
used if they are there.

```sh
./gradlew :core:test :shared:test           # the tests; no Minecraft needed
./gradlew :core:test -PtestJava=21          # the same on the Java of newer games
./gradlew :mod:26.4:build                   # one version of the game
./gradlew build smokeJars                   # everything, as the check on GitHub does
smoke/run.sh client 26.4 fabric 0.20.1      # plays it in the real game
```

The last one needs Docker, the JDKs 17, 21 and 25 in `~/.jdks`, and the jars of `build smokeJars`.

`smoke/run.py` says what else it can play. It starts real games and servers with accounts of its
own, and a core that has no network, so it needs no Minecraft account and reaches nothing of ours.

## Rules

- **Nothing waits on the game's thread.** Every method of `Overlobby` and `Worlds` returns at
  once, but `awaitClosed`, for when the game stops. When the game closes, `Local.exit` waits up to
  11 s on purpose: 10 s for a shared world's last save to be sent, then 1 s for the core to stop.
  Listeners are called on a thread of the core, so move to the game's thread before touching the
  game (`server.execute`, `Minecraft.execute`, Bukkit's scheduler).
- **The core has one network thread** (`Loop`), which owns nearly everything in `core.impl`, and
  shared worlds one of their own (`control` in `SharedWorlds`). What may wait (files, DNS, HTTP)
  runs elsewhere and comes back with `loop.execute`, or `onControl`.
- **No libraries.** `core` and `shared` use only the JDK, and the jars hold only our own code.
- **Everything from outside is checked.** That is what a location, the API, a player, a settings
  file or another program on the computer says. Lengths are capped before anything is allocated,
  and text is cleaned (`Text.clean`, `Words.clean`) before it is shown or logged.
- **Never log or show** a player's address, a key, a token or the sign-in link. Error messages of
  the JDK can hold addresses: log the class of an exception, not its message.
- **Only the signed list says what is dialled**: its hosts and addresses (the gate and storage of
  shared worlds too), the API, the one URL for a newer list (`Settings`), and this computer. Modrinth
  is asked only while the page of missing mods shows, for their pictures, and for the mods themselves only when
  the person presses the button. A player's game asks
  the server it was just playing on whether a moved world is open there again, as its server list
  would.
- **Every change to the game's classes is optional** (`require = 0`), so the game starts whatever
  another mod did. `Hooks` knows which are in place; what security depends on is checked there
  before a world is shared.
- **A world never learns a player's address.** A server does, as any server.
- **Texts** are in `shared/src/main/resources/com/overlobby/shared/en_us.properties`, as plain text, and in
  the files of the other languages next to it. A new or changed text changes in all of them; only what
  a server's console says stays English. Player texts go out in the player's own language (`Game.kick`).
- **Comments** say why, in short sentences.

## Tests and what is only for tests

- `core` is tested against a location, an API, a gate with its storage and a network of its own
  (`core/src/test/.../fake`).
- The `overlobby.test.*` system properties point the core at those. They count only when the file
  `overlobby-test.marker` is on the class path: add `project(path = ":core", configuration =
  "testSupport")` to a test's class path. `./gradlew :core:cli` shares a local port without the game,
  the same way.
- The build fails if a jar we ship holds that file, the smoke tests' classes or the command-line
  program (`build.gradle.kts`). Don't add a switch that a released file would read.

## Releases

Set `mod.version` in `gradle.properties`, commit, and push the tag `v` and that version. GitHub
builds every file, attests that it came from this code, and puts them in a draft release, which
we try in the real game before we publish it. The mod sites get those same files.

## Pull requests

Keep them small, say what could break, and add a test where one is possible. The check on GitHub
builds every version and runs the tests; it uses no secrets, so it runs on a fork too.

Your contribution is under the [MIT licence](LICENSE), like the rest.
