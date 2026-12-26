# Anti-ESP / anti-Nametags (packet spoofing)

Code: pure decisions in `core/.../shield` (`MetadataSpoof`, `AttributeSpoof`, `EquipmentSpoof`, `HiddenScores`, `NameTags`,
`PlayerEntities`, `ShownPlayer`, `ShieldSettings`), packet rewriting in `platform-spigot18/.../EspShield`, called by
`OutboundBridge`. What one client was sent of the others is its `ShieldView`.

This is not a check: nothing is detected or alerted. Every client is told less about **other players**, so ESP,
Nametags, ArmorHUD and health-display modules of cheat clients have nothing useful to show. Vanilla clients look the
same, except where noted below.

## What is rewritten

Only packets about entities this client was sent as players (`S0C SpawnPlayer`, Citizens NPCs included), and never
the client's own entity. Mobs, horses, armor stands and the client's own health (`S06 UpdateHealth`) are never
touched.

| Option (`anti-esp.`) | Default | Packets | What the client gets |
|---|---|---|---|
| `health` | on | `S1C EntityMetadata`, metadata in `S0C`, `S20 UpdateAttributes`; with `names` also `S3C UpdateScore` | Health (index 6) is always 20.0. A player at or below 0 keeps the real value, so the death animation plays. Absorption (17) is 0. The maximum health is not sent. Scores that tell a health are 20 (below). |
| `effects` | on | `S1D EntityEffect`, `S1E RemoveEntityEffect`, metadata, `S20` | Effect packets are dropped; potion particle color (7) and ambient flag (8) are 0. Index 0 (flags, invisibility) is untouched. The movement speed is not sent: its modifiers name Speed and Slowness. |
| `equipment` | off | `S04 EntityEquipment` | Armor and held item keep their type. Items with durability are sent undamaged; for other items the damage value is the variant (wool color, potion type, notch apple, skull type) and is kept. A stack is sent as one item: vanilla draws no number on it. All NBT goes, enchantments included, except an empty `ench` list on enchanted gear (glint only, no enchantment or level), `display.color` (dyed leather, so team armor still looks right), `SkullOwner` (worn heads) and `BlockEntityTag` (banner patterns). |
| `names` | on | `S38 PlayerInfo` (add, display name, remove), `S0C`, `S13`, `S15`, `S17`, `S18`, `S1B`, `S1C`, `S3E` (read only) | Other connected players are added under one shared name (`fake-name`, default `ANTICHEAT`), same UUID and skin; its own nametag is hidden by a client-only team. The real name is drawn at vanilla's height by an invisible armor stand that follows the player, and is the tab entry's display name. |
| `fake-name` | `ANTICHEAT` | | 1-16 of `A-Z a-z 0-9 _`; anything else falls back to `ANTICHEAT` (logged). |

Defaults (the owner, 2026-12-20): health, effects and names on, equipment off. Health and effects change nothing a
vanilla player can see on another player, except that other players' potion particles disappear.

### When a value changes

The server sends a health, an absorption or a potion color each time the real one changes, and the replaced value is the
same every time. It is therefore sent once: an entry the client holds already is left out, and a packet with nothing else
in it is not sent (`ShownPlayer`). A new entity (`S0C`) starts from nothing, and after a death (`S19` status 3, where the
client sets the health to 0 itself) the next health is sent.

### Scores

A server can show health on the scoreboard: hearts (criterion `health`) or a number, below the name or in the tab list.
Vanilla looks that number up under the profile name, so with `names` it draws none for the others, and what the server
sends under the real name only serves a client that reads the packet. `HiddenScores` sends such a score once as 20 (0
or less stays), for players who are on the server. Not touched: the viewer's own score, NPCs, lines of text, and every objective
in a sidebar, which vanilla draws with all its names. If an objective moves to a sidebar, the real scores follow at once.
Without `names`, and for 1.7 clients, the client draws these scores, and they stay as the server sends them: remove such
objectives if health matters.

### Names

What a Nametags or Teams module reads is the entity's name: the profile name from `PlayerInfo` and the scoreboard
team of that name. Every other player is therefore sent under the same name, so:

- **Nametags** draws `ANTICHEAT` over every player. Health is fake (`health`).
- **Teams** (scoreboard or name color) finds no teammate: the shared name is only in the client-only team
  `cryon-names`, which the viewer is not in, and carries no color.
- **Friend lists and target filters keyed by name** match everyone or no one.

Legit players still see who is who:

- **Over the head, at vanilla's height**: `cryon-names` (the fake name alone, nametag visibility `never`, sent once
  per scoreboard after the first renamed tab entry) stops vanilla from drawing `ANTICHEAT`; Nametags modules ignore
  team visibility. An invisible marker armor stand carries the label vanilla would draw: team prefix, real name,
  suffix. The 1.8.9 client sizes a marker 0 x 0 (`EntityArmorStand`, checked in the 1.8.9 client jar) and draws its
  label 0.5 above its feet; vanilla draws a player's at 1.8 + 0.5. The stand therefore stands 58/32 above the
  player (1.8125, 0.4 mm higher than vanilla) and gets the same relative moves and teleports (+58/32), so the
  client's `serverPos` of both stay that far apart and both interpolate in 3 steps. No gravity flag: the client never
  moves it by itself. While the player sneaks the stand drops 4/32 with it (`RenderPlayer` draws a sneaking player
  0.125 lower) and its label is dimmed, not through walls, as vanilla. The label follows the team's nametag
  visibility (`never`, `hideForOtherTeams`, `hideForOwnTeam`) and is hidden while the player is invisible (unless a
  teammate may see friendly invisibles). Team changes update it at once.
- **On a vehicle**: the server stops moving a riding player, so the stand rides the player meanwhile (label about
  0.45 lower than vanilla) and gets off with it.
- **Tab list**: the entry's display name is the same label (unless the server set its own display name).
- Chat, kill messages, `/msg` and tab-complete are not touched.

Stands use negative entity ids (`Integer.MIN_VALUE + player id`), are sent silently after the player's packet and
go in the same `S13` that destroys the player. Cost per viewer: one extra relative move per relative move of a
renamed player (one reused packet object per stand, no allocation in the shield), one teleport per teleport.
Scoreboard teams are read, never rewritten.

- `names` is read when a client logs in and kept for the whole connection: switching it only affects players who
  join afterwards.
- The server sends its teams, objectives and scores with the login, before the session starts in the join event.
  `EspShield.beforeSession` reads them from the first packet on.
- 1.7 clients (ViaRewind) keep real names: ViaRewind turns armor stands into holograms of other entities, whose
  label height differs.
- The viewer's own entry, NPCs and fake tab entries (UUIDs without a connection) keep their names.

## Ordering and threads

`OutboundBridge` runs at PacketEvents MONITOR priority (after every other plugin) and feeds the core first; the shield
runs at the end of the same call. Checks, traces and `/ac debug` therefore always see the real values.

PacketEvents decodes the bytes being sent to one connection, so every connection rewrites its own copy: a packet the
server broadcasts to many trackers is never shared, and the server's packet object is never modified. A packet is
re-encoded only when something actually changed; metadata, equipment and effect packets are skipped after reading
just their entity id when it is not a player. All state (player entity ids, pseudonyms) belongs to the viewer's
network thread; the name lookup (`SessionRegistry.onlineUuid`) is a concurrent map. No Bukkit API is used. If a packet
cannot be rewritten it is sent unchanged and the error is logged once.

## Known leaks and gotchas

- **Positions are not hidden.** Box/tracer ESP still works: every tracked player's position is sent. Hiding it would
  need server-side visibility culling (not sending players the client cannot see), which this does not do.
- **Enchanted or not** is visible through the glint (empty `ench` list), like for a vanilla player. Which
  enchantments and levels are never sent.
- **The real name is still sent**, on purpose: in the stand's custom name, the tab display name, chat and kill
  messages. A cheat written against this shield can match a stand to the player under it. What the name spoof breaks is
  the standard Nametags and Teams modules, which read the entity's own name.
- **Below-name scores** (`belowName` objective) are not drawn: they belong to the player's own nametag, which the
  hiding team turns off. In the tab list the others have none either.
- **The tab list** sorts by team then profile name; with one shared name, other players appear in arrival order.
- A player whose `PlayerInfo` arrives after its spawn packet (some vanish or NPC plugins) gets no stand and shows the
  fake name over its head until it is spawned again.
- A real player named like `fake-name` puts every other player in that player's team for the client.
- **Item and armor types are not hidden**: the client renders the same equipment packet a cheat reads, so a
  diamond chestplate must be sent as one.
- Damage values of non-damageable items are kept: a held potion still shows its type (needed for rendering).
- Equipment is only rewritten for players; armor stands holding gear are untouched.
- Clients joining through ViaVersion get the same rewrite (the shield works on the 1.8 packet). Requires more testing.

## Fixed after the first live test (2026-10-21)

- Effects were still visible: `OutboundBridge` decodes effect packets first, which consumes the buffer, so the
  entity-id peek read past the end and the shield gave up. Effect packets now reuse the decoded wrapper.
- Armor tier was still visible by design; a `leather-armor` disguise was tried and removed (legit players saw
  leather too).

## Changed after the second live test (2026-10-22)

- The dummy glint enchantment (shown as Protection I by ArmorHUD) is gone: enchanted gear is sent without any
  enchantment, so cheats cannot tell enchanted gear apart. `keep-glint` and `leather-armor` were removed.

## Changed after live play (2026-10-26)

- Legit players missed the glint on others' gear. Enchanted gear now gets an empty `ench` list: the 1.8.9 client
  draws the glint for any list under `ench`, and ArmorHUD/ESP read zero enchantments. What leaks is only "enchanted
  or not", which a vanilla player sees anyway.

## Fixed 2026-12-26 (#242)

Real values that still reached other clients, each with a test (`EspShieldTest` plays the server's bytes through the
bridge, `LiveShieldTest` a second client on a real server):

- `health`: the maximum health (`S20`), health scores below the name and in the tab list, and the moment a health or an
  absorption changes.
- `effects`: Speed and Slowness as modifiers of the movement speed (`S20`), and the moment an effect comes or goes.
- `equipment`: how many of an item are left in the hand.
- `names`: teams the server sends with the login were not read, so a prefix was missing and a name tag the server hides
  was drawn until the team changed.
- A metadata or equipment packet that the bridge had decoded before went out as it was.
