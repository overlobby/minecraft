# Security

Write to **security@overlobby.com**. Please don't open a public issue for a security problem.

Say what you found and how to see it happen: the version of the mod, of Minecraft and of the
loader help. Give us the time to release a fix before you publish.

The newest release gets the fixes. A location can refuse versions that are too old, and then says
so in the game.

## What we would like to hear about

- Someone joins who was blocked, was not let in, or whose account Minecraft did not confirm.
- Someone gets commands in a world by joining.
- The mod shows, logs or sends a player's address where it should not, or a key, a token or the
  sign-in link.
- Someone other than the host gets the host's address or key, or takes a game over.
- Anything a location, the API, a player or a file can send that makes the mod crash, hang, use
  memory without limit, or connect to a machine that is not ours. Two such machines are asked on
  purpose: Modrinth, once the person presses the button to fetch a world's mods, and the server a
  player was just on, whether a world that moved is open there again, as the server list asks.
- A shared world, from storage or from another host, that makes the mod write outside the world's
  folder, or a mod put in the mods folder whose hash is not on the world's list.
- Someone who is not one of a shared world's hosts gets to host it, read it or roll it back.
- A released file that reads a setting meant for tests.

Problems in the service behind it go to the same address. Please try things only with your own
account and games, and don't overload it.

## What the mod trusts

- **Its own key**, in a file only its user can read. Whoever has the file has the address.
- **Our locations**, by the signed list in the jar, a TLS certificate for their name, and nothing
  else. A newer list counts only with our signature and a higher number. A location carries the
  play, so it can end or refuse it; it can't make the mod connect anywhere but to itself, and to
  the game and what runs next to it on this computer. After a player's login, play may go over a
  connection without TLS ([PROTOCOL.md](PROTOCOL.md), 3.1): Minecraft's own encryption hides it,
  and nothing of ours checks that nobody changed it on the way.
- **Our API**, by the TLS certificate of `api.overlobby.com`. A sign-in link is opened only if it
  is on `overlobby.com`.
- **The gate and storage of shared worlds**, whose names and the gate's keys are in the signed
  list, by the TLS certificate for those names. A link to storage is used only if it is to that
  name. What comes from storage is checked against its hash before it is used.
- **The other hosts of a shared world.** Whoever hosts it has full control of it while they do,
  cheats too, and the files of its players. A friend can host only once the world's owner lets them.
- **Modrinth's files, by their hash.** After the button is pressed, a mod is fetched only from
  `cdn.modrinth.com` and put in the mods folder only if its SHA-512 is on the world's mod list,
  which the owner set. It is code that runs once the game starts again.
- **Minecraft's account check.** A world or server that doesn't check accounts is not shared.
- Not the network, not a player, and not the settings files of other programs, which are read only
  to find a local port.

Nothing here depends on the code being secret.
