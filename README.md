<img src="mod/src/main/resources/overlobby.png" alt="" width="72">

# Overlobby for Minecraft

Friends join your world or server over the internet. They need no mod, and you open no ports.

![A friend in your world](.github/images/together.jpg)

- **In a world**: open it to LAN with **Friends online** on, and send your friends the address.
- **On a server**: put the file in `plugins` or `mods`, start the server, and read the address in the
  console. `/overlobby` has the rest.

| Your address, in the chat | Who is here, and what they may do |
|---|---|
| ![The address in the chat](.github/images/address.jpg) | ![The Friends screen](.github/images/friends.jpg) |

The address works for 7 days. Sign in with Discord or email and it is yours to keep.

This is the mod and the server plugin. They connect to the [Overlobby](https://overlobby.com)
service, which is not in this repository; [PROTOCOL.md](PROTOCOL.md) describes everything that
goes over the network.

## Which file

| Minecraft | Fabric | NeoForge | Forge |
|---|---|---|---|
| 26.1 to 26.4 | yes | the same file | |
| 1.21.1, 1.21.11 | yes | yes | |
| 1.18.2, 1.19.2, 1.20.1 | yes | | yes |

NeoForge for 26.4 is a beta, and so is our support for it: a friend may get disconnected while
joining, and can join again.

Paper and Spigot: one file for 1.18.2 and newer.

## Works by itself

Nothing to set up and no port to open. If it runs on your computer, it is online too:

- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat). Your friends need that mod to talk.
- On a server, [Geyser](https://geysermc.org): Bedrock players join at the same address, and
  [Floodgate](https://geysermc.org/wiki/floodgate/) lets them in without a Java account.
- On a server, a Votifier plugin: the console shows the address for vote sites.
- [BlueMap](https://bluemap.bluecolored.de) and [Dynmap](https://github.com/webbukkit/dynmap). A map shows where players are, so
  you turn it on yourself, on our website.

A server sees each player's real address, Bedrock players included, so bans by address work.

## Who can join

- Only players whose account Minecraft confirmed. A server needs `online-mode=true`.
- In a world, **Ask to join** lets you decide for each new player. It is off until you turn it on.
  A server has its whitelist.
- Nobody gets commands by joining a world. You give them to one player at a time.
- **Block** keeps someone out of all your worlds.

## On a server

`/overlobby`, for operators and the console:

| Command | What it does |
|---|---|
| `/overlobby status` | The address, what else is online, the location in use, who is blocked |
| `/overlobby link` | A link to sign in, shown in the console and written to a file. Whoever opens it owns the address, so don't share it |
| `/overlobby location [name or auto]` | Chooses the location, or shows the choice |
| `/overlobby block <player>`, `unblock <player>` | By name while they are on, or by account id |

`enabled=false` in the settings file turns it off: `plugins/Overlobby/overlobby.properties` for
the plugin, `config/overlobby.properties` for the mod on a server.

## What is sent to us

Nothing until you go online. A world goes online when you turn **Friends online** on; a server
when it starts. Then:

- The public half of a key made on your computer. It is how we know that the address is yours.
- Your system (such as Windows), and the versions of Minecraft, the loader and this mod.
- All play between your friends and your game passes through one of our locations. Minecraft encrypts it.
- Your friends' IP addresses reach our location. A server sees them too, as any server does; a world
  doesn't. With Simple Voice Chat they also reach your computer,
  with the sound. This mod never shows or logs them.
- Which of the things above run next to your game, so that we give them a port.

Who you let in or blocked stays on your computer.

[Privacy](https://overlobby.com/privacy) and [terms](https://overlobby.com/terms).

## What it keeps on your computer

| | Where |
|---|---|
| A world, Windows | `%LOCALAPPDATA%\Overlobby\minecraft` |
| A world, Mac | `~/Library/Application Support/Overlobby/minecraft` |
| A world, Linux | `~/.local/share/overlobby/minecraft` |
| The plugin | `plugins/Overlobby` |
| The mod on a server | `overlobby` and `config/overlobby.properties` in the server's folder |

In there: the key (`identity`), your address and the locations used last, the list of our
locations, who you let in and blocked (`players.txt`), and your settings. Whoever has `identity`
has your address, so keep it to yourself. Nothing is put anywhere else, and nothing is left running.

## Build it

You need a JDK, 21 or newer, and an internet connection. Gradle downloads everything else, also the
JDKs that the versions of the game need (17, 21 and 25). The first build fetches every version of
Minecraft: several GB, and a while.

```sh
./gradlew build                    # every file, and the tests
./gradlew :core:test :shared:test  # only the tests of the parts without Minecraft
./gradlew :mod:26.4:build          # one version of the game
```

| File | Where |
|---|---|
| Minecraft 26.1 and newer: one for Fabric and NeoForge | `mod/versions/*/build/libs/overlobby-<Minecraft>-<version>.jar` |
| Before 26.1: one for each loader | the same, ending in `-fabric.jar`, `-neoforge.jar` or `-forge.jar` |
| Paper and Spigot | `plugin/build/libs/overlobby-server-<version>.jar` |

[CONTRIBUTING.md](CONTRIBUTING.md) says how the code is laid out and how to change it.
Found a security problem? [SECURITY.md](SECURITY.md).

## Licence

[MIT](LICENSE). The files contain only code from this repository. NOT AN OFFICIAL MINECRAFT
PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT.
