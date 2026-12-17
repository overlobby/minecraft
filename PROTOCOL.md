# Protocol

What the mod and our locations ("PoPs": the servers that players connect to) say to
each other, and what the mod asks the API. Version 1. Needs Java 17 (Minecraft 1.18 or
newer). The other side of all of this is the Overlobby service, which is not in this
repository; this file is the contract between the two.

Integers are big-endian. `str8` is a u8 length and that many bytes of UTF-8. A reader
ignores bytes after the fields it knows, so fields can be added at the end. Limits are
checked before anything is allocated.

"The agent" below is the Overlobby host app, [`overlobby/agent`](https://github.com/overlobby/agent).
The mod uses its packet format for UDP and its rules for choosing locations, and the
files named are in its `crates/proto` and `crates/agent`.

## 1. Keys

The mod has one X25519 key pair, made on first use and kept in a file only its user
can read. A player's games share one per user of the computer, whatever their folder; a
server has its own, in its folder. It is the mod's identity.

A proof is `HMAC-SHA256(S, context || ...)`, where `S` is the X25519 shared secret
of the mod's key and a one-use key of the other side. An all-zero `S` is refused.

## 2. Control connection

TLS 1.2 or 1.3 to the location's `https_host` from the signed list (`host` or
`host:port`, 443 if none), ordinary certificate check, ALPN `ovmod/1`. The mod holds one to each of its two locations.

A frame is `u16 length` (of what follows, 1 to 4096), `u8 type`, body. Unknown types
are ignored. The first frame comes from the PoP.

| Type | Name | From | Body |
|---|---|---|---|
| 0x01 | HELLO | PoP | u8 version (1), u16 pop id, 32 one-use public key, 32 nonce |
| 0x02 | AUTH | mod | see below |
| 0x03 | WELCOME | PoP | str8 newest mod version ("" unknown), then the body of SESSION |
| 0x04 | REFUSED | PoP | u8 code, then the PoP closes |
| 0x05 | PING | both | u64 nonce |
| 0x06 | PONG | both | u64 nonce |
| 0x07 | ROLE | mod | u8 role, u64 epoch |
| 0x08 | GAMES | PoP | u8 count, then games; sent after WELCOME and whenever it changes |
| 0x09 | STATE | mod | u8 open (0 or 1), u8 flags: bit 0 = say in OPEN where players come from. Only a server asks |
| 0x0A | OPEN | PoP | 16 id, u64 game, str8 what: "" for the game, else the profile of what runs next to it; if asked: u8 family (4 or 6), address, u16 port of the player |
| 0x0B | OPEN_FAILED | mod | 16 id, u8 reason (1 world closed, 2 busy, 3 error) |
| 0x0D | SESSION | PoP | u64 session id, 16 session key, u16 inner MTU, 4 IPv4 address, u16 port: for UDP |
| 0x0E | NEW_SESSION | mod | empty: asks for SESSION |
| 0x0C | BYE | both | u8 reason (1 closing, 2 draining, 3 replaced by a newer connection, 4 key removed) |

AUTH: 32 public key, u8 role (1 in use, 2 backup), u64 epoch, u8 kind (1 world, 2
server), str8 mod version, str8 game (its profile, `minecraft-java`), str8 version of the
game, str8 loader, 32 proof. Proof
context: `"overlobby mod auth v1"`, u16 pop id, the one-use key, the nonce, then
every byte of the AUTH body before the proof.

A game in GAMES: u64 id, str8 address, u16 port that players type after it (0: none, as for
Minecraft), str8 profile, u8 state (1 ready, 2 suspended,
3 guest address ended), u8 count of extra ports, each: str8 profile, u8
transport (6 TCP, 17 UDP), u16 public port.

REFUSED codes: 1 key not known here (a new key takes up to 10 seconds: try again
every 2), 2 mod too old, 3 full (try another location), 4 draining (the same), 5
account suspended, 6 bad proof or message.

- A side that has sent nothing for 1 second sends PING, and the mod at least every 2
  seconds. 5 seconds without any frame: the connection is dead. PING to PONG is the
  round trip.
- A new epoch is the larger of the old one plus 1 and Unix milliseconds. A second
  connection with the same key replaces the first at that PoP.
- Before the first STATE the world counts as closed. Closed or no mod: players read that the server isn't running.
- AUTH within 5 seconds of HELLO, or the PoP closes.

## 3. Data connection

One per player. On OPEN the mod connects to the PoP that sent it: same host and
port, TLS, ALPN `ovmod-data/1`, and to the game on 127.0.0.1, or to what OPEN names
(`minecraft-bedrock`, `votifier`, `bluemap`, `dynmap`), where that listens on this computer. It first sends 48
bytes: the id from OPEN, then a proof with the `S` of that control connection,
context `"overlobby mod data v1"`, the id. After that the connection carries the
player's bytes unchanged, from the first byte of their handshake, both ways; a half-close is passed on.

An id works once, for 5 seconds, at the PoP that gave it, and dies with its control
connection. A mod in a
world never learns a player's address. A server does, as any server: it needs it for bans. At most 200 players at once, and 8 with a guest
address; the PoP enforces both and tells the rest that the server is full. Connections
to what runs next to the game take none of these places: 64 at once to the map, 16 from one
address, and 32 at once to all else, 8 from one address. The mod itself opens at most 128 of both.
A Bedrock player plays over UDP. They can't join while that many Bedrock players are on through the
location they come through.

The PoP reads what goes to Bedrock's join, to the vote plugin (nothing passes before its
`VOTIFIER ` greeting) and to the map (which can't answer a Bedrock join), so no answer can give
out the host's address.

## 4. UDP, for voice chat and Bedrock players

WELCOME gives a UDP session of the kind the agent has. A session id of 0 means no UDP
here. The packets are those of the agent's `crates/proto`: `envelope.rs`, `mac.rs`,
`seq.rs`, `replay.rs`, `control/mod.rs`, to the address and port in WELCOME or SESSION.
The mod sends only to an address that the signed list has for that location.

- The game is reachable while the control connection is up, whatever UDP does. When
  that connection ends, the PoP deletes the session.
- Envelope version 1, kind 4, pop 0, lane 0, a counter from 1 per session,
  SipHash-2-4 over the whole datagram with the MAC field zero. The mod sends
  `Keepalive` (type 0x03: u8 flags, bit 0 = in use; u64 epoch as in the last ROLE;
  u64 own clock in microseconds; u32 round trip in microseconds; u16 loss per mille)
  at once, then every 250 ms in use and every second as backup, from one socket per
  session. The first one confirms the session and tells the PoP the mod's address.
- It accepts lanes 0 and 1, with a replay window each, and ignores every control
  message but `KeepaliveAck` and `Close`. It sends no `StatusReport`, MTU probe or
  rekey.
- UDP works while a `KeepaliveAck` without the unconfirmed flag arrived in the last 5
  seconds. After 5 seconds without one the mod sends NEW_SESSION, at most every 15
  seconds. SESSION replaces the old one.
- `ToAgent` carries one IPv4/UDP packet to a public extra port of a game in GAMES. The
  mod hands its payload to what that port is for, on this computer, with one socket per
  player address and port, dropped after 60 idle seconds, 256 at most for each of them. For one
  more, the oldest that never got an answer goes.
- On a server, a Bedrock player gets a local address of their own from 127.88.0.0/16, the
  same for joining and playing, and for a minute after: Geyser has limits for each address, and tells the
  server nothing but the address. The mod then tells the server whose it is. On a Mac, which has
  only 127.0.0.1, they share that one.
- An answer goes back as `FromAgent`: a new IPv4/UDP packet, 20-byte header, no
  fragments, TTL 64, both checksums computed, source and destination swapped, no
  larger than the inner MTU, on the session it came in on. Only to an address and
  port that sent to it within 60 seconds.
- Any other inner packet is dropped. The mod never logs or shows a player's address.
- No UDP at all: everything but voice chat and Bedrock works, and the panel says so.

## 5. Choosing locations

The same rules and numbers as `linkmgr.rs` and `measure.rs` of the agent:

- `Ping`/`Pong` over UDP 7844, three per location, 300 ms apart, 1 s wait; score is
  the round trip plus 10 ms per percent lost. None answers: TCP connect time.
- Two connections, in different sites. Measured again every 5 minutes; every 30
  seconds, doubling, while one didn't answer.
- Move only to one clearly better (candidate × 1.25 + 5 ms < current) for 60
  seconds, and up for 60. Replace a lost one after 15 to 20 seconds.
- Locations of one site within 5 ms of each other: one at random, once per new
  connection. Full and draining rank last.
- The host may force one. The other stays automatic and takes over while the forced
  one can't be reached.
- Last time's two are used at once at the next start.
- Data connections stay on the old location until they end.

The list is the signed PoP list (`poplist.rs`): one in the jar, newer ones from
`GET https://<https_host>/v1/poplist`, accepted only with a higher serial and a
valid signature by our Ed25519 list key, which is in the jar too. The file is the body,
then 64 bytes of signature over `"overlobby-poplist-v1\n"` and the body. The mod asks up
to three locations a minute after it went online, then every 6 hours, and keeps the
newest list in a file.

While no location can be reached for 30 seconds, the same file is asked for at
`https://dl.overlobby.com/poplist.signed`, then after 2 minutes, 4, 8, up to every 30,
and accepted on the same terms. So a mod of any age finds locations that have all moved.

The mod dials nothing but the hosts and addresses of that list, that one URL, the API
below, and this computer.

## 6. API

`https://api.overlobby.com/agent/v1/mod`, JSON. Errors are
`{"error":{"code","message"}}`.

| Call | Body | Answer |
|---|---|---|
| `POST /challenge` | `{public_key}` | `{challenge_id, server_key, nonce, expires_in}` |
| `POST /session` | `{challenge_id, proof, kind, device_name, os, mod_version, game, game_version, loader}` | `{token, expires_in}` |
| `GET /me` | | `{status, address, guest_until, account, extras, page, paused}` |
| `POST /guest` | `{}` | as `/me`; `sign_in_required` at a limit or when switched off |
| `POST /extras` | `{profiles}` | as `/me`; gives the game a port for each that has none |
| `POST /link` | `{}` | `{url, expires_in}`: the mod opens it in the browser |

- Proof context: `"overlobby mod api v1"`, u16 length and bytes of the challenge id,
  the 32-byte nonce, then one SHA-256 over `kind` (`"world"` or `"server"`),
  `device_name`, `os`, `mod_version`, `game` (`"minecraft-java"`), `game_version`, `loader`,
  each as u16 length and UTF-8 bytes. Keys, nonce and proof are base64. A challenge works once,
  for 60 seconds.
- The token is sent as `Authorization: Bearer`, lives 15 minutes and is kept in
  memory only.
- `status`: `none`, `guest`, `ended` (guest address past its 7 days) or `account`.
  `extras`: `[{profile, port}]`; profiles are `simple-voice-chat`, `minecraft-bedrock`
  (joined at the game's own address, whatever its port) and `votifier`. `page`: `{profile, url}` of
  the live map, or null until the owner turns it on on the website. `paused`: the game is off on the website, or the
  plan has no room for it, so locations don't have it and GAMES is empty. With
  `account` and no address, the game was deleted: `/guest` makes a new one.
- After `/link`, `/me` every 3 seconds until `status` is `account` or the link ends.
  The mod opens the URL only if it is `https` at `overlobby.com` or a name below it.
  The URL is in no log. Only a server shows it, in its console and in a file only its user can read,
  after `/overlobby link`.
- `address` is a hostname or null, `guest_until` Unix seconds or null, `account` a
  display name or null, never an email.
- Codes: `sign_in_required` (403), `unauthenticated` (401: get a new token),
  `rate_limited`, `at_capacity`, `limit_reached`, `account_suspended`, and for `/link`
  `conflict`: signed in already.
