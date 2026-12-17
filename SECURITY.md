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
  memory without limit, or connect to a machine that is not ours.
- A released file that reads a setting meant for tests.

Problems in the service behind it go to the same address. Please try things only with your own
account and games, and don't overload it.

## What the mod trusts

- **Its own key**, in a file only its user can read. Whoever has the file has the address.
- **Our locations**, by the signed list in the jar, a TLS certificate for their name, and nothing
  else. A newer list counts only with our signature and a higher number. A location carries the
  play, so it can end or refuse it; it can't make the mod connect anywhere but to itself, and to
  the game and what runs next to it on this computer.
- **Our API**, by the TLS certificate of `api.overlobby.com`. A sign-in link is opened only if it
  is on `overlobby.com`.
- **Minecraft's account check.** A world or server that doesn't check accounts is not shared.
- Not the network, not a player, and not the settings files of other programs, which are read only
  to find a local port.

Nothing here depends on the code being secret.
