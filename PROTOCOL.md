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
`host:port`, 443 if none), ordinary certificate check, ALPN `ovmod/1`. The mod holds one to the location
it has in use, the link, and to others while they have players for it (2.1).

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
| 0x09 | STATE | mod | u8 open (0 or 1), u8 flags: bit 0 = say in OPEN and JOIN where players come from, which only a server asks; bit 1 = takes JOIN; bit 2 = takes COME |
| 0x0A | OPEN | PoP | 16 id, u64 game, str8 what: "" for the game, else the profile of what runs next to it; if asked: u8 family (4 or 6), address, u16 port of the player |
| 0x0B | OPEN_FAILED | mod | 16 id of an OPEN or JOIN, u8 reason (1 world closed, 2 busy, 3 error) |
| 0x0D | SESSION | PoP | u64 session id, 16 session key, u16 inner MTU, 4 IPv4 address, u16 port: for UDP |
| 0x0E | NEW_SESSION | mod | empty: asks for SESSION |
| 0x0C | BYE | both | u8 reason (1 closing, 2 draining, 3 replaced by a newer connection, 4 key removed) |
| 0x0F | HOST | mod | u64 game, u16 length, permission (11.1): this link hosts that shared world |
| 0x10 | HOSTING | PoP | u64 game, u64 term, u8 result; the answer to HOST, and sent again whenever the result changes (12) |
| 0x11 | UNHOST | mod | u64 game: this link no longer hosts it |
| 0x12 | JOIN | PoP | 16 id, u64 game; if asked: u8 family (4 or 6), address, u16 port of the player (3.1) |
| 0x13 | LOGIN | both | 16 id, u8 flags: bit 0 = last, only from the PoP, the others 0 and ignored; then bytes of the login, to the end of the frame |
| 0x14 | LOGIN_END | both | 16 id: this login is over; from the mod also u8 why (3.1) |
| 0x15 | TURNED_AWAY | mod | u8 why: the mod did not let somebody in, see below |
| 0x16 | COME | PoP | u16 id of another PoP, which has players for this mod (2.1) |
| 0x17 | SETTINGS | PoP | u8 count, then each: u8 number, u32 value (2.2); sent after WELCOME and whenever one changes |
| 0x18 | LEFT | mod | 16 id of an OPEN or JOIN, u8 how far, str8 name of a text: why the connection of a player ended, see below |
| 0x19 | LAST_RUN | mod | u8 how: the last game that was online did not close, see below |

AUTH: 32 public key, u8 role (1 in use, 2 backup, 3 visit), u64 epoch, u8 kind (1 world, 2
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

TURNED_AWAY is only for counting: which player it was is not said, and nothing follows from it. The
mod sends it on the connection in use, for players who came through a location, at most 10 a second.
Reasons: 1 blocked, 2 the host didn't answer, 3 too many wait for the host's answer, 4 this account
waits already, 5 Minecraft didn't confirm the account, 6 it is the account the host plays with, 7 the
world is no longer shared, 8 the world takes no players yet.

LEFT is only for counting too. The mod sends it once for a player whose connection ended before they
were in the world for 30 seconds, within 10 seconds of its end, on the connection their OPEN or JOIN
came on. It shares the limit of 10 a second with TURNED_AWAY. How far they were: 1 the first packet
(another version of the game, or a loader they lack), 2 login, 3 the comparison of mods, 4 the world.
The name is that of the game's text the connection ended with, such as
`multiplayer.disconnect.incompatible`, at most 64 of `A-Z a-z 0-9 . _ -`; the mod's own answers start
with `overlobby.`. It is empty for any other text. The text itself is never sent, as it can say who
somebody is.

LAST_RUN is only for counting as well. The mod sends it once, after the first WELCOME of a run, if the last
game that was online with this key went without closing: 1 no more is known (it was killed, or the computer
went off), 2 there is a crash report, 3 the error in it passed through the mod's own code. Nothing of the
report is sent.

- A side that has sent nothing for 1 second sends PING, and the mod at least every 2
  seconds. 5 seconds (2.2) without any frame: the connection is dead. PING to PONG is the
  round trip.
- A new epoch is the larger of the old one plus 1 and Unix milliseconds. A second
  connection with the same key replaces the first at that PoP; a visit replaces only a visit.
- Before the first STATE the world counts as closed. Closed or no mod: players read that the server isn't running.
- AUTH within 5 seconds of HELLO, or the PoP closes.

### 2.1 Visits

Players come in at the PoP nearest to them, which may not be the one the mod has in use. So that they
don't go through both, the mod connects there too.

- The PoP where somebody logs in has the one in use send COME. The mod then makes a control connection
  to that PoP with role 3: a visit. Its host and port come from the signed list; an id that is not in it
  is ignored, and so is one the mod is connected or connecting to.
- WELCOME has a session id of 0: voice chat and Bedrock (4) use the link in use. SETTINGS and
  GAMES follow. The mod sends STATE at once, and only from then on the PoP uses the visit. OPEN, JOIN and
  all that follows from them are as on a link. A mod sends no ROLE and no HOST on it; while it hosts a
  shared world on its link, the world's game is in the visit's GAMES.
- A login waits up to 2.5 seconds for the mod to come. If it doesn't, or if the way over the visit is
  clearly longer than the one through the PoP in use, the player goes through both.
- The mod ends a visit after 10 minutes without a player, or when it has a link to that PoP. It
  makes at most 32, and none again by itself: the next COME does. A visit goes on while the PoP in use
  is lost.
- While the world is closed the mod ignores COME. An older mod doesn't say bit 2 of STATE and gets no COME.

### 2.2 Settings

What we can change about how mods connect, without a new version of the mod. A value out of bounds counts
as the nearest one within, an unknown number is ignored, and the mod keeps the last ones in a file. Until
it was told any, it goes by the built-in ones.

| Number | Built in | Bounds | |
|---|---|---|---|
| 1 | 1 | 1 to 2 | links: with 2, one is a backup |
| 2 | 5,000 | 3,000 to 15,000 | ms without any frame until a control connection is dead |
| 3 | 200 | 8 to 500 | players at once |
| 4 | 1,048,576 | 262,144 to 2,097,152 | login bytes from the game (3.1) |

## 3. Data connection

One per player. On OPEN the mod connects to the PoP that sent it: same host and
port, TLS, ALPN `ovmod-data/1`, and to the game on 127.0.0.1, or to what OPEN names
(`minecraft-bedrock`, `votifier`, `bluemap`, `dynmap`), where that listens on this computer. It first sends 48
bytes: the id from OPEN, then a proof with the `S` of that control connection,
context `"overlobby mod data v1"`, the id. After that the connection carries the
player's bytes unchanged, from the first byte of their handshake, both ways; a half-close is passed on.

An id works once, for 5 seconds, at the PoP that gave it, and dies with its control
connection. A mod in a
world never learns a player's address. A server does, as any server: it needs it for bans. The PoP
tells only a mod whose AUTH said that it is in a server, and never about a shared world. At most 200 players (2.2) at once, and 8 with a guest
address; the PoP enforces both and tells the rest that the server is full. Connections
to what runs next to the game take none of these places: 64 at once to the map, 16 from one
address, and 32 at once to all else, 8 from one address. The mod itself opens at most 128 of both.
A Bedrock player plays over UDP. They can't join while that many Bedrock players are on through the
location they come through.

The PoP reads what goes to Bedrock's join, to the vote plugin (nothing passes before its
`VOTIFIER ` greeting) and to the map (which can't answer a Bedrock join), so no answer can give
out the host's address.

### 3.1 Plain connection

A player of the game itself can also come by JOIN, to a mod whose last STATE had bit 1. The
login goes over the control connection, and what follows it, which Minecraft encrypts, over a TCP
connection without TLS.

1. On JOIN the mod connects to the game on 127.0.0.1 and, at the same time, to the host and port
   of the control connection that JOIN came on. There it first sends 52 bytes: `0x00 0x4F 0x56 0x44`
   (`"\0OVD"`), the id from JOIN, then a proof with the `S` of that control connection, context
   `"overlobby mod plain v1"`, the id. TLS starts with 0x16, so the first byte tells the two apart.
   The mod sends nothing else there before step 3.
2. The player's bytes, from the first byte of their handshake, come in LOGIN, and what the game
   sends goes back in LOGIN. The PoP sets `last` on the frame that ends the last packet the player
   sends unencrypted, and only once it has the plain connection.
3. `last` ends LOGIN, both ways. Before the mod writes those bytes to the game, it reads what the
   game has sent. If there is anything, it is not encrypted, so it still goes in LOGIN and never to
   the plain connection; but the player decrypts since their last packet and could not read it, so
   LOGIN_END follows and the login is over. The PoP cuts a player off for whom LOGIN comes after
   `last`.
4. All that the mod reads from the game after it has written the `last` bytes goes to the plain
   connection, and only from the first such byte on does the mod give the game what comes over the
   plain connection. Until then it reads that one only to see its end: the player left, and the mod
   closes both. The first byte from the game is one of two things, which the mod can't tell apart:
   - The game's answer to the `last` bytes. It is encrypted, and the game has decrypted what it gets
     since before it sent it.
   - Something the game sent at that very moment, before it had read them. While a game waits for
     that packet, all it has to say is why it sends the player away (its time for a login is up, it
     stops). This is not encrypted, so someone on the way could read it; the player can't. The game
     then closes the connection and takes nothing more from it.

   So nothing that comes over the plain connection is taken by a game for something unencrypted, as
   long as the game says nothing else while it waits. From then on the plain connection carries bytes
   unchanged both ways; a half-close is passed on, and the end of the connection (FIN) is a normal end.

- An id from JOIN works only on a plain connection, and one from OPEN only on TLS. Otherwise the
  rules for ids, places and the player's address are those above.
- Limits: the plain connection and the one to the game within 5 seconds of JOIN, `last` within 30,
  and for each id 32 KiB of login bytes from the player and 1 MiB (2.2) from the game. A frame has room for
  4,078 of them; more are split. A game says that much only if it does not ask for encryption: it asks
  nobody who has the name of a world's own host, and Forge before Minecraft 1.20.2 sends its list of
  mods and its registries before anyone is let in. Mods up to 1.1.1 end a login after 32 KiB from the
  game too.
- After a login that ended while the game had spoken and not asked for encryption, the PoP sends that
  mod's players of the same Minecraft version by OPEN.
- If the mod can't take the player, it answers OPEN_FAILED, as to OPEN: the world is closed, all
  places are taken, or the game can't be reached. That ends the login; no LOGIN_END follows.
- Anything else that goes wrong before `last` was written, a limit included, or the game ending the
  connection: LOGIN_END. LOGIN frames sent before it still count, so the player reads why the game
  sent them away. Whoever sends or gets it drops the id and closes its connections; it is not
  answered. LOGIN and LOGIN_END for an unknown id are ignored. Why, from the mod: 1 too many bytes, 2
  not done in time, 3 the game ended the connection, 4 no plain connection, 5 too much waits to be
  sent, 6 the game spoke when the last bytes had come. Mods up to 1.1.1 don't say.
- A login that can't go on because too much waits to be sent ends alone, not the control connection.
- When the mod could not make 3 plain connections in a row (refused, reset or too slow), it sends
  STATE without bit 1, and with it again on its next control connection. A JOIN that was on its way
  is still handled.
- Logins end with their control connection. After the `last` bytes were written the player stays, as
  with a data connection.
- If the game sends nothing for 60 seconds after the `last` bytes, or ends the connection without a
  byte, the mod closes both.
- The mod sets TCP_NODELAY and SO_KEEPALIVE on the plain connection.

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

The same rules and numbers as `linkmgr.rs` and `measure.rs` of the agent, except that the mod keeps
one link unless it is told to keep two (2.2):

- `Ping`/`Pong` over UDP 7844, ten per location, 100 ms apart, 1 s wait; score is
  the middle round trip plus the square of the percentage lost / 20, in ms: 5 for one lost,
  125 for half of them. None answers: TCP connect time.
- Measured again every 5 minutes; every 30
  seconds, doubling, while one didn't answer.
- Move only to one clearly better for 60 seconds, and up for 60: the average of its
  connection's last 30 pings, plus a quarter of their quickest and 5 ms, is below the average of
  the one in use. A ping counts for at most 500 ms over the quickest.
- One link: when it is lost, refused as full, or drains, another location at once (within a second); those
  that failed wait a minute, and once all did, the waits grow to 30 seconds. A better location gets a
  second connection, for at most 2.5 minutes, until it is in use; then the old one ends after 5 seconds.
- Two links, in different sites: replace a lost one after 15 to 20 seconds. At the first start the
  closest is waited for until 3 seconds after another is up.
- A refusal for the key (1, 2, 5) is not taken to another location.
- Locations of one site within 5 ms of each other: one at random, once per new
  connection. Full and draining rank last.
- The host may force one. Others take over while the forced one can't be reached.
- Last time's are used at once at the next start.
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
below, and this computer. The gate and storage of shared worlds (8) are hosts of that list.
Besides these, only when a person presses the button to match a world's mods (13.7):
`https://api.modrinth.com` and `https://cdn.modrinth.com`.

## 6. API

`https://api.overlobby.com/agent/v1/mod`, JSON. Errors are
`{"error":{"code","message","details"?}}`; `details` holds a code's fields where it has any.

| Call | Body | Answer |
|---|---|---|
| `POST /challenge` | `{public_key}` | `{challenge_id, server_key, nonce, expires_in}` |
| `POST /session` | `{challenge_id, proof, kind, device_name, os, mod_version, game, game_version, loader}` | `{token, expires_in}` |
| `GET /me` | | `{status, address, guest_until, account, extras, page, paused, settings, links}` |
| `POST /guest` | `{}` | as `/me`; `sign_in_required` at a limit or when switched off |
| `POST /extras` | `{profiles}` | as `/me`; gives the game a port for each that has none |
| `POST /link` | `{then?}` | `{url, expires_in}`: the mod opens it in the browser. `then: "discord"`: once signed in, the website goes on to posting the game in Discord |

- A bug report is `POST https://api.overlobby.com/agent/v1/bug-reports`, beside these calls and without a
  token, only when a person presses Send: `{public_key, agent_version, os, page, message, data, logs: [{name, text}]}`,
  at most 1 MiB, answered `{id}`. `agent_version` is `Minecraft mod ` and the version, `message` 1 to 2000
  UTF-16 units, `data` what we need to know of the game and its mods, `logs` at most 4.
- Proof context: `"overlobby mod api v1"`, u16 length and bytes of the challenge id,
  the 32-byte nonce, then one SHA-256 over `kind` (`"world"` or `"server"`),
  `device_name`, `os`, `mod_version`, `game` (`"minecraft-java"`), `game_version`, `loader`,
  each as u16 length and UTF-8 bytes. Keys, nonce and proof are base64. A challenge works once,
  for 60 seconds.
- The token is sent as `Authorization: Bearer`, lives 15 minutes and is kept in
  memory only.
- `status`: `none`, `guest`, `ended` (guest address past `guest_until`: 7 days after it was made, or 30 after a friend last played) or `account`.
  `extras`: `[{profile, port}]`; profiles are `simple-voice-chat`, `minecraft-bedrock`
  (joined at the game's own address, whatever its port) and `votifier`. `page`: `{profile, url}` of
  the live map, or null until the owner turns it on on the website. `paused`: the game is off on the website, or the
  plan has no room for it, so locations don't have it and GAMES is empty. With
  `account` and no address, there is no game for this computer: it was deleted, or it became a
  shared world's (`POST /worlds`). `/guest` makes a new one; the mod asks for it only when it goes
  online with a world that is not shared.
- `settings`, where it is there: `{player_mods, free_up_space, ultra_world_bytes}`. `player_mods`: ids, at
  most 200, of mods that only their player notices, besides those the mod knows (13.7). `free_up_space`:
  whether the owner of a shared world is offered to take unused land out of it. `ultra_world_bytes`: how large a
  world may be with our paid plan, or null. The mod keeps the last answer in a file. This never comes from a location.
- `links`: `{invite_url, discord_url, powered_by}`, or null without a game. `invite_url`: the page where friends
  join, for "Copy invite". `discord_url`: where the owner sets up its posts in Discord, or null. `powered_by`:
  whether friends read "Powered by overlobby.com" in the server list and as the host closes the world. The mod
  takes only `https` links, at `overlobby.com` or a name below it; for `invite_url` also at a name that begins `join.`.
- After `/link`, `/me` every 3 seconds until `status` is `account` or the link ends.
  The mod opens the URL only if it is `https` at `overlobby.com` or a name below it.
  The URL is in no log. Only a server shows it, in its console and in a file only its user can read,
  after `/overlobby link`.
- `address` is a hostname or null, `guest_until` Unix seconds or null, `account` a
  display name or null, never an email.
- Codes: `sign_in_required` (403), `unauthenticated` (401: get a new token),
  `rate_limited`, `at_capacity`, `limit_reached`, `account_suspended`, and for `/link`
  `conflict`: signed in already.

### 6.1 Shared worlds

Only with `status` `account`. These make worlds and change who is in them and their
settings, so they wait while the API is down. Playing, saving, rolling back and handing
over use only the gate (9), storage and the locations, and go on, also in a game started
while the API is down. So the mod keeps the answer of `GET /worlds` in a file, for its world
list, and whether it was last signed in with an account: until the API answers again, that
is taken as still so.

| Call | Who | Body | Answer |
|---|---|---|---|
| `GET /worlds?minecraft=<uuid>` | | | `{worlds: [world]}`: every world this account owns or may host. `minecraft`: the Minecraft account the game is signed in with, kept as this person's (13.6) |
| `POST /worlds` | | `{name, mods, size}` | `{world}`: sharing is on; the mod then uploads the world (10.3). `size`: bytes the world's files take now. The world's game is this computer's game, with its address: `/me` has no address from then on |
| `POST /worlds/accept` | | `{code}` | `{world}`: the account becomes a trusted host. `code`: the 43 base64url characters after `#` in an invite link `<website>/worlds/join#<code>`; the mod takes the link or the code |
| `GET /worlds/{id}/people` | member | | `{members: [{member, name, role, order}], invites: [{id, expires_at}]}`: `invites` is empty but for the owner. Who may join is not here: it is the gate's `GET /access` (13.9), which works while the API is down |
| `POST /worlds/{id}/invites` | owner | `{minecraft?}` | `{id, url, expires_in}`: a link that works once, for 7 days. Asked again, the same one until it is used or cancelled. `minecraft`: the player it is for, in the game or as a link, who has one of their own; without it, the world's one open link |
| `POST /worlds/{id}/invites/{invite}/cancel` | owner | `{}` | `{}` |
| `POST /worlds/{id}/remove` | owner; a trusted host for itself | `{member}` | `{world}`; `{world: null}` for a trusted host that left |
| `POST /worlds/{id}/owner` | owner | `{member}` | `{world}`: passes the world to that trusted host; the old owner becomes one |
| `POST /worlds/{id}/settings` | owner | `{forced_save_s?, discord?}` | `{world}` |
| `POST /worlds/{id}/mods` | owner | `{mods}` | `{world}`: sets the list |
| `POST /worlds/{id}/off` | owner | `{}` | `{world}`: sharing off; our copy goes after 30 days. The game goes back to the computer it was turned on at if that has no game of its own; otherwise it is kept for the world |
| `POST /worlds/{id}/on` | owner | `{}` | `{world}`: sharing on again, before `delete_at`, at this computer's game, where its players are; the address kept for it before is retired, unless it is a computer's game again. With no game here: at the address kept for it, or the game that went back to the computer it was turned on at, unless that computer is online at it (`409 conflict`) |

- `world`: `{id, game, address, name, role, owner, order, forced_save_s, discord,
  mods_hash, size_limit, delete_at, state, links}`. `id` is the world's 32 hex digits, `game` the
  id of its game in OPEN and GAMES (decimal string), `address` its game's hostname, `role`
  `owner` or `trusted`, `owner` a display name, `order` this account's place among those
  who may host (0 is the owner), `delete_at` Unix seconds or null (13.6), `state` `shared`
  or `off`, `links` as in `/me`.
- `mods`: the mod list of 13.7 without `hash` and `proposals`; the API computes the hash.
- The keys of the account's mods are the world's keys (13.6), at most 2 per person.
  Signing in on another computer adds its key within 10 seconds; with 2 already, the one
  used longest ago goes, never the one that holds the lock.
- Changing the mod list or the game version: the API refuses it with `conflict` while
  someone holds the lock, and writes a `mods` mark first (13.3). Not when the asking computer
  holds it and no location has it hosting: its game was killed, and its next claim takes the
  new list (10.2). Nor when another computer holds it, no location has it hosting, and the lock
  has not changed for 15 minutes.
- Codes besides those above: `not_found` (404), `forbidden` (403: not allowed for this
  role), `conflict` (409), `invite_used` and `invite_expired` (410), `limit_reached` (403),
  `too_large` (413), at `POST /worlds` `email_not_verified` (403: the account's email is not
  confirmed yet), and at `POST /worlds` and `on` `unavailable` (503: shared worlds are not
  available right now).
- `limit_reached` has `error.details` `{feature, limit, current}`. `feature` is `max_worlds`
  for the number of shared worlds the plan allows (at `POST /worlds`, `on`, and at `owner`
  the new owner's plan), `max_agents` for the number of computers the plan allows, and
  `world_members` for 10 trusted hosts, invited ones included.
- `too_large`: the world is larger than the plan allows (at `POST /worlds`, and at `owner`
  the new owner's plan). The limit in bytes is `size_limit`, next to `error` and in
  `error.details`.

## 7. Shared worlds

A world opened from a player's game that we keep a copy of, so that it can be rolled back
and hosted by another member at the same address. One computer hosts it at a time; a lock
in storage says which (10).

| Part | Does |
|---|---|
| The gate (9) | The only way to storage. Checks who asks against the members, changes the lock, writes the index and marks, signs the permission to host, and gives out links that allow one object each. Keeps nothing itself. |
| Storage | Holds packs, the lock and the other objects of 13. The mod never has a key to it. |
| Locations | Lead the world's address to the link of the highest term (12), say when a host is gone (11.2), and hold a transferred player for 20 s while a host loads (12.1). |
| The API | Makes worlds, invites and settings, writes the members, the mod list and the requests into storage, ends old marks and tidies. Never needed to play, save, roll back or hand over. |

- **Member**: the owner or a trusted host, someone who may host. A **player** is anyone
  who joins; players need nothing installed.
- **Term**: the lock's number. It goes up by one at every claim of a lock the asker does
  not hold, and never goes down. The permission to host (11.1) is for one term.
- **Pack**: what one upload adds (13.1). **Head**: the newest pack the lock points at.
  **Mark**: a snapshot, a pack that can be rolled back to (13.3).
- All times in the lock, the index and the marks are the gate's, in Unix seconds. The mod
  uses its own clock for nothing but the `t` of 9.1, corrected by the `now` of the last
  answer.
- `rev`, `term`, `seq` and every count and size in JSON stay below 2^53.
- `seq16` and `term16` are 16 lowercase hex digits, zero-padded. A pack's name is
  `<seq16>-<term16>`.

## 8. Where the gate and storage are

In the extension bytes of the signed list (5): in its body, after the serial and the time it
was issued, a u16 `ext_len` and that many bytes, before the locations (`poplist.rs`). They are
items of `u8 tag, u16 length, value`, each tag at most once; unknown tags are skipped.

Tag 1, worlds: str8 gate host, str8 storage host (each `host` or `host:port`, 443 if none),
u8 count (1 or 2), then that many 32-byte X25519 public keys of the gate, the one to use
first.

- A list without tag 1: no shared worlds, and the mod says so. So does a list whose
  extension bytes are malformed or repeat a tag; its locations are used as ever.
- While the list in use has no tag 1 and shared worlds are asked for, the mod asks for a
  newer list (5) at once, online or not, and at most once a minute: at up to three
  locations, then at the one URL. So a jar whose list is older than shared worlds has them.
- A link (9.2) is used only if it is `https` to the storage host exactly. Otherwise it is
  refused and not dialled.

## 9. The gate

`https://<gate host>/v1`, JSON in UTF-8, ordinary certificate check. A request body is at
most 256 KiB, an answer at most 1 MiB, and that of `GET /mods` at most 5 MiB. Bytes in JSON are
base64 with padding, hashes lowercase hex. Errors are `{"error":{"code","message"},"now"}`, with the fields of 9.3 next
to `error`.
Every answer has `now`, the gate's Unix seconds.

### 9.1 Signing a request

```
S   = X25519(the mod's key, the gate's key from the list)      an all-zero S is refused
mac = HMAC-SHA256(S, "overlobby world request v1"
        || u8 length, method                    "GET" or "POST"
        || u16 length, path                     from "/v1", with the query, as sent
        || u64 t                                Unix seconds, the gate's time as the mod knows it
        || SHA-256(body))                       of no bytes for GET
Authorization: Overlobby key=<base64 public key>, t=<t>, mac=<base64 mac>
```

- The gate checks the mac under each of its keys (at most 2), before it reads anything
  from storage.
- `t` more than 300 seconds from the gate's clock: 401 `bad_time`. The mod takes `now`
  from that answer, or, when it could not read it, from the answer of a `GET` of the world's state,
  and tries once more.
- Then the key must be in the world's members (13.6); a key leaves them when its person is
  removed.
- **Replay is harmless**, so the gate keeps no challenges: a read changes nothing; every
  change names the `rev` of the lock, or the `version` of the object, it was made against,
  and happens at most once (10.1); a pack's name is written once (9.2), a report only if
  there is none (13.8). A copied request
  gives nobody more than the answer, which TLS hides.
- At most 60 requests a minute per key and 600 per world; over that 429. A world's count
  is of its members' requests only.
- The gate logs no address.

### 9.2 Routes

Under `/v1/worlds/{id}`, `{id}` the world's 32 hex digits. "Holder": the request's key
and `term` are the lock's `holder` and `term`.

| Route | Who | Body | Answer |
|---|---|---|---|
| `GET` | member | | the state, below |
| `POST /claim` | member | `{rev, have, mods_hash, game_version, gone?, accept_loss?, accept_older?}` | `{lock, permission}` |
| `POST /upload` | holder | `{term, length, sha256}` | `{pack, url, headers, expires_in}` |
| `POST /point` | holder | `{rev, term, pack, prev, length, sha256, base, continues, size}` | `{lock, requests}` |
| `POST /synced` | holder | `{rev, term, head}` | `{lock, requests}` |
| `POST /opened` | holder | `{rev, term}` | `{lock}` |
| `POST /release` | holder | `{rev, term, finished, to?}` | `{lock}` |
| `POST /rollback` | holder; any member while nobody holds it | `{rev, term?, mark}` | `{lock}` |
| `POST /done` | holder | `{term, request, result, reason?}` | `{}` |
| `GET /access` | member | | access (13.9) |
| `POST /access` | holder | `{term, version, ask_to_join, removed, blocked}` | `{version}` |
| `GET /index?from=<seq>` | member | | `{lines, more}` |
| `GET /marks` | member | | `{marks, summaries}` |
| `GET /mods` | member | | the mod list (13.7) |
| `POST /links` | member | `{objects}` | `{links}` |

The state: `{now, world, you, members, settings, limits, mods_hash, game_version, lock,
summary, requests, permission}`.

- `world`: `{id, game, address, name, state, delete_at}`; `state` `shared`, `off` or
  `deleted` (13.6).
- `you`: `{member, role, order}`. `members`: `[{member, name, role, order, minecraft}]`,
  owner first, then in order, without keys.
- `settings`: `{forced_save_s}`. `limits`: `{size, ceiling, daily, stored}`, bytes;
  `stored` is what the world takes in storage now, as counted in 13.6.
- `lock`: 10. `summary`: `{seq, pack, length, sha256}` of the summary a copy of `whole`
  starts from (13.4), or null. `requests`: the open requests (13.8). `permission`: base64 (11.1), only when the
  asker is the holder; else null.

`claim`: `have` is the pack the mod's copy ends at, or null for none. `gone` is a
statement (11.2), base64. `accept_loss` and `accept_older` are true only after the member
said so on a screen (10.4).

`upload`: `length` 1 to 268,435,456 (256 MiB). The gate names the pack from the lock,
`<seq16 of next_seq>-<term16>` (13.1). An object of that name that is already stored with
`length` bytes (and, when storage reports its SHA-256, that `sha256`) stays. One that
differs was never pointed at: the gate deletes it, but only if the lock is still the one
it read, else `conflict` with the lock. Nothing else changes. The link allows
one `PUT` of exactly `length` bytes whose SHA-256 is `sha256`, and only while no object
of that name exists, so a name is written once. A `PUT` answered 412 found the object
stored: the mod goes on to `point`, which checks it. `headers` are what the link signs (the
length, the checksum and "only if absent") besides `host`; the mod sends them as they are
and adds no other header that the link signs. At most 8, names `[a-z0-9-]{1,64}`, values at most 256
printable ASCII characters, or the mod refuses the link. `expires_in` is 600 seconds. Before
it gives a link, the gate refuses what `point` would refuse for the term, the world's
state, the mod list, the size (`measured` over `size` of a save that was understated, 13.6: `too_large`), the ceiling (stored
+ `length` over `ceiling`: `ceiling`) and the day's bytes (`day_bytes` + `length` over
`daily`: `budget`).

`point`: the stored object must have `length` bytes, and when storage reports its
SHA-256, that must be `sha256`; else `wrong_pack`. `prev` is null for none. `base` true when the save holds the
whole world (13.1); it must be true when `head` is null, else `wrong_pack`. `continues` true when the save
goes on in the next pack. `size` is the world's size in bytes after the save this pack
is part of: the sum of the lengths of the newest entry of every chunk and file.

`links`: `objects` is up to 32 of `pack:<name>` and `summary:<seq16>`. The answer has
`links: [{object, url, expires_in}]` in the same order, each for `GET`, ranges allowed
(`Range: bytes=`), 600 seconds; `url` is null for an object that is not stored. A pack
is checked against the length and SHA-256 of its index line before it is used, a summary
as 13.4 says.

`index`: the lines (13.2) with `seq` at or after `from`, oldest first, at most 256;
`more` says that there are others. `marks`: newest first, at most 256 (13.3).
`summaries`: every summary a copy may start from (13.4), `{seq, length, sha256}`,
ascending by `seq`, at most 256, as the API last wrote them; `[]` when there are none.

`rollback`: `mark` is the mark's `seq`; `term` when the asker holds the lock. `done`,
`access`: 13.8, 13.9. `mods`: `not_found` while the world has no list stored.

### 9.3 Codes

| Code | Status | Meaning, and the fields that come with it |
|---|---|---|
| `bad_request` | 400 | not what this section allows |
| `unauthenticated` | 401 | no or wrong signature |
| `bad_time` | 401 | `t` is more than 300 s off |
| `not_member` | 403 | the key is not one of the world's |
| `not_holder` | 403 | the route needs the lock, at this key and term |
| `not_found` | 404 | no such world |
| `no_mark` | 404 | no such mark |
| `conflict` | 409 | `rev` or `version` isn't the stored one; `{lock}` or `{version}` |
| `held` | 409 | someone else holds the lock, and there is no good statement; `{lock}` |
| `bad_statement` | 409 | the statement is wrong, older than 15 s, by a location the gate doesn't know, or for another term |
| `reserved` | 409 | handed to another member; `{until}` |
| `stale_copy` | 409 | `have` isn't what 10.2 allows; `{lock}` |
| `mods_differ` | 409 | mod list or game version isn't the world's; `{mods_hash, game_version}` |
| `behind` | 409 | the last host's unsaved part is over 5 minutes, or unknown; `{lost_s, saved_at}`, `lost_s` null if unknown |
| `wrong_pack` | 409 | `pack` or `prev` isn't what the lock expects, `base` is false while `head` is null, or no object of that length and hash is stored; at `synced`, `head` isn't the lock's |
| `files_deleted` | 410 | our copy's files were deleted (13.5); `{last_host}` |
| `not_shared` | 410 | sharing is off, or the world is deleted |
| `too_large` | 413 | the world is over its size limit; `{limit}`, in bytes |
| `budget` | 429 | the day's uploads or claims are used up; `{retry_in}`, seconds to 00:00 UTC |
| `rate_limited` | 429 | `{retry_in}` |
| `ceiling` | 507 | all that is stored for the world is at its ceiling; uploads wait until old marks are gone |
| `unavailable` | 503 | storage did not answer, or an object in it can't be read: try again after 5 s, doubling to 60 |

`opened`, `release` and `done` go again after `unavailable`, `rate_limited` or no answer,
after 5 s doubling to 60 (or `retry_in`, if longer): `opened` until the lock has it,
`release` 6 times in all (2 minutes and a bit, so that a hand-over that did not happen is
known within the 180 s of 10.5), `done` 10 times. None goes again once the same computer
has asked for the lock again, answered or not: its own claim keeps the term, so the gate can't
tell the two apart.

## 10. The lock

One JSON object per world. Only the gate writes it, and the API to roll back while nobody
holds it and to delete a copy nobody plays (13.5), under the same rules. Readers ignore
fields they don't know, and a writer keeps them. A world that has none yet has the lock with `rev`, `term`,
`size`, the counts and the times 0, `opened` false, `finished` true, `lost_s` 0, `next_seq` 1, `recent`
empty, `day` today, the rest null, and the world's `mods_hash` and `game_version`; its first change is
written only if storage still has none. A time that never happened is 0.

| Field | |
|---|---|
| `v` | 1 |
| `rev` | +1 at every change |
| `term` | +1 at every claim of a lock the asker does not hold; never goes down |
| `holder` | `{member, key}` or null |
| `since` | when this term began |
| `opened` | the holder has loaded the world and lets players in |
| `reserved` | `{member, until}` or null: handed to that member until then |
| `finished` | the last holder gave the lock up after its last upload |
| `lost_s` | when the holder last changed: seconds not saved by the one before; 0 when finished, null when unknown |
| `head` | the newest pack pointed at, or null |
| `whole` | the newest pack that ends a save, or null. Marks and rollbacks are at `whole` |
| `next_seq` | seq of the next pack, from 1; never reused |
| `saved_at` | of the last point |
| `synced_at` | of the last claim, point, `synced` or rollback |
| `last_host` | `{member, key, name}`: who pointed or synced last |
| `mods_hash`, `game_version` | the world's when the holder last claimed |
| `size` | the world's size, as the holder said at the last point |
| `day`, `day_bytes`, `day_claims` | UTC date `YYYY-MM-DD`, and the bytes pointed at and claims made that day |
| `pointed` | bytes of all packs ever pointed at; `stored` counts from it |
| `last_mark_at` | of the newest `hour` mark |
| `recent` | index lines (13.2) not yet in a segment, all of one segment's seqs, so at most 64 |
| `deleted` | `{at, head}` or null: our copy's files were deleted, and `head` was the last head |

### 10.1 Compare and swap

The gate reads the lock with its version in storage, checks that the request's `rev` is
the lock's, and writes the new lock only if storage still has that version. Otherwise
409 `conflict` with the lock as it is. So two computers never both get it, and a request
that came twice changes it once.

### 10.2 Changes

Every change also sets `rev` + 1. A claim is checked in this order: membership, `rev`,
`world.state` `shared`, `mods_hash` and `game_version` equal to the world's (13.6),
`day_claims` under 48 (not for a claim of one's own, which takes the lock from nobody, so the holder
gets its permission again after the day's 48th claim), `deleted`, `have`, the holder,
behind (10.4).

| Change | Allowed when | Sets |
|---|---|---|
| Claim when free | `holder` null; `reserved` null, past, or for the asker | `holder` the asker, `term` + 1, `since` and `synced_at` now, `opened` false, `reserved` null, `finished` false, `lost_s` as found (10.4), `mods_hash` and `game_version` the world's, `day_claims` + 1; `head` = `whole` unless `have` is `head` (below) |
| Claim with a statement | `holder` another key; `gone` good for this `term` (11.2) | as above, `head` = `whole` |
| Claim of one's own | `holder` is the asker's key | `mods_hash` and `game_version` the world's, if the owner changed them since; else nothing, `rev` neither. The answer has the permission again |
| Upload and point | holder; `pack` is the name of `next_seq` and `term`; `prev` is `head`; `base` if `head` is null; the object stored as `point` says (9.2); `size` ≤ limit, and `measured` too when the save at `whole` was understated (13.6); stored + `length` ≤ ceiling; `day_bytes` + `length` ≤ daily; the lock's `mods_hash` and `game_version` still the world's | `head` the pack, `whole` too unless `continues`, `next_seq` + 1, `saved_at` and `synced_at` now, `size`, `day_bytes`, `pointed`, `last_host`, `deleted` null, the line into `recent` |
| Synced | holder; `head` is the lock's | `synced_at` now, `last_host` |
| Opened | holder | `opened` true |
| Give up | holder | `holder` null, `opened` false, `finished`, `lost_s` 0 if finished, else now − `synced_at`. `head` stays |
| Hand over | holder; `finished` true; `to` is another member who may host; else `bad_request` | as give up, with `finished` true, `head` = `whole`, `reserved` `{to, now + 60}` |
| Roll back | holder, or nobody holds it; `world.state` `shared`; `deleted` null, else `files_deleted`; the mark exists | first a `rollback` mark at `whole` unless there is one; then `head` and `whole` the mark's pack, `synced_at` now. A rollback that loses the race (10.1) removes the mark it wrote while `whole` hasn't moved |

- `have`: must be `whole`; both may be null. Or, at a claim when free or of one's own,
  `head` if the asker is `last_host.member`: a save that was cut off goes on where it
  stopped (a first upload of a large world takes hours). With `deleted` set it must be `deleted.head` (the last
  host uploads it again), or the asker is the owner with `accept_older`; otherwise
  `files_deleted`.
- A pack pointed at with `continues` doesn't move `whole`. Every other claim that changes
  the lock moves `head` back to `whole`, so half a save from someone else counts for nothing, and
  its packs are tidied.
- `mods_differ` at a point: the owner changed the list while this term held the lock;
  the holder saves no more and gives up.
- Point: when `whole` moved and `last_mark_at` is an hour old or more, the gate writes
  the lock with `last_mark_at` now, then the `hour` mark at the new `whole`. A mark that
  is lost to a failure only skips that hour.
- When the new line's segment (13.2) is not that of the lines in `recent`, the gate first
  writes them as that segment, then the lock with only the new line.
- An upload counts only once the lock points at it. A pack nothing points at is deleted
  a day later.

### 10.3 Saving

- After a save that changed something: `upload`, the `PUT`, `point`. A world larger than
  one pack goes in several, all but the last with `continues`. The first upload of a world,
  and the first after `deleted`, is one save whose first pack has `base`. So is the one after
  a save of several packs that was refused as `too_large` with some of them pointed at.
- After a save that changed nothing: `synced`, if `synced_at` is 60 s old or more.
- A `point` whose answer was lost counts as done when the lock's `head` is that pack and
  its line has the pack's length and SHA-256.
- A copy that is built, not patched from this computer's own (a rollback, one player, a
  whole built cold), stops at the first pack on its walk whose summary the state or `GET
  /marks` names, and starts from that summary (13.4).
- Packs made but not yet pointed at go on after a claim of a new term (10.2, `have` at
  `head`): each is sent under the new term, with that term in its name and header, and the
  `prev` of the packs after it changed to match. Their entries stay as they are.
- While hosting, at least one request a minute (`GET` if nothing else), so that requests
  (13.8) are seen within a minute.
- **Behind**: the mod counts from its last good `point` or `synced`, or from when it began
  to host. Over 5 minutes it
  says how much isn't saved, until one works again. The gate needs no part of that.
- A trusted host who plays keeps a copy of its own: it reads the state at most every 60
  s, or when the host tells it (15), and downloads the new packs. A copy whose newest pack
  is not the `prev` of the next is built again (13.4), never patched.

### 10.4 Taking over

What the gate enforces:

- **Behind.** At a claim with a statement, lost = the statement's `last_seen` −
  `synced_at`, at least 0, unknown when `last_seen` is 0. At a claim when free and not `finished`,
  lost = `lost_s`. Lost over 300 s, or unknown, needs `accept_loss`: otherwise `behind`.
  The claim writes lost into `lost_s`.
- **Loading counts as there.** A statement whose `at` is less than 45 s after the lock's
  `since` is not good: `held`.
- **Up to date.** `have` as in 10.2.
- **Reserved.** Only the member named may claim until `until`.
- **One holder.** 10.1.

What the mod does:

- **Quitting.** "Save and quit" stops the world and makes the last upload; a save already
  on its way is not that one, and the last starts once it ends. Once that point worked,
  it hands over to the first other member in the owner's order who was in the world when
  the button was pressed, or with none gives up with `finished` true. "Quit anyway" is offered after 20 s, and at
  once while it waits for the next host (10.5).
  `finished` and `to` are sent only when the last save was pointed at or synced, or
  changed nothing while `synced_at` is under 60 s old; otherwise the mod gives up with
  `finished` false.
- **Gone.** A member in the world whose game lost it reads the state first. If the lock
  is free, it may claim. If not, it asks a location for a statement (11.2) until it gets
  one, for up to 180 s; a statement the gate refuses, and `unsure`, send it to another location, up to 4.
  A location that says the host is there in the first 15 s is asked again; after that
  the world has moved. Members claim in the owner's order: the one with r members before
  it in that order who are in the world claims 5 × r seconds after it first saw the lock
  free or got a statement with its copy up to date. Who is in the world: the Minecraft accounts of 13.6 among the
  players. A member not in the world who wants to host asks for up to 60 s, then says
  "Ben was hosting. We can’t tell yet whether they still are."
- **A frozen game.** The game has not ticked for 30 s, has not answered a save it was
  asked for in 2 minutes (one forced save at a time, and none counts as ticking while it
  runs; only the game's answer counts, not the upload after it, which takes as long as it
  needs), has not opened the world 5 minutes after it was asked, or has not stopped it 2
  minutes after it began to stop it by its own way (the death screen, the window closed;
  no tick counts while it stops and saves): the mod sends UNHOST on each link and gives up
  with `finished` false. Time the computer slept is not counted.
- **Away.** A mod that had no link for 45 s, counted by the wall clock and by the
  computer's monotonic clock, whichever says more, lets no player in until `GET` says it
  still holds the lock at its term. The same after its computer slept that long, and after HOSTING
  1, 2 or 5 from any location, or
  4 from one that had answered 0 to this term, and then it sends HOST again (12); one
  dropped again before any location took it waits 5 s, doubling to 60, before that `GET`. It can't reach the gate: it stays closed. Someone
  else holds it: the world closes ("Ben is hosting now"), and what wasn't sent stays as a
  world of its own on this computer.
- **Coming back.** A `point` of its own whose answer was lost counts first (10.3). If the
  lock's `whole`, or `head` with this member as `last_host`, is the mod's own newest
  pack, its holder is null or this key, and its `term` is not above the last this
  computer claimed (a claim cancelled on its way that worked all the same counts), the mod
  claims and uploads what it has first. Otherwise (somebody
  else held it since, even one who rolled back to this pack) its unsent part stays as a
  world of its own. If that upload is refused for now (size, budget, the gate
  unreachable), the mod opens the world as this computer has it and keeps trying, as a
  host that is behind (10.3). An open `rollback` is done after that upload and before the
  world opens (13.8).
- **On again.** Sharing turned on for the world open in the game: that folder counts as this
  computer's unsent save, as above. When it would have to be kept as a world of its own or
  brought up to date, the game has it open, so nothing is claimed and the mod says that
  somebody played the world since; opened from the list once it is closed, it is kept and
  the world fetched.
- **Turned off.** At `not_shared` the holder closes the world (its owner may keep it open as
  any world) and gives up with `finished` false, so that a world that is off has no holder
  (13.5).
- **Deleted.** With `deleted` set, a computer whose copy is at `deleted.head` claims
  with it and uploads it again, whole, as the world opens. Nothing at the gate can bring
  another copy there: the owner, if this computer has a copy, is asked whether to go on
  from it, shown when the game last saved it, and then claims with `accept_older`; anyone
  else is told "Ben has the latest version. Ask them to open the world once."
- **Cut off.** With `whole` and `deleted` both null, an upload was never finished: a first
  one, or one after the files were deleted. Only the computer it came from goes on with it;
  for any other it is as with `deleted` set, and the owner who goes on from a copy here
  claims with `have` null. A copy is never emptied to match the lock.
- **Asking.** `accept_loss` only after the member pressed "Continue" on a screen that
  shows `saved_at`. `lost_s` under 300 s from another member who didn't finish is
  told, not asked ("Anna's game ended without saving the last minute or so").

### 10.5 Handing over

1. The old host stops the world, makes the last upload, and hands over (`to`).
2. It tells the new host (15); the new host also sees `reserved` in the state.
3. The new host, whose copy is at `whole`, claims, sends HOST on its links (12), loads the
   world, sends STATE open, then `opened`.
4. The old host keeps its players on a world that stands still, and reads the state every
   2 s. Once the term is higher and `opened` is true: players with the mod who came by the
   world's address get MOVING (15), and the others, on 1.20.5 or newer, the game's transfer to the world's address and port
   25565; the rest are told "The world moved. Join again." Then it closes.
5. After 180 s without that it does step 4 all the same. If `reserved` has ended and the
   lock is free with its own `whole`, it may claim again and go on: the world, and the
   game's own saving, which the last upload had stopped. So it does when its release
   never reached the gate.

## 11. Signed statements

Ed25519, over a context and the body. On the wire, and in JSON as base64, a statement is
the body, then the 64-byte signature.

### 11.1 Permission to host

Signed by the gate, given at a claim. Its key is in the locations' config, so a location checks it
without asking anyone.

```
context  "overlobby-world-permit-v1\n"
body     u8 version (1), 16 world id, u64 term, 32 host's X25519 key, u64 game, u64 issued (gate's Unix seconds)
```

73 bytes of body, 137 in all. It is good for as long as its term is the highest the locations
know.

### 11.2 The host is gone

Signed by a location, with an Ed25519 key of its own whose public half the gate has.

```
context  "overlobby-world-gone-v1\n"
body     u8 version (1), 16 world id, u64 term, u16 pop id, u64 at, u64 last_seen
```

43 bytes of body, 107 in all. `at` is when it was signed, `last_seen` the last time this
location knew a link to host the world, here or in a peer's record (both the location's Unix
seconds), or 0 if it doesn't know. A peer is another location: locations tell each other
each link's world and term (12). `last_seen` is kept on disk at most every 60 s, so after a
restart it may be up to 60 s earlier.

`GET https://<https_host>/v1/worlds/<world id>/gone?term=<n>` at any location:

| Answer | When |
|---|---|
| `200 application/octet-stream`, the statement | as below |
| `409 {"error":"newer","term"}` | this location knows a higher term |
| `409 {"error":"hosted"}` | a link hosts the world at this term or a higher one |
| `409 {"error":"too_soon","retry_in"}` | a link hosted it less than 45 s ago, or this location started 45 to 90 s ago |
| `404 {"error":"unknown_world"}` | |
| `400 {"error":"bad_request"}` | a malformed id or term |
| `429` | too many requests from one address |
| `503 {"error":"unsure","retry_in"}` | this location can't tell (it started less than 45 s ago, a peer is down, or it hears no peers): ask another |

The location answers the first that applies, in the order `429`, `bad_request`, `unknown_world`,
`unsure`, `newer`, `hosted`, `too_soon`. It signs only if all of these hold:

- It has run for 45 s or more; a reload counts as a start.
- It hears its peers; a location set up to hear none signs nothing. Every peer it heard
  from in the last 10 minutes is up now, and has told it every link it has since it came
  up. A peer it has not heard from since it started counts as heard at the start, so a
  location that starts while another is down signs nothing for 10 minutes. A location
  silent for more than 10 minutes stops nobody.
- `term` is at least the highest term it knows for the world. It learns a term only from
  a permission it checked, here or in a peer's record, never from this request.
- No link at this location, and none that an up peer reports, hosts the world at that term
  or a higher one; and none has for 45 s. Until 45 s after its start any link may have, so
  it signs nothing in its first 90 s.

The same statement is given again for 5 s. The gate takes it if the signature is by the
key of that location (13.6's keys of locations), the world and term are the lock's, `at` is within 15 s
of the gate's clock, and `at` is 45 s or more after the lock's `since`. A wrong statement
can't make two hosts, because the lock decides; it can only end a host early, who keeps
what it hadn't sent.

## 12. Hosting at the locations

A shared world's game is in the locations' config with the keys of its members' computers
and the gate's key. Every location has it, or none: the service gives a location no
shared world until all of them can host one.

- **HOST** says that this link hosts the game, with the permission. It is sent on every
  control connection the host has, after WELCOME and before the world loads, so a host
  that is loading counts as there. Then STATE. A link hosts at most one world; a HOST for
  another game replaces the first once it is answered 0.
- **HOSTING** results: 0 hosting; 1 a newer term hosts it; 2 bad permission; 3 this key
  is not one of the game's; 4 not a shared world; 5 not hosting (after UNHOST, or the key
  left the game); 6 not ready, send HOST again in 5 s (a location that started less than
  45 s ago and has not yet heard every other location that is up). `term` is the highest
  term the location knows for the world, 0 for none.
- What the mod does with each: after 3, 4 or 6 it sends HOST again in 5 s, since a
  location's config may lag behind the game's. It lets players in, and sends `opened`,
  only once some location answered 0 for this term; a 0 whose `term` is not this HOST's
  answers an earlier one and is ignored. 1, 2 and 5 while hosting, and 4 from a link
  whose location had answered 0 to this term (the world left its config), count as away
  (10.4): the door closes, and once `GET` says the lock is still its own at its term, the mod
  sends HOST again, with the permission of that answer, and lets players in after a new
  0. UNHOST is sent again every 5 s until HOSTING 5 or 1, the connection ends, or it went
  12 times. A minute after the first 3 or 4 with no 0 since, the mod tells its host that
  friends can't join yet.
- A location checks the signature, that the key and game are the link's and the world is the
  game's, and that the term is at least the highest it knows. It keeps the highest term
  per world on disk, so a restart can't let an old host back in. Locations tell each other
  each link's world and term.
- Players go to the links of the highest term only. A link of a lower term, or one that
  sent UNHOST, keeps its control connection and the player connections it has, and gets
  no new ones; it gets HOSTING 1 or 5.
- While a link hosts a world, STATE is about that world only, and the link's other games
  count as closed. The world's game is in GAMES only for a link that hosts it, and for its visits (2.1). The mod
  answers OPEN for any game it doesn't have open with OPEN_FAILED 1.
- Players go to the host from every location, whichever one the host is linked to.
- A world whose mod list (13.7) has the mod `voicechat` has one extra port, UDP with the
  profile `simple-voice-chat`; the service adds it by itself, and `/me` never lists it. It is in
  GAMES with the world's game, and its packets (4) come only on the session of a link that hosts
  the world. The port stays the same whoever hosts, so voice chat gives friends the world's
  address and this port. While hosting, the mod drops packets for a port of any other game.
- Players read "The world is loading" while a link hosts the world and it is not open, and
  "Nobody is hosting right now" while no link hosts it. For 30 s after a game becomes a
  shared world's (6.1, turning it on), while the link of the computer whose game it was is
  up, a new connection to it is not told that nobody hosts: it is held as in 12.1, whatever
  its handshake, until the first host opens the world.
- UNHOST, a closed control connection, or a key that leaves the game: the link no
  longer hosts; so does a world that leaves the config, with HOSTING 4. 45 s later the host counts as gone (11.2).
- No HOSTING within 5 s of HOST counts as HOSTING 6.

### 12.1 Held connections

A login whose handshake says it was transferred (next state 3, game 1.20.5 and newer), to a
shared world that a link hosts and that is not open, is held at the location the player came
to, for at most 20 s, until it is open; then it goes on as any. After 20 s, or while no
link hosts the world: "The world is loading. Join again in a moment." Anyone can send such
a connection, so at most as many are held per world as the world may have players, 2 per
player address, and 1,024 per location; over that the player is told at once.

## 13. Stored formats

SHA-256 everywhere. A world id is 32 lowercase hex digits.

### 13.1 Pack

What one upload adds. Its name is `<seq16>-<term16>`. At most 256 MiB.

```
header   "OVLP", u8 format (1), u8 flags, 16 world id, u64 seq, u64 term, str8 prev ("" none)
data     the bytes of the entries, one after another
trailer  u32 count, then that many entries
footer   u64 offset of the trailer, u32 count, 32 SHA-256 of the trailer, "OVLE"     48 bytes
```

`str16` is a u16 length and that many bytes of UTF-8; a leading byte order mark is a
character of the text, not dropped. The trailer's SHA-256 covers its
count and its entries.

Flags: bit 0 `base`, the save holds every chunk and file of the world, so nothing before
it is needed; bit 1 `continues`, the save goes on in the next pack. Both are as in
`point`. `prev` is the lock's `head` when it was made.

A trailer entry is a u8 kind and its fields:

| Kind | Fields |
|---|---|
| 1 chunk | u8 folder (1 `region`, 2 `entities`, 3 `poi`), str16 dimension, i32 region x, i32 region z, u16 index, u8 compression, u32 time, u64 offset, u32 length, 32 SHA-256 |
| 2 file | str16 path, u64 offset, u32 length, 32 SHA-256 |
| 3 chunk gone | u8 folder, str16 dimension, i32 region x, i32 region z, u16 index |
| 4 file gone | str16 path |

- `dimension` is the path of the folder that holds `region`, `entities` and `poi`,
  relative to the world's folder: "" for the world's own, else as the game named it
  (`DIM-1`, `dimensions/minecraft/the_end`). Folders are found by their shape (files
  `r.<x>.<z>.mca`), not by name. `index` is (z mod 32) × 32 + (x mod 32), below 1,024.
- A chunk's data are its bytes as the game compressed them: from a region file, what
  follows the compression byte; from a `c.<x>.<z>.mcc` file, all of it.
  `compression` is the game's byte, with bit 7 set when it came from a `.mcc` file.
  `time` is the region table's.
- A chunk entry is at most 1,044,475 bytes (255 sectors of 4,096, less the 5-byte head)
  from a region file, and 64 MiB from a `.mcc` file; a file is at most 64 MiB. At most
  262,144 entries, and the trailer at most 32 MiB.
- `offset` counts from the pack's first byte. Entries lie between the header and the
  trailer, in the order of the trailer, without gaps.
- One entry per chunk and per file in a pack. A later pack's entry replaces an earlier one.
- `level.dat` in a pack never has the host's own player: that player is a player file
  of its own in the pack, where the game's version keeps them. Nor has the game's spare
  `level.dat_old`, whose older player is dropped. Whoever hosts next is read
  from their own player file when the world opens.
- What is left out is in 14.1.

### 13.2 Index

Written by the gate when it points at a pack. A line:

```
{"seq","term","pack","prev","length","sha256","checked","at","flags","by","size"}
```

`sha256` is what storage reported for the stored object, with `checked` true; where
storage reports none, the one the holder gave, with `checked` false. `prev` is null for
none. `flags` is `{base, continues}` as in `point`, `by` the member, `size` as in `point`
(older lines have none). The newest lines are
the lock's `recent`; older ones are in segments that never change, each of the lines with
`seq` from 64 × k + 1 to 64 × (k + 1), and come from `GET /index`. A copy checks every pack
it downloads against its line.

### 13.3 Marks

```
{"seq","pack","at","kind"}
```

`kind`: `hour` (by the gate, at most one an hour), `rollback` (before a rollback), `mods`
(by the API, before the mod list or game version changes). When the gate set the lock's
`last_mark_at` but its write of that `hour` mark failed, the API writes it within the
day, at the first pack of that second that ends a save. The API keeps the newest 24
`hour` marks, and of the last days the owner's plan gives (1 or more) the first of each UTC
day; `rollback` and `mods` marks of those days, or newer than the oldest of the 24;
it deletes the rest, and older ones sooner when the world nears its ceiling, that is when less is left under it than the world
grew in the last hour times 26 (at least the size limit or 256 MiB, whichever is less,
at most twice the size limit): then the oldest half, never the newest, at most once in
26 hours. A pack or summary goes only after two of the API's hourly passes, a day
apart, found nothing that needs it (13.4).

### 13.4 Summary

The newest entry of every chunk and file at one pack, written by the API, so that a copy is
built without reading every trailer:

```
"OVLS", u8 format (1), 16 world id, u64 seq, str8 pack,
u32 count (at most 65,536), then that many str8 pack names,
u32 count (at most 4,194,304), then entries of kinds 1 and 2 as in a trailer,
  each with a u32 index into those names before its offset
```

Nothing follows the entries; a summary with more bytes is refused. The API writes them,
at most 4 an hour, at `whole` and at kept marks (13.3). To build a copy at pack P, go
back along the `prev` links of the index from P to the first of:

- a pack whose `seq` is in `summaries` (9.2): that summary, then the trailers of the
  packs after it;
- a pack with `base`: its trailer and those of the packs after it.

Newer entries win. The chain always reaches a `base` pack (10.3).

- The API names a summary in `summaries` only once it and every pack it names are
  stored. For `head`, `whole` and every mark it keeps, it keeps everything that
  build reads: the packs on the walk, the summary it stops at and the
  packs that summary names. A rollback (10.2) moves `whole` to a kept mark, so `whole`
  can be built at once.
- The walk stops at the first such pack for any target, the lock's `whole` too: the
  state's `summary` may be older than one the API kept on the way (after a rollback is
  undone), and the packs before that one may be gone. A copy patched forward from this
  computer's own (10.3) needs no summary.
- The state's `summary` and each of `summaries` come with a length and a SHA-256, and the
  summary is checked against them. The world, `seq` and `pack` must be the ones of the
  pointer or index line the walk stopped at, and every entry is checked against its
  SHA-256 as it is read.

### 13.5 Lock

As in 10. Deleting a copy at its `delete_at` (13.6) first writes the lock with `deleted` set, `head` and
`whole` null and `recent` empty, conditionally on a lock with no holder, or with a holder
whose `since` and `synced_at` are both 7 days old or more (a game that ended without giving
the lock up: a live holder points or syncs at its saves); then deletes everything of 13.1 to
13.4. `holder` and `last_host` stay. The next point clears `deleted`; its save starts with a `base`
pack.

### 13.6 Members

Written by the API. The gate reads it with every request.

```
{
  "v": 1, "world", "game", "address", "name",
  "state": "shared" | "off" | "deleted",
  "owner": "<member>",
  "members": [{"member", "name", "role": "owner" | "trusted", "order", "keys": [base64], "minecraft": [uuid]}],
  "limits": {"size", "ceiling", "daily", "measured"},
  "settings": {"forced_save_s": 0 | 60 | 120 | 300},
  "mods_hash", "game_version",
  "delete_at",
  "at"
}
```

- `members` in the owner's order, the owner first (`order` 0); at most 11, so 10 trusted
  hosts. `keys`: X25519 keys of the person's computers, at most 2. `minecraft`: their
  Minecraft accounts, as their mods last said, at most 2.
- `limits.ceiling` is 5 × `size`, `daily` the bytes that may be pointed at in a UTC day,
  `measured` the world's size at the newest summary. A save is understated when that is over
  1% more than the `size` its holder gave at the point (13.2); the API says so next to
  `stored`. So a world that is over a limit that fell may be saved once it is smaller, and a
  holder that gives a false size may not. `stored` (9.2) is what the API last
  counted in storage, plus the lock's `pointed` since that count.
- `delete_at`: when our copy is deleted unless somebody plays the world before: as many days
  after the lock's `synced_at` as the owner's plan keeps a world nobody plays, and for a world
  that is off at most 30 days after it was turned off. Null while the plan keeps it, or while
  somebody holds the lock, unless that holder's `since` and `synced_at` are 7 days old (13.5).
- The keys of the locations that sign statements (11.2) are in another object the API writes:
  `{"v": 1, "pops": [{"id", "key"}]}`.

### 13.7 Mod list

```
{"v": 1, "game_version", "loader", "loader_version",
 "mods": [{"id", "name", "version", "sha512"}],
 "hash",
 "proposals": []}
```

- Only mods that run on the server side; at most 1,024 mods. `proposals` is always empty.
- `game_version`, `loader`, `loader_version`, `id` and `version` are 1 to 64 characters
  of printable ASCII without a space. `name` is for showing, at most 64 characters.
- `hash` is the SHA-256 of these UTF-8 lines, each ending in `\n`: `minecraft
  <game_version>`, `loader <loader> <loader_version>`, then for each mod sorted by the
  bytes of `id`, `mod <id> <version> <sha512>`.
- **Who may host.** A mod claims (10) only if the world's list has its own hash, or would have it with this
  game's `loader_version` when the `loader` of both is `fabric`. It then claims with the world's
  `hash` and sends the world's list in MODS (15), so the stored list stays as it is. With Forge and NeoForge the
  version must be the same: it can change what is in a world. Mods known to run only on the player's side
  (`PlayerSideMods` in `core`) don't count, on either side, whatever their version. The gate and the API compare hashes alone.
- **Matching.** After the person presses the button: `POST
  https://api.modrinth.com/v2/version_files` with `{"hashes": [sha512...], "algorithm":
  "sha512"}`; for each answer, the file whose `hashes.sha512` is the one asked, from its
  `url` only if that is `https://cdn.modrinth.com/...`. A file is put in the mods folder
  only if its SHA-512 is the one in the list, it is at most 256 MiB and no file has its name;
  this game's other version of that mod is renamed to `.jar.disabled` first. For the rest a button opens
  CurseForge's search for the mod's name in the browser, and a file that the person drops on the game goes into the
  mods folder under the same rules. Nothing of ours gives out mod files.
- **Pictures.** While the mods that are missing are shown, the mod asks Modrinth for the pictures of the first 8:
  `POST /v2/version_files` as above, then `GET /v3/projects?ids=[...]`, and each `raw_icon_url` only from
  `https://cdn.modrinth.com/...`, at most 4 MiB and 2,048 pixels a side.

### 13.8 Requests from the website

Written by the API, at most 16 open:

```
{"v": 1, "requests": [{"id", "kind", "by", "at", "mark"?, "player"?, "to"?, "before"?}]}
```

| Kind | The hosting mod |
|---|---|
| `rollback` (`mark`) | as if its host pressed it: players wait as in 10.5, then the world opens as at the mark |
| `restore_player` (`player`, `mark`) | puts that Minecraft account's items, place, advancements and statistics back from the mark |
| `hand_over` (`to`) | hands over to that member (10.5) |
| `let_in` (`player`) | takes the account off the removed and blocked |
| `repack` (`before`) | uploads again, in its next saves, every chunk and file whose newest entry is in a pack with a lower seq, so that old packs can go. The API asks when the world takes over 3 times its size in storage |

A mod that finds a `rollback` as it claims does the newest before it opens the world: what
was not sent goes up first, then `/rollback`, then the copy is brought to the mark. What
could not go up stays as a world of its own. Older ones are `failed`. If the gate can't be
reached for it, the mod gives the lock up and leaves the request open. It remembers on its
computer the last one it did, so that one whose report got lost is only reported again.

The mod does each once and reports it with `POST /done`: `result` `done`, `refused` (the
`reason`: `not_in_world`, `no_mark`, `busy`) or `failed`. `hand_over` is `done` only once
its last upload was pointed at, reported just before the release that names `to`
(`done` needs the holder), and `failed` when the mod gives up without `to`. `repack` is
`done` once a save that read the world with its `before` reached the gate; one that only
sent packs made before is no repack. The gate writes a report only if
the request is open and has none yet (else it answers `{}` and writes nothing), and leaves every request that has one out of
`requests`, so the next host never does it again, also while the API is down. With nobody
holding the lock, the API does a `rollback` (10.2) and a `let_in` (13.9) itself, at once,
and refuses `restore_player` and `hand_over`; only `repack` waits for a host. A `let_in`
that finds a holder once it wrote access is asked of that holder as well.

A request that no report closed 15 minutes after `at` ends as `failed`, but `repack`.
While the lock's holder has held it since before those 15 minutes ended, it waits for that
holder's report up to an hour after `at`. The API writes its report first (`by` `api`), only if there is none, so a
host that comes later never does it. When the API rolls back itself, it ends the open
`rollback` requests the same way.

### 13.9 Access

`{version, ask_to_join, removed: [uuid], blocked: [uuid]}`, each list at most 1,000: who
may join, kept with the world so it holds whoever hosts. `version` starts at 0. The holder
writes it after each change with `POST /access`, naming the `version` it read; the gate
stores it with `version` + 1 if the stored one is still that, else `conflict`. With nobody
holding the lock, the API writes it by the same rule to let a player in (13.8). A change
that did not reach the gate counts at the holder, which sends it again while it hosts.

## 14. Files

### 14.1 Left out

These are never put in a pack, and the mod names each in a warning:

1. `session.lock`, at any depth.
2. A file whose name ends, in any case, in `.sqlite`, `.sqlite-wal`, `.sqlite-shm`,
   `.sqlite-journal`, `.db`, `.db-wal`, `.db-shm`, `.db-journal`, `.ldb` or `.lock`: databases
   that change at every save.
3. A folder named, in any case, `DistantHorizons`, `voxy`, `bluemap`, `dynmap`,
   `xaero`, `XaeroWorldMap`, `XaeroWaypoints` or `journeymap`, at any depth: caches of map
   and far-terrain mods.
4. A file over 64 MiB, one that changed while it was read, and one the system refuses to
   read.
5. A chunk that makes no sense, and a region file shorter than its table or empty where
   chunks are stored. While the game runs it may be writing them, and the save is not
   whole; in a world that stands still they are read again after 5 s, and what makes no
   sense then is damaged, and the save is whole without it.

`region`, `entities` and `poi` folders go as chunks (13.1), never as files.

What is left out is not gone: a file stored before it was left out stays stored as it was,
and a copy that is built anew (13.4) keeps the files that were only on its computer. A
folder that lost its `level.dat`, also while it was read, is not read for a pack.

A file or folder the system refuses to read is read again at each save. Without one the
world needs (chunks, players, a `data` folder, a dimension) the save is not whole, so it is
neither `finished` nor undone by a rollback; if nothing is stored of it, or it is
`level.dat`, nothing is saved. Without any other (a mod's settings) it is whole.

### 14.2 Names from storage

A path is checked before anything is written, and refused with its whole pack if it breaks
one rule. The same rules hold for a world downloaded from the website as a zip.

1. 1 to 240 bytes of UTF-8, segments split by `/`, at most 16 segments of at most 120
   bytes. A `dimension` may also be the empty string.
2. No empty segment, `.` or `..`; no leading `/`; no `\`, `:`, `*`, `?`, `"`, `<`, `>`, `|`,
   and no character below 0x20 or 0x7F.
3. No segment that ends in `.` or a space.
4. No segment whose part before the first `.`, spaces at its end removed, in lower case
   (`Locale.ROOT`), is `con`, `prn`, `aux`, `nul`, `com0` to `com9`, `lpt0` to `lpt9`,
   `conin$` or `conout$`, or `com` or `lpt` with `¹`, `²` or `³`.
5. No two paths of a world that are equal after Unicode NFC and lower case (`Locale.ROOT`),
   and no path that is a folder of another path's file. A chunk counts as the path of its
   region file, `<dimension>/<region|entities|poi>/r.<x>.<z>.mca`. Only what is written
   counts: a gone entry (kinds 3 and 4) clashes with nothing.
6. No file path that rules 1 to 3 of 14.1 leave out, and none in a `region`, `entities` or
   `poi` folder named `r.<x>.<z>.mca` or `c.<x>.<z>.mcc`, folder and name in any case.
7. Every folder on the way is a real folder inside the world's folder: no link, junction
   or other reparse point, read without following links. A file is written to a new name
   in its folder and then moved over the old one.
8. Sizes are checked before writing: an entry against 13.1, a summary against 13.4, a copy
   against the world's size limit, or the lock's `size` or that of the target's index line if
   one is larger (a limit that fell), and the free disk.

`dimension` follows the same rules, and the `region`, `entities` and `poi` folders and the
names `r.<x>.<z>.mca` and `c.<x>.<z>.mcc` are made from the numbers.

## 15. Between two mods in one world

The custom payload channel `overlobby:world`, from the host's mod to a player's. Each
message is a u8 type and its body. All are hints: what matters is checked against the gate.

The other way there is one message, empty (no type): a player's mod sends it once it plays
on a server, to say it has the mod and reads this channel. The host's mod sends MODS, and
later HEAD, MOVING, YOURS and INVITE, only to players that sent it; a player without it never gets
a payload it can't read. The host's mod takes it once per connection and ignores anything
else sent its way.

| Type | Name | Body | Taken |
|---|---|---|---|
| 1 | HEAD | str8 pack: a new head, so a copy needn't wait a minute | only from a server reached at the address of one of this member's worlds; at most one read of the gate per 10 s |
| 2 | MOVING | str8 name of the new host: the world moves; show the waiting screen and join the same address again once its status answers as a world that is open | from any server; it only rejoins the address the player typed. The host sends it to every player whose mod reads the channel and who came by the world's address (over a link, not the local network); any other player gets the game's transfer to the world's address where the game has one, else is told to join again |
| 3 | YOURS | u64 term the old host gave up: handed to you (10.5) | from the same servers as HEAD; at most once per 10 s, counted apart from HEAD, which comes a moment before it at every hand-over |
| 4 | MODS | u32 length (at most 262,144), the mod list of 13.7 as JSON, without `hash` and `proposals`: sent when a player with the mod joins. A list longer than that is not sent | from the same servers as HEAD; only to name the mods this member lacks, with their versions, and offer to match them. A member who joins from the list of worlds is checked against the gate's list before that, as a loader may refuse them first |
| 5 | INVITE | str8 the owner's name, str8 the world's name, str8 the code of an invite (6.1): the owner would let this player host the world | from any server, at most one question per 10 s. The person is asked, with both names; only if they accept does the mod take the code with `POST /worlds/accept`, after signing in if they must. "Not now", or closing the question, takes nothing, and the mod ignores INVITE from that server until it joins one again; the host's mod sends an invite that is still open once more each time the player comes back; an accepted invite that waits for a sign-in is dropped when the player leaves the server |

### 15.1 The host's mods, at the login

The loaders compare mods before a player is in the world, and refuse who lacks one. So from Minecraft 1.21 on the
host's mod tells its mods earlier, to a player it lets in and whom the game accepts: a question of the game's login
(`ClientboundCustomQuery`), transaction 0x4F564C42, on `overlobby:mods`, just before the login ends:

- str8 the world's name;
- u32 length (at most 262,144), then the host's mod list as in MODS.

A longer list, or one not counted yet, is not sent. Every game answers such a question, without our mod by saying it
doesn't know it; ours says the same. The host's mod takes that one answer and does nothing with it.

The player's mod keeps the list until it is in the world, and then drops it: a player the loaders let in plays,
whatever they lack. If the connection ends before, for another reason than the game's own (full, banned, lost), it
shows the mods of the list that this game lacks, and offers to match them (13.7). This list is only the host's word,
from any server: the page says so, and nothing is fetched before the person presses the button.

### 15.2 Who must have the mods

MODS is checked only for members: the owner and the friends who may host the world, who may
take it over. A member is a game that is signed in and has the world at the address it joined
in its own list of worlds (`GET /worlds`, 6.1); what a server says makes nobody a member. Missing
a mod, a member's mod leaves the world with words that name it. Anyone else plays as the plain
game lets them, whatever their mods. A member who takes the world over is checked again before
it hosts, against the world's `mods_hash` at the gate (13.6), not the list a server sent.
