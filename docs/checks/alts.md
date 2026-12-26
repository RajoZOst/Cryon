# Alt accounts (link to banned players)

Not a check: a staff alert. Every account's fingerprint is stored in `plugins/Cryon/alts.dat`, and a new or
changed account is compared with all banned accounts, at every join. When an account is banned, it is compared the other way
with all accounts that are not banned. A match of `alts.alert-score` points (default 60) gives a message to staff (chat with
`cryon.alerts`, console, `violations.log` with `ALT`/`ALT-SCAN`). Nobody is banned for a match.

## The fingerprint

| Trace | Source | Points |
|---|---|---|
| Same IP (one of the 4 latest; of an IPv6 address its /64, since a computer makes up the rest itself, a new one every day) | Bukkit `getAddress()` (real IP behind BungeeCord with ip-forward), HMAC-SHA256 with `alts.key` | +60 |
| Same /24 (IPv4) or /48 (IPv6), otherwise | same | +20 |
| Same sensitivity (mouse step within 0.3 %) | `MouseStep` from pitch changes out of combat (KillAuraD's estimate) | +25 (100 %: +6); over 2 % difference: -20 |
| Same Forge mod list | `FML\|HS` ModList, sorted | +15 (a list more than 5 accounts and more than 1 in 50 have, without the same sensitivity: +2) |
| Same brand | `MC\|Brand` | +8 (`vanilla`: +1) |
| Same language | `C15` locale | +8 (`en_us`/`en_gb`: +2); different: -10 |
| Same ping (±5 ms / ±15 ms) | median transaction RTT | +6 / +3 |
| Same protocol, not 1.8 | ViaVersion | +4 |
| Same skin parts | `C15` | +4 (all parts: +1) |
| Same view distance | `C15` | +3 |
| Same chat settings (not default) | `C15` | +3 |

What differs (sensitivity, language) takes back what the other traits gave, never what a shared address did: both are
changed in the options screen in a few seconds. The message names it (`other sensitivity`, `other language`), so staff
can tell a brother from an alt.

From `alts.strong-score` (85) it says "very likely": typically the same IP plus the same mouse or settings. A player
from an address on the server's IP ban list gets a message of its own.

## Banned accounts

- AntiCheat's own auto-bans (at once on ban).
- The server's ban list (`/ban`, `banned-players.json`) and IP ban list, read every 2 minutes. An account removed from
  the ban list is no longer banned here. Bans from other plugins (e.g. LiteBans) are only seen if they are also in
  Bukkit's ban list.
- Only accounts that have played after the update have a fingerprint.

## Privacy

- IPs are never stored, only 64-bit HMAC hashes with a random key (`alts.key`, made once). Without the key a hash
  cannot be turned back into an IP, not even by trying all IPv4 addresses. If the key is deleted, old hashes no longer
  match.
- Accounts are forgotten after `alts.retention-days` (90) without being seen, banned ones after
  `alts.banned-retention-days` (365).

## False positives

- Siblings and friends on the same network share an IP (60 points = alert). The message shows the traces; check
  sensitivity, language and ping yourself before acting.
- An address used by more than 10 accounts (proxy without ip-forward, school, café) or a /24 with more than 30 does not
  count. An address where at least half of the accounts are banned always does: that is one player and a pile of accounts.
- Private and loopback addresses (proxy on the same machine, LAN), a provider's own network (100.64.0.0/10) and local IPv6
  networks (fc00::/7), which tunnels between a proxy and its server use, are not hashed at all.
- Forge without mods, or a pack half the server plays, is the same mod list for everyone who has it, so it counts in full
  only together with the same sensitivity.
- Sensitivity is only known after a while of mouse movement out of combat; until then the account is assessed without
  it.

## Performance

Main thread: every 10 seconds a few field reads per player; only changed fingerprints are passed on. Hashing,
comparison (only against banned accounts, O(1) per pair) and the file are on their own thread. At most 50,000 accounts
in memory.

## Command

`/ac alts <player>`: the 8 most similar accounts (from 25 points), with points, shared traces and whether they are
banned.

## Test

Unit tests: `AltStoreTest` (hash, IPv6, private addresses, match, restart, IP ban, shared address, a pile of banned accounts,
common mod lists, other settings). A live test with real alts is missing.
