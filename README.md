# Undying Dominion

A multiplayer necromancer RTS in the browser. Summon skeletons, raise everything that dies into your
own legion, fuse warriors into a Skeleton King, and outlast every rival necromancer in a fog-shrouded
barrow.

The necromancer belongs to the story campaigns. Against other players, each player fields one of 19
**commanders** instead (see Commanders).

One authoritative Java server runs the world at 10 ticks a second and speaks JSON over WebSocket.
The browser client is plain JavaScript on a canvas, with no build step. Anything that speaks the
protocol can play, including bots.

> Early vertical slice. The core loop is playable and solo campaigns can be saved; art and balance are still to come.

## Quick start

Requires JDK 21 and Maven 3.9+.

```bash
cd server
mvn package
java -jar target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar
```

The terminal becomes the server dashboard. Open <http://localhost:5000>, pick a name and rise.
Open a second tab to fight yourself.

Run it from the `server/` directory and the client is served straight from
`src/main/resources/public`, so client edits show on a browser refresh without rebuilding.

### Docker

From the repository root, with Docker:

```bash
docker compose up -d
```

The Dominion listens on <http://localhost:5050>, and on port 5050 of this machine for everyone on
the network. Saves and logs go to the `dominion-data` volume (logs in `/data/logs`), so they survive rebuilds and restarts. The
container has no dashboard. `docker attach <container>` reaches the plain console, and Ctrl-P
Ctrl-Q detaches. Options go after the image name or in `command:` in `compose.yaml`. For example,
mount a campaign folder read-only at `/campaign` and pass `--campaign /campaign`, then later
`--resume <name>`. The image runs as an unprivileged user, and it holds only the server: campaign
content is mounted, never built in.

Without Compose:

```bash
docker build -t undying-dominion .
docker run -p 5050:5050 -v dominion-data:/data undying-dominion
```

### Server options

| Flag | Long form | Default | Meaning |
|---|---|---|---|
| `-p` | `--port` | `5000` | Listening port |
| `-m` | `--map` | the Sundered Barrow | Map file, or `classpath:/maps/<name>.properties` |
| `-mc` | `--max-clients` | `8` | Most necromancers at once |
| | `--seed` | random | Seed the world for a repeatable game |
| | `--no-wild` | off | No wild creatures |
| | `--plain` | off | Plain line console instead of the dashboard |
| | `--campaign` | none | Play a story campaign from a folder instead of a free-for-all (see Campaigns) |
| | `--resume` | none | Carry on from a saved game instead (see Saving). Takes its campaign from the save, so it can't be combined with `--campaign` or `--map` |
| | `--match` | off | Run timed matches of this many minutes, 1 to 60, on the `--map` (see Matches). Anything else is refused with `--match takes 1 to 60 minutes`, and with `--campaign` or `--resume` it's refused with `--match plays on a map; drop --campaign and --resume` |
| | `--teams` | `1` | With `--match`, play in teams of this size, 2 to 4, under four banners (see Matches, Teams). `1` is every commander for themselves. Anything else is refused with `--teams takes 1 to 4`, and without `--match` with `--teams needs --match` |
| | `--match-minutes` | `10` | On a plain start, the length of the match world's matches, 1 to 60; `0` runs no match world (see Matches). Anything else is refused with `--match-minutes takes 0 to 60 minutes`, and with `--match`, `--campaign`, `--resume` or `-m` it's refused with `--match-minutes is for a plain start, which runs every mode` |
| | `--db` | `undying-dominion.db` | The SQLite file saved games and match results are kept in |
| | `--grace` | `30` | Seconds a dropped player's place is kept for them to rejoin, 0 to 3600. `0` removes them as soon as their connection drops |
| | `--log-dir` | `logs` | The folder `server.log` and `client.log` are kept in (see Logs); `none` keeps no log files |

## How to play

| Input | Action |
|---|---|
| `W` `A` `S` `D` | Walk your necromancer, diagonals included. The camera follows it |
| Left-drag, left-click | Select your units. Shift adds. Double-click selects every unit of that kind on screen |
| Right-click | Move, or attack the enemy under the cursor. Right-click the minimap to march there |
| `1` `2` `3` `4` | Summon a Skeleton Warrior, Grave Warden, Skeleton Archer or Lich beside your necromancer. Once a campaign teaches the Skeleton Mage it takes `4` and the Lich moves to `5` (the keys go by cost) |
| `C` then click | Attack-move: march there, fighting anything met on the way |
| `R` then click | Raise the corpse there into your legion. Shift-click to keep raising |
| `F` | Fuse five selected Skeleton Warriors standing together into a Skeleton King |
| `X` | Corpse Explosion: your weakest stored corpse is in hand at once (the skull or `Esc` opens the picker for any other; with nothing stored, choose one near your necromancer), then choose its target. It grows with your level: up to 5 it bursts, hurting every enemy around it; from 6 you pick the one enemy it strikes; from 9, up to three that share a bigger blast. Stronger corpses hit harder |
| `V` | Bone Armor, once a campaign teaches it: an 80 shield on your necromancer for 12 s, for 25 soul, then 30 s to cool. Its tile shows the seconds left |
| `Z` then click | Slow Curse, once a campaign teaches it: every enemy within 3 tiles of the tile you click moves at half speed for 6 s, for 30 soul, then 20 s to cool. Cast within 8 tiles of your necromancer |
| `B` | Collect the strongest corpse within reach into your ossuary (3 at level 1, up to 7), to detonate later and elsewhere; when it is full, the weakest held is thrown out for a stronger one |
| `M` | Mend: the selected units stand still until they are whole again |
| `T` | Grave Wardens lay a hidden bone trap and step forward off it |
| `G` | Gather the selected units to your necromancer, or the whole legion when none are selected. Hold to keep them following |
| `H` | Stop. A unit left idle guards that spot: it fights what comes within its reach, then walks back, rather than chasing from fight to fight |
| `Delete`, twice | Dismiss the selected units from your legion, freeing their slots (they crumble; no corpse, no refund) |
| `P` | Pause the world for everyone. Anyone can resume, with `P` or the Resume button |
| `Q` / `E` | Select your whole legion / your necromancer |
| `Space` | Return the camera to your necromancer and follow it again |
| Arrows, middle-drag, minimap | Look around freely (stops following). Mouse wheel zooms |

### The rules

- **Soul energy** pays for everything. It trickles back while your necromancer lives, and every kill
  pays out more.
- **Your legion** is capped at 8 + 2 per level. Kills earn experience, and each level raises the cap
  and your soul reserve. Only what you **summon** counts against the cap.
- **Everything that dies leaves a corpse**, and it stays until someone uses it. The world keeps its
  newest 400, so as more pile up the oldest fade and finally crumble. Units walk straight over them.
  Any necromancer within 6 tiles can raise one, whoever it belonged to: raise a rival's Lich and it
  fights for you. Corpses you could raise right now wear a green ring, and in raise mode each one is
  labelled with what it is and its cost.
- **The raised take no room in the legion**, but they last only as long as their master's power
  holds them: **2 minutes plus 30 seconds per level** of the necromancer who raised them. Then it returns to the dead, leaving no second corpse. Its tooltip shows the time left,
  and a ring drains around it in its last 30 seconds. Only summoned warriors can fuse into a
  Skeleton King. The HUD shows how many you have raised next to your legion.
- **If your necromancer falls**, your whole legion crumbles into corpses for the others to take. You
  rise again elsewhere after six seconds with half your soul.
- **Bodyguards.** When an enemy hurts your commander, up to five of your nearest fighting units within
  12 tiles that are idle or attack-moving step between it and the attacker and fight it. They go back
  to what they were doing once the attacker is dead, gone from sight or more than 10 tiles off, or
  5 seconds after the last blow; any order you give one ends its duty at once.
- **Mending and trap-laying are commitments.** A unit doing either ignores orders until it finishes,
  and a Grave Warden laying a trap takes double damage.
- **Traps are hidden.** Enemies only notice one within a quarter of their vision range. A trap hurts
  whoever steps on it, including its owner's own units. Your units route around your own traps, and a
  warden with no room to step off its trap springs it.
- **Fog of war.** You see what your units see, and ruins block sight. The server never sends you
  anything under your fog.
- **Elements.** A strike is physical unless its unit has an element: fire, ice, lightning or wind
  (and holy). A creature can be immune to an element (it takes none) or resist it (it takes half);
  hover it and the tooltip lists both. The first time one of your strikes can't hurt something, a
  notice says so: `Ember Sprite is immune to fire damage.` An **intangible** unit (a hollow ring over
  its health bar) takes nothing from physical strikes while it lasts.
- **The Slow Curse** (`Z`, once a campaign teaches it) slows every enemy within 3 tiles of the tile
  you aim at by half for 6 seconds. It slows their walking only, never your own units or allies, and
  a creature that can't be controlled (an unstoppable boss) shrugs it off. While it is in hand the
  dashed square is its reach from your necromancer and the violet square is where it lands.
- **Pickups.** A campaign can lay things on the map to be picked up, such as a berry that restores
  soul energy. Your necromancer takes one by walking onto it, never your legion. Every player sees
  them, fog or not; hover one for its name.
- **The Skeleton Mage** (60 soul, once a campaign teaches it) rises as one of four, picked at
  random: a fire or lightning mage hits one target for 16; an ice or wind mage hits for 11 and
  splashes the tiles around it. Each wears its element's colour, a ring and a badge with its mark,
  and takes half from the four elements. A raised mage keeps its element.

| Unit | Summon | Raise | Role |
|---|---|---|---|
| Skeleton Warrior | 20 | 12 | Melee line. Five fuse into a King |
| Grave Warden | 25 | 15 | No attack. Lays bone traps |
| Skeleton Archer | 30 | 18 | Range 5, fragile |
| Skeleton Mage | 60 | 36 | Range 5, fire, lightning, ice or wind. Taught by a campaign |
| Lich | 70 | 40 | Range 4, splash damage |
| Skeleton King | fusion | 150 | Huge melee with splash |
| Dire Wolf | wild | 10 | Fast wild melee that roams the map |
| Fallen Knight | wild | 25 | Tough wild melee |

| Terrain | Movement | Sight and missiles |
|---|---|---|
| Ruins | blocked | blocked |
| Forest | normal | blocked |
| Swamp | half speed | clear |
| Abyss | blocked | clear |

## Commanders

In the free-for-all every player is a commander: their own unit on the field, an energy pool named
for them, a **retinue** they summon or call with `1` `2` `3`, three abilities and a passive. The
necromancer walks only in the campaign.

| Role | Commanders |
|---|---|
| Summoner | Aurelle, the Dawn Rider · Hollin, the Paper Binder |
| Caster | Brisa, the Elementalist · Morrow, the Hexer · Calder, the Ward Mage |
| Front line | Thessa, the Grove Knight · Dunstan, the Bulwark · Osric, the Lightward · Lucan, the Sunward |
| Fighter | Ignar, the Pyre Champion · Garrick, the Berserker · Seren, the Bright Blade · Liora, the Flame Dancer |
| Assassin | Vey, the Shade · Kestrel, the Knife |
| Support | Elowen, the Grove Elder · Rowena, the Spring Elder · Pell, the Seer · Varro, the Warlord |

- **Picking.** Join with a `commander` to field that one; join without and you get one at random,
  with a notice naming it. `pick` chooses who you rise as after your next fall.
- **Abilities** sit on `R` (basic), `F` (utility) and `X` (signature), the necromancer's raise, fuse
  and explode keys. Each has an energy cost and a cooldown. Summons, calls and casts all spend the
  same energy, so every kit trades a bigger retinue against more abilities. Cooldowns clear when you
  rise.
- **Statuses** such as ward, haste, root, silence, seal and stealth last a few seconds, and two of
  the same kind don't stack: the stronger stays. A stealthed unit is hidden from other players
  unless one of their units stands next to it, a commander who sees through stealth is near, or a
  reveal covers it.
- **No corpses.** Nobody can raise the dead in a free-for-all, so the dead leave nothing behind.
- Every kit's numbers are in `server/src/main/resources/commanders/roster.json`. A commander's
  `unit` or a retinue entry may carry `"movement"` (`GROUND` by default, `CLIMBS` or `FLIES`, as for
  campaign creatures below); every shipped kit walks. `structure`, `blocksSight` and `descend` are
  for campaign creatures only, and the server won't start with
  `roster.json: {id}.unit: {field} is for campaign creatures`, or for a retinue entry
  `roster.json: {id}.retinue[{n}]: {field} is for campaign creatures`.

In the browser, the join screen lists the 19 by role with a card for each: stats, retinue,
abilities and passive, each ability described from its own numbers. Press `R`, `F` or `X` to cast;
an ability that needs a target shows its range as a dashed square, then takes a click (or a tap) on
the tile or unit. A fallen commander can pick who rises next with **Rise as…**. On a phone the game
is always landscape: held upright, the page draws itself turned.

## Matches

Start the server with `--match <minutes>` and it runs matches instead of an open free-for-all:
players gather in a lobby, fight a timed match on a fresh world, see the results, and go back to the
lobby for the next one. A `--match` server is a dedicated match server on its `--map` (the default
map when none is given), with no other modes. In the browser, the lobby lists every player with their
commander and a ready mark, with **Ready** and **Pick another**; a running match shows its clock, your
place and score, the leader, your rise and every commander's score; and the match ends with the
final-blow highlight and the results.

A plain start runs matches too, beside the free-for-all: its **match world** is made at start-up on
the default map, with its lobby open, and plays matches of `--match-minutes` (10 by default; `0`
leaves it out). A `join` with `"mode": "match"` lands in its lobby, and everything below holds there
as on a `--match` server. With no match world, that join answers `Matches are off on this server`.
The title screen's **Match** tile opens its lobby, and reads *Under way* or *Results* while it
can't be joined. There, **Leave to title** in the lobby and on the results, or the match bar's
**Leave** (after a confirm; you're out of that match), goes back to the title screen.

```bash
java -jar target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar --match 10
```

- **The lobby.** The world is the home map, held still (`paused` with reason `lobby`). Players join
  and pick a commander, then send `ready`. The match begins when every connected player is ready and
  at least 2 are seated (with `--teams`, at least 2 teams have players and their sizes differ by at most
  one; see Teams), or when the host types `start` at the console, ready or not. A player who
  joins mid-lobby is not ready, and readiness resets each time the lobby opens. `ready: true` needs a
  pick first (join with a `commander`, or send `pick`); `ready: false` is always accepted. The host's `start` leaves anyone who never picked
  the commander they were given at random.
- **The match.** Everyone starts again on a fresh copy of the map: level 1, no kills, no legion, no
  wild creatures. Each commander **rises once**: the first fall leaves one rise, and the second puts
  that player out. An out player watches the whole map with no fog.
- **Score.** 5 points per enemy commander destroyed, 1 per other enemy unit. A retinue that
  collapses when its commander falls scores nothing.
- **Deciding the winner, in order.**
  1. **Last one standing:** when only one player is left in, they win, even over a higher score
     held by someone who is out.
  2. **At time up, the highest score wins.** If that score is shared, the tied players still in go
     to **sudden death**. If only one of them is still in, that one wins. If none is, they draw.
     Everyone still in falling in the same tick is decided on score, a draw if level.
  3. **Sudden death** lasts 3 minutes: only the tied players play on, with no rises, and everyone
     else is out. The last contender standing wins. When the 3 minutes run out, or every contender left
     falls in the same tick, the contenders draw.
- **Leaving.** A player who leaves, or whose connection stays dropped past their grace, is out and
  keeps the line they had in the standings. While a match runs or its results show, a new `join` is
  refused with `A match is under way. Join when it ends`; a `rejoin` with your token still takes your
  place back.
- **The end.** The world pauses with reason `over`. When a fall ended the match, the first 4
  seconds are the **final-blow highlight**: `match.finalBlow` names the victim, the killer and the
  tile. The out notice comes at once, and **the win notice follows when the highlight ends**. With no
  final blow (a win on score, a draw, or a player leaving), the win notice comes at once. The results
  show for 20 seconds, then a fresh lobby opens with `Back to the lobby. Ready up for the next match.`
- **No pausing.** A player's `pause` is refused in every phase of a match with
  `A match can't be paused`, and the browser has no pause button there. The host's console `pause`
  still stops the world, and only the console's `resume` lifts it: a player's `resume` is refused
  with `A match can't be resumed`.
- **Results** are recorded in the `--db` file, one row per match: when, the map, how long it ran,
  the winner (none for a draw) and every player's standing. The host's `results` lists the last 10.

### Teams

Start a match server with `--teams <size>` (2 to 4) and it plays a **team battle royale**: the same
lobby, match and results, with players on teams instead of alone. With `--teams 1` (the default)
everything above holds as written.

```bash
java -jar target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar --match 10 --teams 2
```

- **Four banners.** There are always four teams: **Dusk** (violet), **Moss** (green), **Blood** (red)
  and **Tide** (cyan), each with up to `--teams` players. A joiner goes to the team with the fewest
  players, ties to the lowest number, so the first four joiners spread over all four banners. In the
  lobby, `{"command":"team","team":2}` moves you to Moss and clears your `ready`. A full team answers
  `That team is full`, and a server without teams answers `Teams are off in this match`. Once every
  team is full, a `join` is refused with `Every team is full`.
- **Starting.** Readiness starts the match when every connected player is ready, at least 2 teams have
  players, and team sizes differ by at most one. The host's `start` starts uneven teams too (3 against 1),
  but never one team alone: it answers `A match needs at least 2 teams`. The match begins with
  `The match begins: 10 minutes, 2 teams. Each commander rises once.`
- **Team-mates.** Your units take your team's colour. Team-mates share sight, can't hurt each other, and
  heal, shield and buff each other. You can't command a team-mate's units. A team starts together:
  each commander starts, and rises, within 3 tiles of its lowest-id living team-mate's commander,
  and otherwise 6 tiles clear of every enemy commander.
- **In and out.** Each commander still rises once. A team is in while any member is. When a team's
  last member is put out, everyone is told `Team Moss is out.` An out player whose team fights on
  sees only what the team sees; once the whole team is out, they see the whole map.
- **Deciding the winner** reads as above with "team" for "player". A team's score is its members' sum,
  leavers included. Wins read `Team Dusk is the last team standing.` or
  `Team Dusk wins the match with 12.` A tie at time goes to sudden death between the tied teams
  (`Time. Team Dusk and Team Moss are level on 12. Sudden death: no rises, last team standing wins.`), and if that runs out,
  `The match is drawn between Team Dusk and Team Moss.` The final blow is the fall that put the
  second-to-last team out.
- **Results** name the team (`match.winner` is `Team Dusk`, and `match.winnerTeam` is its number), and
  teams are kept when the lobby reopens, so the same sides can rematch.

### Home and away

A Dominion's home map is its `--map`, and whoever runs the server is its host. Two players can play
a **series**, two matches between the same players: leg one on one player's Dominion and leg two on
the other's, each joining the other's server. The series goes to the higher total score over both
legs, with leg wins as the tiebreak. Each host records only its own leg, so the players read the
series off both hosts' `results`.

### Playing a match from a bot

1. Connect to `ws://<host>:<port>/ws` and send `join` with a `name` and a `commander` (an id from
   `GET /roster`), and on a plain start `"mode": "match"`. Keep the `welcome`'s `token` for `rejoin`.
2. Every `state` carries `match`. While `match.phase` is `lobby`, send
   `{"command":"ready","ready":true}`. You can send it straight after `join`: it is applied once the
   join has landed, and the latest value sent wins. `{"command":"ready","ready":false}` stands down.
3. When the match begins you get a **second `welcome`** for the fresh world, with the same
   `playerId`, then states with `match.phase` `running` and the notice `The match begins: 10
   minutes. Each commander rises once.` Play as in a free-for-all. Watch `match.endsIn` for the
   clock, `match.you.score`, `match.you.risesLeft` (1, then 0 after your first fall) and
   `match.standings` for everyone else.
4. If the phase turns `sudden-death`, `match.contenders` lists the player ids still fighting. If
   you're not among them, `match.you.out` is true and you can only watch.
5. In `over`, read `match.winner` (null for a draw), `match.draw` and `match.finalBlow`. In a team
   match, also `match.winnerTeam`; `match.you.team` and each `match.standings[].team` say who your
   team-mates are, and `match.teams` lists each team with its score. Send `team` in the lobby to move.
   `match.highlightFor` counts the highlight down to 0, and `match.endsIn` counts down to the lobby.
6. Back in the lobby you get another `welcome`, `match.phase` is `lobby` again and nobody is ready:
   send `ready` for the next match.

## Play on Android

The app plays the same game as the browser, fullscreen and always landscape, and finds a server on
your network by itself.

1. **Build it** (needs the Android SDK, `ANDROID_HOME` set): `scripts/apk.sh`. It prints the path to
   `dist/undying-dominion.apk`.
2. **Install it.** With the phone plugged in and USB debugging on: `adb install -r dist/undying-dominion.apk`.
   Or copy the file to the phone and open it, allowing installs from that app when Android asks.
3. **Start the server on your PC** as usual (`java -jar …`). While it runs, it announces itself on the
   network every 2 s (UDP port 5001; `--no-beacon` turns that off).
4. **Open Undying Dominion on the phone.** Your PC is listed under *Find a Dominion* with the modes
   it offers (*Free-for-all · Campaign · Match* on a plain start) and how many are playing; tap it. The app
   remembers it, so next time it's one tap on **Rejoin**.

If nothing is listed, the phone and PC aren't on the same network, or the Wi-Fi keeps devices apart
(common on guest and campus networks). Connect the PC to the phone's hotspot, or type the address
the server's dashboard shows. On the phone, Back asks before leaving a game.

## Server dashboard

Started in a terminal, the server takes over the window with a live dashboard:

- **World:** the whole battlefield without fog, two tiles per character cell, with every unit, corpse
  and trap.
- **Necromancers:** level, soul, legion, kills and deaths for each player, and below them the
  count of every side's units: `undead {n} · wild {n} · corpses {n} · traps {n}`, with
  `· allies {n}` and `· rivals {n}` after the undead in a campaign that has them.
- **Log:** joins, leaves, warnings and the output of your commands.
- **Header:** the port, the tick time, a link other players on your network can open, and who has
  paused the world, when someone has. A campaign shows its chapter there, and a match server (or, on
  a plain start, the match world while it's the one drawn) its headline instead: `Match · {phase} · {m:ss} · {leader} {score}`, for example
  `Match · running · 4:12 · Vesper 7` (in a team match, the leading team: `Match · running · 4:12 · Team Dusk 12`), with the match clock (the full length in the lobby, the time
  to the lobby in `over`).
- **Worlds** (on a plain start): every world running, the free-for-all first, then the match world,
  then each player's campaign, with the one drawn marked: `Worlds  ▸ Free-for-all 2 · Match 3 · Campaign · Lin`. Press `[` or `]`
  to watch another. The panels, purging and console commands all follow the world drawn.

| Key | Action |
|---|---|
| `↑` `↓` | Select a necromancer |
| `[` `]` | On a plain start: watch the previous or next world |
| `p` | Purge the selected necromancer (asks to confirm): their legion crumbles and they are disconnected |
| `o` | Open the game in your browser |
| `:` | Type a console command: `players`, `dump`, `pause`, `resume`, `purge <name>`, `chapter <n>`, `start`, `results`, `save <name>`, `save --force <name>`, `saves`, `help` |
| `q` | Close the Dominion (asks to confirm) |

`dump` lists the units by side and type, each side by its name: a player's, `wild`, `ally`, or a
rival team's label from the chapter's `rivals` (`rival team {n}` for a team the chapter doesn't
list), and `?` for a unit whose player has left.

The dashboard needs a terminal of at least 94 x 26, or 94 x 27 on a plain start for the Worlds line. When output isn't an interactive terminal (piped,
a service, a container without `-t`), or with `--plain`, the server runs a plain line console instead,
reading the same commands plus `quit` from standard input.

On a match server, `start` starts the match from the lobby, ready or not. On a plain start, `start`
and `results` work from any world's console and go to the match world; the plain console says so
as it starts: `* Matches of 10 minutes in the match world: players ready up in its lobby, or type start.` It answers
`A match needs at least 2 commanders` with fewer seated (with teams, `A match needs at least 2 teams` with only one), and `A match is already under way` outside
the lobby. `results` prints the last 10 recorded matches, oldest first, so the newest is the last block
printed and stays in view at the bottom of the dashboard's log pane:

```text
2026-11-28 18:00 SAST · default · 4:12 · Vesper won
    Vesper · 10 · 2 kills · 2 commanders · in
    Corvin · 3 · 3 kills · 0 commanders · out
2026-11-29 19:30 SAST · default · 13:00 · drawn
    Corvin · 5 · 1 kill · 1 commander · in
    Vesper · 5 · 5 kills · 0 commanders · in
2026-11-30 20:10 SAST · default · 5:12 · teams of 2 · Team Dusk won
    Vesper · Dusk · 7 · 3 kills · 1 commander · in
    Brann · Dusk · 5 · 1 kill · 1 commander · out
    Corvin · Moss · 4 · 4 kills · 0 commanders · out
    Ilse · Moss · 2 · 2 kills · 0 commanders · out
```

Each match reads when (in the server's time zone), map, length, `teams of {size}` for a team match,
and the winner or `drawn`, then every player's name, team (in a team match), score, kills, commanders destroyed (`commanders`) and whether they were still in. With none it prints
`No matches recorded.` Elsewhere (a campaign server, or a plain start with `--match-minutes 0`) both
answer `This Dominion is not running matches.`

## Web API

`GET /api/world` returns the map and the scoreboard as JSON. Unit positions are deliberately left out
so the API can't be used to see through the fog.

`GET /modes` returns what this server offers, for the title screen:

- the free-for-all, with how full it is;
- the campaign, with its saves to continue (or why there's none);
- the match world, with its phase and whether a join would be taken now, for example
  `{"id":"match","open":true,"phase":"lobby","minutes":10,"players":1,"max":8,"endsIn":null}`. While a
  match runs or its results show, `open` is false with `"reason":"A match is under way. Join when it ends"`
  and `endsIn` counts that phase down; a full lobby gives `"reason":"No more space in this world"`; with
  `--match-minutes 0` the entry is `{"id":"match","open":false,"reason":"Matches are off on this server"}`.

A plain start runs every mode at once: one shared free-for-all, one match world, and a private world for each player
who starts or continues the campaign. That world autosaves as `{name}-auto` when its player leaves.
The campaign is read from `story/arc1` beside the server, or from `--campaign-folder <dir>`.
`--max-campaigns <n>` (default 4) caps how many campaign worlds run at once.

`--campaign`, `--resume` and `-m` still give a single-mode server, as before.

`POST /log` takes what a client reports for `client.log` (see Logs): at most 16 KB of
`{"session": "k3f9x2", "name": "...", "entries": [{"t": 1764517212345, "level": "info", "event": "ws-open", "data": {}}]}`,
with at most 50 entries, `level` `info` or `error` and `event` up to 40 of `a-z`, `0-9` and `-`. It answers
`204`, or `400` for anything else, `413` over 16 KB and `429` after 60 posts in a minute from one address.

`GET /roster` returns `{"roster": [...], "unitTypes": {...}}`: every pickable kit, as in the welcome,
and the unit types they name, so a join screen can show them before connecting. A campaign answers
with both empty.

## Protocol

Connect a WebSocket to `ws://<host>:<port>/ws`. Every client message is a JSON object with a
`command`:

```json
{ "command": "join", "name": "Vesper", "commander": "BULWARK" }
{ "command": "rejoin", "token": "q3V9cX0bTqKk1yH6m2wJ8A" }
{ "command": "summon", "unit": "SHIELDBEARER" }
{ "command": "pick", "commander": "HEXER" }
{ "command": "cast", "ability": "shield-bash", "target": 41 }
{ "command": "cast", "ability": "withering-curse", "x": 21, "y": 9 }
{ "command": "cast", "ability": "iron-stance" }
{ "command": "move", "units": [4, 7], "x": 20, "y": 11, "attackMove": true }
{ "command": "attack", "units": [4, 7], "target": 31 }
{ "command": "stop", "units": [4] }
{ "command": "raise", "corpse": 12 }
{ "command": "explode", "corpse": 12 }
{ "command": "fuse", "units": [4, 5, 6, 8, 9] }
{ "command": "mend", "units": [4] }
{ "command": "trap", "units": [10] }
{ "command": "dismiss", "units": [12] }
{ "command": "pause" }
{ "command": "resume" }
{ "command": "reading", "open": true }
{ "command": "save", "name": "crypt", "force": false }
{ "command": "ready", "ready": true }
{ "command": "team", "team": 2 }
```

`join` takes an optional `commander` (an id from the welcome's `roster`); a campaign ignores it.
`summon` takes a type from your commander's retinue; another answers with the notice
`Skeleton Warrior doesn't answer to Dunstan.` `cast` names an ability of your kit, with `target`
(a unit id) for one aimed at a unit, `x` and `y` for one aimed at a tile, and neither for one cast
on yourself. A cast that can't go off spends nothing, and a notice says why: `Hexfire is ready in
4s.`, `Not enough Mana for Hexfire.`, `Too far for Hexfire. Move within 5 tiles.`,
`You can't see that target.`, `You are silenced.`, `You are rooted.` (a dash while rooted) and so on.

`rejoin` takes back your place after your connection drops: send it instead of `join`, with the
`token` from your last `welcome`. You get the same necromancer, legion, soul and record, and any
notices from while you were away. Your place is kept for 30 seconds (`--grace`). While you're
away your units keep their last orders and can still be killed, your name stays taken, and you
still count toward the player limit. If every player is away, the world pauses until someone
comes back. Rejoining while another socket still holds your place moves you to the new socket, and
the old one is closed with the reason `Taken up in another window`. Once the grace runs out, or
the host purges you, the token stops working.

Any player can `pause` the world for everyone, and any player can `resume` it. On a match server a
player's `pause` is refused in every phase with `A match can't be paused`, and a player's `resume` with
`A match can't be resumed`; the host's console `pause` and `resume` still work. A pause also lifts
when the player who paused leaves, which for a dropped connection is when their grace runs out. `reading` reports a story card opening and closing. A lone
player reading pauses the world until the card is closed, but with others in the game it runs on.
`dismiss` lets units go from your legion to free their slots. They crumble to nothing: no corpse,
no soul back, and no kill for anyone. It works on units that are rooted, and never on your
necromancer. The reply is a notice, `Dismissed 2 from your legion.`
`ready` readies you up, or stands you down, in a match server's lobby (see Matches). A `ready: true`
without a pick answers `Pick a commander first` (`ready: false` is accepted); outside the lobby, `The match has already begun`; without a
boolean `ready`, `Could not parse arguments`; and on a server not running matches,
`Unsupported command`.
`team` moves you to another team, 1 to 4 (Dusk, Moss, Blood, Tide), in the lobby of a match server
started with `--teams` 2 to 4 (see Matches, Teams), and clears your `ready`. A full team answers
`That team is full`; a match server without teams, `Teams are off in this match`; outside the lobby,
`The match has already begun`; without an integer `team` from 1 to 4, `Could not parse arguments`;
and on a server not running matches, `Unsupported command`.
`save` saves a solo campaign (see Saving). The reply comes back as a notice in `you.notices`:
`Saved "crypt": chapter 2, The Hall.`, or a refusal such as `Saving only works in a story campaign`,
`Saving only works with one player in the world`, `Save names are 1 to 32 letters, digits, - or _`
or `A save called "crypt" already exists. Save again with force to replace it`.

The server sends four kinds of message:

- `welcome`, after a successful `join` or `rejoin`: your `playerId`, `name`, `token`, the map,
  the rules, the stats of every unit type (with its `movement`, `structure` and `blocksSight`, and
  `look` `STRUCTURE` for a gate or barrier), your `commander`'s kit and the `roster` of kits you may
  pick (empty in a campaign). The `token` is a 22-character secret for `rejoin`.
  It stays the same for as long as you hold your place, and it is sent only to you, so keep it
  private.
- `state`, every tick: your energy (`soul`, called `energy`), level, `commander`, the `next` one
  you'll rise as, each ability's `cooldowns` in seconds, and notices (`you`); the units (with their
  `statuses` and `shield`), corpses and traps you can see, what happened this tick (`events`, a `CAST` among them), the scoreboard (`players`: each necromancer's name, colour,
  level, kills, deaths, whether they're `alive`, and whether they're `away` with their place held), and `fog`, a base64 bitmask of
  visible tiles, one bit per tile, row by row, lowest bit first. If a client falls behind, it skips
  stale states rather than queueing them. While the world is stopped, `state` also carries
  `paused`: `{ "by": "Vesper", "reason": "player" }`, with `reason` `player`, `host`, `story`, `resume` (a resumed save waiting for its player),
  `away` (every player's connection has dropped, so no connected client ever sees it), or on a match
  server `lobby` and `over` (`by` is null for both).
  The tick stands still and `events` stays empty. A unit's `owner` is a player id, 0 for a wild
  creature, -1 for an ally, or -2 - team for a rival team (`team` its index in the chapter's
  `rivals`: -2 the first, -3 the second). A `DEATH` event's `b` is the owner of the killing blow: a
  player id, -1 for an ally, -2 - team for a rival team; 0 for a wild creature's blow, a blow from
  the unit's own side, and a unit removed without one (dismissed, a decoy whose time is up, a raised
  unit that returns to the dead). Only a player's `b` may be credited with the kill.
  On a match server every `state` also carries `match`:

  ```json
  {"match": {
    "phase": "over", "endsIn": 21, "minutes": 10,
    "you": {"score": 7, "risesLeft": 0, "out": false, "ready": false},
    "standings": [
      {"id": 1, "name": "Vesper", "score": 7, "kills": 3, "commanderKills": 1, "in": true, "ready": false, "away": false, "commander": "SHADE"},
      {"id": 2, "name": "Corvin", "score": 2, "kills": 2, "commanderKills": 0, "in": false, "ready": false, "away": false, "commander": "BULWARK"}
    ],
    "contenders": [],
    "winner": "Vesper", "draw": false,
    "finalBlow": {"victim": "Corvin", "by": "Vesper", "x": 17, "y": 9, "tick": 4412},
    "highlightFor": 1
  }}
  ```

  | Field | Meaning |
  |---|---|
  | `phase` | `lobby`, `running`, `sudden-death` or `over` |
  | `endsIn` | whole seconds left in the phase: the match clock, the sudden-death clock, or the time back to the lobby. `null` in the lobby |
  | `minutes` | the match length, from `--match` |
  | `you.score` | your score: 5 per enemy commander, 1 per other enemy unit |
  | `you.risesLeft` | rises you still have: 1 at the start, 0 from your first fall, and 0 in sudden death |
  | `you.out` | true once you're out of this match. Your `state` then has no fog: `fog` marks every tile visible, and `units` lists every unit |
  | `you.ready` | whether you're ready in the lobby. It clears as the match begins |
  | `standings` | every player in the match, leavers included, by `score` (highest first), then those still `in`, then name. `kills` counts every enemy unit destroyed, commanders included. `away` means their place is held while their connection is down. `commander` is the one picked in the lobby (`null` until they pick), and once the match begins the one fielded |
  | `contenders` | the player ids still fighting in sudden death, otherwise empty |
  | `winner` / `draw` | set in `over`. A draw has `winner: null` and `draw: true` |
  | `finalBlow` | in `over`, when a fall ended the match: the victim, the player credited (`by`, `null` if none), the tile and the tick. Otherwise `null` |
  | `highlightFor` | in `over`, whole seconds of the final-blow highlight left (4 down to 0). `0` with no final blow, and once the results should show |

  The match notices come in `you.notices`: `The match begins: 10 minutes. Each commander rises once.`
  (`1 minute` for one), `Corvin has fallen. One rise left.`, `Corvin has fallen and is out.`,
  `Time. Corvin and Vesper are level on 5. Sudden death: no rises, last one standing wins.`,
  `Vesper is the last one standing.`, `Vesper wins the match with 7.`,
  `The match is drawn between Corvin and Vesper.` and `Back to the lobby. Ready up for the next match.`
  Names are joined `A, B and C`, in standings order.
- `story`, in a campaign: a chapter's `briefing`, a line said mid-chapter (`say`), an `objective`,
  `victory`, `defeat` or the `finale`, with the chapter's title, objective and `lines`. An
  `objective` is sent to everyone when a stage of a chain of objectives is met and the next begins:
  its `objective` is the next stage's text, `lines` the finished stage's `say` (`[]` when none), and
  `step` (from 1) and `steps` say where the chain now stands, e.g.
  `{"type": "story", "kind": "objective", ..., "objective": "Slay the king", "lines": ["The king rises in the east."], "step": 2, "steps": 3}`.
  A `defeat`'s line says why: `Time has run out. The chapter begins again.`,
  `{label} has fallen. The chapter begins again.` or
  `{rival label} took the {boss label}. The chapter begins again.` During a campaign every
  `state` also carries `story`: chapter, objective (the current stage's), progress, `step` and
  `steps` (both 1 for a chapter of one objective), and `rivals`, the chapter's rival teams in order,
  each its `owner` (as units carry it) and `label`, e.g.
  `"rivals": [{"owner": -2, "label": "The Grey Lances"}]` (`[]` when it has none). A second `welcome` means the
  campaign has moved to the next chapter's map.
- `error`, when a message can't be acted on: `Unsupported command`, `Could not parse arguments`,
  `Join the Dominion first`, `You have already joined`, `No commander called WIZARD`,
  `The Necromancer walks only in the campaign`, `The campaign is played as the Necromancer`, `Too many of you in this world` (name
  taken), `A match is under way. Join when it ends` (a `join` while a match runs or its results show), `Pick a commander first`,
  `The match has already begun`, `A match can't be paused`, `A match can't be resumed`, `No more space in this world` (server full) or `That session has ended. Join again` (a
  `rejoin` whose token is unknown, expired or purged). After a refused `join` or `rejoin`, the
  socket stays open, so you can send `join` on it.

Coordinates are tiles, with `[0,0]` at the top-left.

The whole protocol is also published as an [AsyncAPI 3](https://www.asyncapi.com/) document: every
server serves it at `/asyncapi.json` (for example <http://localhost:5000/asyncapi.json>), with a
schema and an example for every message. A test sends every documented command to a real server and
checks every field the server sends against it, so the document can't drift from the code.

### A sample bot

`SampleBot` is an AI player that plays over this protocol and nothing else (it imports nothing
from the server). It joins as a commander (the Hexer unless you name another; a campaign makes it
the necromancer), casts its basic ability at the nearest enemy in range, summons its retinue (and
raises, as the necromancer) while its legion has room, sends the legion at the nearest enemy
commander or creature, keeps its own commander out of reach, and walks the map when there's
nothing to fight. If its connection drops it rejoins with its token; if its place is gone it joins
again. Start a server, then:

```bash
java -cp server/target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar \
  com.undyingdominion.bot.SampleBot ws://localhost:5000/ws Bonewright HEXER
```

Its source, `server/src/main/java/com/undyingdominion/bot/`, is the place to start a bot of your own.

## Maps

Maps are properties files. Obstacles are inclusive rectangles, `x1,y1,x2,y2`, and later keys paint
over earlier ones in sorted order:

```properties
map.width=48
map.height=32
obstacle.ruins.01=8,5,14,5
obstacle.swamp.1=10,22,16,27
obstacle.abyss.1=23,6,24,13
obstacle.rampart.1=0,20,53,21
```

The terrains are `ruins` (blocks movement and sight), `swamp` (slow going), `abyss` (blocks movement,
not sight), `forest` (blocks sight, not movement) and `rampart`, a wall top: to a walking unit it is
exactly ruins, but a climbing creature stands on it and sees and shoots out over the wall, and a
flying unit crosses it like any tile. A client that doesn't know a terrain draws it as ruins.

## Campaigns

A campaign tells a story as a series of chapters, each a map with its own creatures, timed waves,
scripted moments and goal. Start one with `--campaign <folder>`. Everyone connected plays the
chapter together, sees its briefing, and follows its objective in the HUD. When the chapter is won,
everyone moves on to the next map, keeping their level, record and legion. A chapter that runs out
of time starts again.

The folder holds a `campaign.json` and the map files it names:

```json
{
  "title": "The Barrow Wars",
  "creatures": {
    "CAVE_SPIDER": {"label": "Cave Spider", "level": 3, "hp": 30, "damage": 4, "look": "BEAST"},
    "SPIDER_QUEEN": {"label": "Spider Queen", "level": 6, "hp": 600, "damage": 15, "splash": 1,
                     "look": "BEAST", "boss": true}
  },
  "chapters": [{
    "id": "nest", "title": "The Nest", "source": "Chapter one", "map": "maps/nest.properties",
    "start": {"area": [2, 2, 5, 5], "soul": 100, "level": 3},
    "briefing": ["Something is breeding under the hill."],
    "objective": {"kind": "KILL_BOSS", "unit": "SPIDER_QUEEN", "text": "Slay the Spider Queen"},
    "spawns": [{"unit": "CAVE_SPIDER", "area": [10, 2, 30, 20], "count": 12},
               {"unit": "SPIDER_QUEEN", "at": [[28, 18]]}],
    "triggers": [{"when": "BOSS_HP_BELOW", "unit": "SPIDER_QUEEN", "percent": 50,
                  "say": ["The queen shrieks. The walls start to move."],
                  "spawns": [{"unit": "CAVE_SPIDER", "area": [20, 10, 30, 20], "count": 8}]}],
    "victory": ["The nest is silent."],
    "timeLimitSeconds": 600,
    "record": true
  }]
}
```

- **Creatures** need a `label` and `hp`. Optional: `level`, `damage`, `range`, `attackCooldown` and
  `moveCooldown` (ticks), `aggro`, `vision`, `splash`, `soul`, `xp`, `raise` (cost; -1: it leaves no
  corpse, so it can't be raised, collected or exploded),
  `look` (`BEAST`, `GOBLIN`, `PLANT`, `HUMANOID`, `BEASTMAN`, `DEMON`, `UNDEAD`, `STRUCTURE`), `boss`, `stationary`,
  `element` (what its strikes deal: `PHYSICAL`, the default, `FIRE`, `ICE`, `LIGHTNING`, `WIND` or
  `HOLY`), `immune` (elements it takes nothing from) and `resist` (elements it takes half from), e.g.
  `"element": "FIRE", "immune": ["FIRE"], "raise": -1` for a fire sprite that leaves no corpse. An
  element can't be in both lists; an unknown one, or one in both, stops the campaign loading.
  `controlImmune: true` makes stuns and charms slide off it (a boss, say). `movement` (`GROUND`,
  `CLIMBS`, `FLIES`) and `descend` are under **Flyers and wall defenders**, and `structure` and
  `blocksSight` under **Structures**, below.
- **Creature skills:** a creature's optional `skills` list holds abilities in `roster.json`'s format
  (`id`, `label`, `target`, `cooldown` in seconds, `range`, `radius`, `affects`, `effects`; `slot`
  and `cost` may be left out, as a creature has no key or energy). The creature casts them by itself,
  trying them in file order and casting the first that is ready, whose condition holds and that finds
  a target, at most one a tick and only while an enemy is within its `aggro`. `use` sets the
  condition: `when` is `READY` (the default: off cooldown), `HP_BELOW` with a `percent` from 1 to 99
  (fires once), or `NO_SHIELD` (no shield up; cast out of combat too); `once: true` spends any skill
  for good; `prefer` lists unit types it aims at first (`SKELETON_MAGE` matches every mage). A
  target may be `SELF`, `AROUND_SELF`, `ALLY` (its most wounded), `ENEMY`, `ENEMY_COMMANDER`, `TILE`
  (with a `radius`, on the thickest cluster) or `LINE` (from the creature through its target out to
  `range`, stopping at ruins and hitting everyone on it), never `CORPSE` or `SELECTION`. Two effects
  are made for creatures: `{"kind": "scatterCorpses", "radius": 0}` clears the field's corpses
  within `radius` (0: all of them; an ossuary keeps its own), and a `shield` with `"breaks": "ICE"`
  stops every other element whole while only ice wears it down, so four `NO_SHIELD` rings with
  `once` go up one after another as each breaks. Statuses `STUNNED` and `CHARMED` work in any
  `status` effect. A bad skill stops the campaign loading with a message naming the creature and the
  field. e.g.
  `"skills": [{"id": "bite", "label": "Bite", "target": "ENEMY", "cooldown": 6, "range": 1,
  "effects": [{"kind": "damage", "amount": 45}]}]`.
- **Objectives:** `CLEAR_ALL` (once five or fewer creatures remain and no timed wave is still to
  come, the last few are marked on the minimap, so the end of a clear is about speed, not search),
  `KILL_BOSS` (`unit` may list several types: `"A,B,C"`), `KILL_COUNT`
  (`count`), `SURVIVE` (`seconds`), `RESCUE` or `DEFEND` (both under **Allies**, below). Every
  objective also takes, optionally:
  - `timeLimitSeconds` (default 0, none): the objective is lost with
    `Time has run out. The chapter begins again.` that many seconds after it began (for a `DEFEND`,
    after its allies first stand on the field: the stage's clock starts again then). The chapter's
    own `timeLimitSeconds` still applies, and the progress line counts down to whichever comes sooner.
  - `say` (default `[]`): lines spoken when the objective is met and the chain moves on to the next
    one (below). The last objective's are never spoken: the chapter's `victory` is.
  - `KILL_COUNT` only: `unit` (optional) counts only deaths of that type (or of `"A,B"`), and
    `by` is `ANYONE` (the default) or `PLAYERS`, which counts only a player's killing blow, not an
    ally's or a rival's. A kill count counts the chapter's own creatures (its wild ones and its rival
    teams', never allies or structures) that die after the objective began.
  - `KILL_BOSS` in a chapter with `rivals` (below) is lost with
    `{rival label} took the {boss label}. The chapter begins again.` when a rival team lands the wild
    boss's killing blow.
- **A chain of objectives:** a chapter's optional `then` (default `[]`) lists the objectives that
  follow its `objective`, in order. Each is a stage: when one is met the next begins, with its own
  clock (`SURVIVE` and `timeLimitSeconds` count from the stage's start, a `DEFEND`'s from when its
  allies first stand on the field) and its own count
  (`KILL_COUNT` counts the kills since). The chapter is won when the last is met. A
  chain's progress line starts with `Step {i} of {n} · `; a chapter without `then` is a chain of one,
  and reads as before. Objectives are numbered from 1: the chapter's `objective`, then each of `then`.
- **Triggers** fire once: `AT_SECOND` (`seconds`), `BOSS_HP_BELOW` (`unit`, `percent`),
  `TYPE_CLEARED` (`unit`, after it has appeared and every one has fallen), `PICKUP` (`pickup`, the
  first time a pickup of that `id` is taken) or `OBJECTIVE_DONE` (`objective`, a number from 1 as
  above: once that objective is met, in the same moment the chain moves on). Each can `say` lines of
  story, bring more `spawns`, `unlock` locked summons and skills (below), and give a `buff`, e.g.
  `"buff": {"status": "MIGHT", "magnitude": 30, "seconds": 600}`: a status (as in a `status` effect)
  put on every living unit friendly to the players, their own and the allies, when the trigger fires.
- **Allies** are units on the players' side that no player commands: a spawn with `"side": "ALLY"`.
  Players and allies never target or hurt each other, area damage and Corpse Explosion spare them,
  and players see what allies see. No player can order one (`move`, `attack`, `stop` and `dismiss`
  pass them by). An ally's kill gives nobody soul or xp. A fallen ally leaves no corpse, and every
  player hears `{label} has fallen.` An ally's `stance` says what it does:
  - `FOLLOW` (the default): keeps within 4 tiles of the nearest living player commander and fights
    beside them.
  - `HOLD`: guards where it stands. `ROAM`: as a wild creature does: fights what comes within its
    `aggro`, and otherwise wanders a few tiles at a time.
  - `WAIT`: holds its place until a player commander comes within 3 tiles, then follows, and every
    player hears `{label} joins you.`

  Two objectives are about allies, and both name them by `unit` (`"A,B"` for several types):
  - `RESCUE` needs `unit` and `area` (`[x1, y1, x2, y2]`, on the map). A following ally of those
    types that reaches the area is safe and holds its place there. It's met when `count` of them are
    safe (default: as many as live when the stage starts), and lost with
    `{label} has fallen. The chapter begins again.` once fewer than that many live. Progress reads
    `{n} / {m} brought to safety`.
  - `DEFEND` needs `unit` (allied types) and `seconds`. It's met once `seconds` pass from when its
    allies first stand on the field, with at least one of them alive, and lost with
    `{label} has fallen. The chapter begins again.` when the last falls. Progress reads
    `{label} {hp} / {max} · {s}s to hold`, the hp summed over the living; for a gate or barrier, the
    weakest tile's hp of one tile's max, since its tiles fall together.

  Until one of its allies has been on the field (a trigger may bring them), a `RESCUE` or `DEFEND`
  is neither met nor lost by its allies, though the stage's and the chapter's time limits still run
  and can lose it while it waits. When a `DEFEND`'s allies arrive its stage clock starts again, so a
  stage `timeLimitSeconds` counts from then and ` · {s}s left` goes back up.
- **Rival teams** fight everyone: the players, their allies, the wild creatures and each other. A
  chapter lists them in `rivals` (default `[]`), each a `label` and an optional `goal`, a creature
  type, e.g. `"rivals": [{"label": "The Grey Lances", "goal": "BARROW_LORD"}]`. A spawn with
  `"side": "RIVAL"` and `"team": 0` (an index into `rivals`, default 0) belongs to the first team.
  A rival team marches on the nearest living unit of its `goal` type, fighting what it meets on the
  way; with no goal, or none of that type alive, it wanders as a wild creature does. Its kills count toward
  a `KILL_COUNT` unless the objective says `"by": "PLAYERS"`.
- **Spawns** of every kind take `side` (`WILD`, the default, `ALLY` or `RIVAL`), `stance` (allies
  only: `FOLLOW`, `HOLD`, `ROAM` or `WAIT`) and `team` (rivals only). A mistake stops the campaign
  loading, with spawns numbered from 0 in their list and a trigger's spawns prefixed
  `{chapter id}: trigger {t}: ` (triggers numbered from 0):
  `{chapter id}: spawn {i}: no side {X}`, `{chapter id}: spawn {i}: no stance {X}`,
  `{chapter id}: spawn {i}: stance {X} is for allies` and `{chapter id}: spawn {i}: no rival team {n}`.
  So does a `RESCUE` without `unit` or `area` (or with an area off the map), or a `DEFEND` without
  `unit` or `seconds` (above 0): `{chapter id}: objective {i}: {KIND} needs {field}`, e.g.
  `rift: objective 1: RESCUE needs area`; and an `OBJECTIVE_DONE` that names no objective:
  `{chapter id}: trigger {i}: no objective {n}`.
- **Best times:** a chapter with `"record": true` keeps its fastest clear in the save database
  (`--db`), per campaign title and chapter id, with the names of whoever played it. Its victory card
  shows the clear's time in game seconds (a pause doesn't count, and a save resumed is timed from the
  chapter's start) and the best before it. A database that can't be read or written only leaves the
  best off the card, with a warning in the log.
- **Pickups** are map items a chapter places, one on each tile of `at`, e.g.
  `"pickups": [{"id": "DUSK_BERRY", "label": "Dusk Berry", "soul": 40, "at": [[14, 9], [30, 12]]}]`.
  A living commander that stands on one takes it: its player gets `soul` and the commander `heal`
  life, each capped, with `The {label} restores {soul} soul energy.` (or `{heal} life.`, or both).
  Skeletons walk over them and leave them. Every player sees the untaken ones, through fog. Each is
  taken once per world, so a chapter lost and started again has them all back; a save keeps which
  were taken. Loading fails on a pickup without an UPPER_SNAKE `id`, a `label` or a tile, with
  neither `soul` nor `heal`, on an unwalkable tile or on another pickup's tile, and on a `PICKUP`
  trigger that names no pickup of its chapter.
- **The start** names the `area` where the necromancers rise, and optionally their `soul` (80 when
  left out), a `level` and an `unlock` list. `level` (1 to 10) is a floor: a necromancer below it
  is lifted to it as the chapter begins, with the xp that level takes, and one above it keeps their
  level. A chapter that states none takes the highest of the chapters before it, so a host who
  jumps to a later chapter gets the level the earlier ones set. `unlock` teaches locked summons
  (unit type names) and skills (ability ids) from that chapter on, quietly. A trigger's `unlock`
  teaches when it fires, with `You learned {label}.`, and is kept by every later chapter; a chapter
  that is lost and started again has to fire it again. Until then the summon or skill is left out
  of the command panel, and using it anyway says `{label} is not learned yet.`. What can be locked
  is the campaign commander's `locked` list in `commanders/roster.json`, which names parts of its
  own kit; the shipped necromancer locks the Skeleton Mage (`SKELETON_MAGE`), Bone Armor
  (`bone-armor`) and Corpse Throw (`corpse-throw`, a passive on no key: once learned, a stored corpse
  can be thrown 14 tiles instead of the raise range). Nothing about it is saved: a resumed save is
  taught again from the campaign and the triggers it had fired.
- **Spawns** are scattered across an `area` (kept clear of the start) or placed `at` exact tiles.
  Loading fails on a creature placed inside a wall, a `level` outside 1 to 10, or an `unlock`
  that names nothing locked, so mistakes surface before anyone plays. "Inside a wall" goes by how
  the creature moves: a flyer may be placed anywhere on the map, a climber on a rampart too.
- **Flyers and wall defenders.** `movement` is `GROUND` (the default), `CLIMBS` or `FLIES`. A
  flyer crosses any tile (ruins, abyss, forest, rampart, a structure) at one tile per move, springs
  no trap, sees over everything and is seen over anything within vision. A climber walks the ground
  and stands on `rampart` tiles; up there it is on the wall. Melee (`range` 1 or less) only strikes
  a target at its own height, ground, wall or air, unless the striker flies; ranged units, area
  abilities and explosions reach every height. Where an attack order includes melee units that
  can't reach the target, they keep what they were doing and you're told
  `Your melee units can't reach the {label}.`; a range-1 ability says
  `{ability label} can't reach the {label}.` and spends nothing. A climber's `descend` (0 or more,
  default 0, never) is how close a hostile must come before it leaves the wall to chase; further
  off it holds the wall and shoots. A flyer killed over the abyss or the battlements leaves its
  corpse on the nearest walkable tile within 2, or none.
- **Structures.** `"structure": "BARRIER"` or `"GATE"` makes a creature a gate or wall that never
  moves or acts, blocks its tile, takes no status, heal or shield, and leaves no corpse. Its
  `damage` defaults to 0 (any other value is refused), `soul` and `xp` to 0, `raise` is -1 and `look` defaults to
  `STRUCTURE`. `blocksSight` (default `true`) says whether it blocks sight along the ground while it
  stands. Place one creature per tile with `at`; a joined run of the same type and owner falls
  together when any tile of it reaches 0 hp. A gate lets its own side (`side`, as for allies)
  through; a hostile unit whose way runs through a structure walks round if that's less than 10
  tiles longer, and otherwise breaks it down. Nothing strikes a structure by itself: an attack
  order, a unit whose way it blocks, or an area effect does. Structures don't count as creatures
  for `CLEAR_ALL` or `KILL_COUNT`; `TYPE_CLEARED` fires when the gate falls. e.g.
  `"OAK_GATE": {"label": "Oak Gate", "hp": 2400, "structure": "GATE"}`,
  `"WATCH_ARCHER": {"label": "Watch Archer", "hp": 120, "damage": 12, "range": 7, "movement": "CLIMBS", "descend": 8}`.
  A mistake stops the campaign loading:
  `campaign.json: creature {NAME}: a structure doesn't strike` (a non-zero `damage`),
  `campaign.json: creature {NAME}: descend is for climbers`,
  `campaign.json: creature {NAME}: descend must be 0 or more`,
  `campaign.json: creature {NAME}: blocksSight is for structures`,
  `campaign.json: creature {NAME}: unknown movement {value}` (or `unknown structure {value}`), and
  `{chapter id}: {TYPE} placed on an unwalkable tile {x},{y}` for a creature placed where it can't
  stand.
- **Stealthed creatures.** `"stealthed": true` (default `false`) makes every creature of the type
  start `STEALTHED`, however it comes to stand: placed by the chapter, brought by a trigger, or
  raised from its corpse by a necromancer. It is the commanders' stealth, unchanged: it's left out of
  a player's view unless one of their units stands next to it, their commander sees through stealth
  within its radius, or their reveal covers it, and it ends at the creature's first strike or cast.
  It doesn't come back by itself; a creature that hides again does so with a skill whose effect is
  `{"kind": "status", "status": "STEALTHED", "seconds": 8}`. A save keeps each creature's stealth as
  it was. A player who can't see it isn't told when one is raised, summoned or returns to the dead
  either. A structure can't be stealthed: the campaign stops loading with
  `campaign.json: creature {NAME}: a structure can't be stealthed`. e.g.
  `"VEIL_STALKER": {"label": "Veil Stalker", "hp": 180, "damage": 40, "aggro": 6, "stealthed": true, "look": "HUMANOID"}`.
- **A horde.** `"horde": true` on a chapter (default `false`) is for hundreds of creatures on the
  field at once: route searches share a budget of 60,000 path nodes a tick, and a unit that finds
  it spent keeps its order, walks on along any route it already has, and asks again the next tick.
  Units refused on an earlier tick are served first, the longest-waiting first (ties in the order
  they came onto the field), so nobody waits for long; a save keeps who is waiting, and a replay or
  a resumed save waits the same units on the same ticks. A unit blocked by others looks only a
  short way round (300 nodes, against 4,000 otherwise) and, finding none, heads for the nearest tile
  it found. A full route still looks as far as it does today. In a crowd a unit may wait or take a
  short way round rather than a long one, and a big wave starts moving over a few ticks rather than
  all at once. A chapter without `horde` paths exactly as before.

## Saving

A campaign played alone can be saved and carried on later. A save holds the whole game: the chapter
and its progress, every unit, corpse and trap, your soul, level and record, and the world's random
state, so it plays on exactly as it would have. A free-for-all can't be saved, and neither can a
campaign with more than one player in it.

- **Save** from the pause screen: press `P`, type a name (1 to 32 letters, digits, `-` or `_`) and
  choose **Save**. If that name is taken, **Replace the old save** overwrites it. The host can also
  type `save <name>` (or `save --force <name>`) at the console, and `saves` lists every save.
- **Autosave:** every time a chapter begins (won, lost and started again, or jumped to), a solo
  campaign is saved as `autosave`, replacing the last one. You'll see `Autosaved: chapter 4, The Trial
  Tower.` A lost fight or a dropped connection never costs more than the current chapter: resume
  it with `--resume autosave`. The name is reserved, so a save you name yourself is never replaced by it.
- **Resume** by starting the server with `--resume <name>`, and the same `--db` if you changed it.
  Whoever joins first becomes the saved necromancer, name and all, and the world waits, paused,
  until they press `P`.
- A save made against a campaign whose files have since changed is refused, because its creatures
  and maps no longer line up.
- **Allies, rival teams and chains** are saved with everything else. Each unit keeps its `ownerId`
  (-1 for an ally, -2 - team for a rival team), and an ally's or rival's `stance` (`FOLLOW`, `HOLD`,
  `ROAM`, `WAIT`, `SAFE` for one brought to safety, `RIVAL` for a rival) and a rival's `goal`; a unit
  without them saves neither. The chapter's progress keeps its stage: `objectiveIndex` (0 for the
  chapter's `objective`, 1 for the first of `then`), `stageStartTick` (for a `DEFEND`, the tick its
  allies first stood), `stageKills` and `stageTarget`
  (how many the stage needs; -1 while a `RESCUE` or `DEFEND` waits for its allies). A save from
  before these fields loads as a chapter of one objective begun at the chapter's start, with every
  kill its own, and plays on as it did. Rival labels and goals and the objectives come from
  `campaign.json`, which the fingerprint pins.

## Logs

The server keeps two log files in the `--log-dir` folder, `logs` beside where it was started by
default (Docker: `/data/logs` on the volume). Both roll over daily and at 10 MB, as
`server.2026-11-30.0.log` and so on, and are kept for 14 days, 200 MB each at most.

- **`server.log`** holds every server line at INFO and above, the ones the console and the
  dashboard's log pane show, with the full date and time and the world each line came from:
  `2026-11-30T17:40:12.345+02:00 INFO  [campaign] StoryDirector - Chapter 5 won: …`. On top of joins,
  chapters and matches it records start-up and shutdown, every connection opening and closing, every
  command the server refused and why, unreadable messages, steps slower than 100 ms, what the host
  types at the console and any crash.
- **`client.log`** holds what each player's browser or app saw: page loads (device, screen, browser
  or app), the connection opening and closing, the mode chosen, story cards, match phases, refusals,
  errors and runs of slow frames. Each line names the player's address, a per-page session id and
  their name once known. The client sends these to `POST /log` every 10 seconds, at once for an
  error, and as the page closes; they never reach the console.

With `--log-dir none` the server keeps no files and drops what clients send.

## Drawing maps

The jar can draw any map, or every chapter of a campaign with its start and creatures marked, to PNG:

```bash
java -cp target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar \
     com.undyingdominion.tools.MapRenderer src/main/resources/maps/default.properties barrow.png
java -cp target/undying-dominion-0.1.0-SNAPSHOT-jar-with-dependencies.jar \
     com.undyingdominion.tools.MapRenderer --campaign path/to/campaign renders/
```

## Development

```bash
cd server
mvn test
```

This runs the unit tests and the acceptance tests, which start real servers on free ports and play
scenarios over real WebSockets.

```text
server/src/main/java/com/undyingdominion/
├── Main.java, ServerOptions.java   startup and command-line options
├── Dominion.java                   one running world: map, engine and server together
├── world/      the map: terrain, line of sight, A* pathfinding, map files
├── game/       the simulation: engine, units, players, commands, fog of war
├── net/        Javalin server, WebSocket protocol, snapshots, admin console
├── story/      campaigns: chapters, triggers, objectives, the director that runs them
├── persistence/ saving and resuming: the save document, its JSON, the SQLite DAO
├── tools/      the map renderer
└── tui/        the terminal dashboard (Lanterna)
server/src/main/resources/
├── maps/       map files
└── public/     the browser client (index.html, style.css, js/)
```

The engine is single-threaded and owned by the game loop. Network threads only queue commands for
the next tick. Each player gets their own fog-filtered snapshot, sent from a per-connection virtual
thread so a slow client never stalls the world.

## Origins

Undying Dominion grew out of a Robot Worlds client/server project: robots launched into a shared grid
world over a JSON protocol. The grid, the rectangular obstacle format, the command-line options, the
console commands and the protocol's error messages all carried over. Repair and mines became mending
and bone traps, keeping their rules: a robot couldn't move while it repaired, set mines blind, and
spotted mines only within a quarter of its visibility.
