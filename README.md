<img src="mod/src/main/resources/overlobby.png" alt="" width="72">

# Overlobby for Minecraft

Friends join your world or server over the internet. They need no mod, and you open no ports.

![A friend in your world](.github/images/together.jpg)

- **In a world**: press Esc, **Friends**, then **Go online**. The address is copied: send it to your friends.
- **On a server**: put the file in `plugins` or `mods`, start the server, and read the address in the
  console. `/overlobby` has the rest.

| Your address, in the chat | Who can join, and who can open it |
|---|---|
| ![The address in the chat](.github/images/address.jpg) | ![The Friends screen](.github/images/friends.jpg) |

The address works for 7 days, and 30 more each time a friend joins. Sign in with Discord or email and it is yours for good.

This is the mod and the server plugin. They connect to the [Overlobby](https://overlobby.com)
service, which is not in this repository; [PROTOCOL.md](PROTOCOL.md) describes everything that
goes over the network.

## Which file

| Minecraft | Fabric | NeoForge | Forge |
|---|---|---|---|
| 26.1 to 26.4 | yes | the same file | |
| 1.21.1, 1.21.11 | yes | yes | |
| 1.18.2, 1.19.2, 1.20.1 | yes | | yes |

NeoForge for 26.4 is a beta, and so is our support for it.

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
- **Go online** opens the world to your local network too, with the world's own game mode. **Go offline**, in
  Settings, closes both. Before Minecraft 26.2, open the world again after that to play over the local
  network only. A world you opened with the game's own Open to LAN screen stays open there; that screen
  has a **Friends online** switch as well.
- Nobody gets commands by joining a world. You give them to one player at a time.
- You can play your own world from another computer, with the same account (Minecraft 26.4). Leave it
  online at home and join at its address: the game at home steps out and keeps the world open, and you
  go on with what you had. **Play here** takes you back.
- **Block** keeps someone out of all your worlds.

## The Friends screen

The logo beside your world's name is green while friends can join. **Copy invite** copies a link and the address,
to paste in any chat; click the address to copy only that. Click a head or a name for the rest: Co-host, Kick,
Block and commands. **Settings** has Ask to join, Location, Add a co-host, Rewind, who is blocked, and Go offline.
**Post in Discord** tells a channel you choose when your world is open.

The mod speaks the language Minecraft is set to: English, French, German, Japanese, Korean, Polish, Brazilian Portuguese or
Spanish. Any other reads English.

When a friend can't get in, a note says why: another version of Minecraft, an account it couldn't
confirm, or missing mods.

## Co-hosts

A **co-host** is a friend you trust, who can open your world when you're away. They can do anything in it,
even cheat. Friends who only join never need this.

| | A friend who joins | A co-host |
|---|---|---|
| Can | Play when somebody has the world open | Also open it when you're away |
| Needs | Nothing | This mod, an account and the world's mods. Minecraft 1.21 or newer |

It is for a world from **Singleplayer**, not a server. The world is online and you have an account: with the
first co-host the mod asks, and signs you in if needed. We then keep a copy of the world, so co-hosts can open
it, and you can rewind it. Its address stays the same, and works whoever hosts. Friends already in the world
stay in. Co-hosts have a key on the Friends screen from then on, also when they are away.

Co-hosts are free. How large the world may be, how many worlds can have them and how long we keep one
that nobody plays depend on your [plan](https://overlobby.com/pricing).

- **Add a co-host**, in Settings, copies a link to send to one friend. It works once, for 7 days.
- Is a friend playing? Click their head and turn **Co-host** on: their game asks them. Without the mod,
  you get a link to send them.
- To take it back, turn **Co-host** off there. **Make owner** is there too.
- The world stays in **Singleplayer**. It says who is hosting now: choosing it joins them, or opens
  it on your computer when nobody is on.
- A co-host finds it in their **Singleplayer** list once their game is signed in: the
  list has **Sign in** until it is. It downloads the first time they open it.
- **Ask to join** and **Block** in a world with co-hosts are kept with the world, so they hold whoever
  hosts it. Adding the first co-host, or removing them all, keeps out whoever was kept out before.
- **Save and quit** saves the world first. If a co-host is still in it, it moves to
  their game. Players with our mod, or on Minecraft 1.20.5 and newer, go with it; the others are
  asked to join again. If nobody there can host, the mod says so and the world closes.
- Your waypoints in Xaero's Minimap come along, whoever hosts. The parts of its world map you have
  seen don't: that map is one for when you host and one for when you join.
- **Rewind** takes the world, or one player, back to an earlier save. "Before a rewind" undoes one.
- **Settings** shows how large the world is and how large it may be. At the limit, saving stops;
  the Friends screen says so from 80% on.
- **Free up space**, offered from then on to the owner while they host: takes out land that players only passed by.
  Minecraft makes it again when somebody goes back. Land where somebody spent a minute stays, and so does
  what players left behind, such as a chest or a pet, with the land around it. So does land that the
  world's seed doesn't make, as in a map somebody built. The mod shows what goes on a map first.
- **Remove co-hosts**, in Settings: nobody else can open it, and we delete our copy after 30 days. Your
  world stays open, and on your computer. The address is your game's again, unless your game has another one
  by then. With a co-host again, the world takes the address your game is online at.

Everyone who can host needs the world's mods, even to join it. When they lack some, the mod says
which, and can fetch them from Modrinth. To host, Minecraft, the loader and every mod must be the same as the
world's. Only Fabric's own version may differ, and well-known mods that only change what you see, such as
Sodium or JourneyMap. Friends without the host's Xaero's Minimap or World Map get in on
Minecraft 1.21 and newer, unless another of the host's mods adds effects after them. Players who
can't host join as they would without our mod, whatever mods they have. If the loader refuses one who has our mod,
it shows which mods they lack, from Minecraft 1.21 on. A mod that isn't on Modrinth is downloaded from
CurseForge by hand, and dropped on the game.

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

Nothing until you go online or sign in. A world goes online when you press **Go online**, or turn
**Friends online** on. Once a friend has joined it, it goes online each time you open it, until you press
**Go offline**. A server when it starts. Then:

- The public half of a key made on your computer. It is how we know that the address is yours.
- Your system (such as Windows), and the versions of Minecraft, the loader and this mod.
- All play between your friends and your game passes through one of our locations. Minecraft encrypts it.
- Your friends' IP addresses reach our location. A server sees them too, as any server does; a world
  doesn't. With Simple Voice Chat they also reach your computer,
  with the sound. This mod never shows or logs them.
- Which of the things above run next to your game, so that we give them a port.
- When a player drops out before they have played for 30 seconds: how far they got, and why, as the
  name of the game's own text.
- When your game was online and didn't close properly: that it was killed or crashed, and whether the crash was in
  this mod. Not the crash report.
- When you press **Send** on a bug report: what you wrote, which of our screens you were on and what you pressed there,
  your versions, your mods, and the lines this mod wrote into the game's log. After a crash in this mod also the crash
  report, if you say so. User names in folders, IP addresses and sign-in tokens are taken out. We delete it after 90 days.
- Signed in: the id of the Minecraft account your game uses, each time it asks for your shared
  worlds, so that the worlds you can host know you when you're in them.
- When a world has co-hosts: its name and size, its files as the game saves them (the players'
  files included), and the mods it runs, each with its version and a hash of its file.

Who you let in or blocked stays on your computer. In a world with co-hosts it is also kept with the
world, by account id.

When a world needs mods you lack, the hashes of those mods go to [Modrinth](https://modrinth.com), which has their
pictures. If you press **Get mods**, the files come from there too. **Open CurseForge** opens your browser. Nothing
goes to either otherwise.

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
locations, who you let in and blocked (`players.txt`), your settings, which worlds go online
by themselves, and, while you're online, `running` with the folder of your game; `asked` names the crash report we asked you about last. Whoever has `identity` has your address, so keep it to yourself.

Worlds with co-hosts add these:

| | Where |
|---|---|
| Your co-hosted worlds, and whether you're signed in | `worlds/worlds.json` and `worlds/account` in the folder above |
| What a world hasn't sent yet, which can be several GB, what it is downloading, who may join, and where it stands | `worlds/<id>/` there: `outbox`, `download`, `access.json`, `world.properties` and the rest |
| The worlds | Minecraft's `saves` folder, as other worlds. One you can host but never opened has a small folder there that names it. `.overlobby-shared-worlds.properties` says which folder is which world |
| Mods you fetched for a world with **Get mods** | Minecraft's `mods` folder. Another version of the same mod is renamed to end in `.jar.disabled` |

Nothing is left running.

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
