<p align="center">
  <img src="assets/icon2.png" alt="Duskweaver icon with a crescent moon, golden thread and spool" width="180" height="180" />
</p>

<h1 align="center">Duskweaver</h1>

<p align="center">
  <strong>Weave time to your will.</strong>
</p>

<p align="center">
  <a href="https://iruixos.com/#plugins/duskweaver"><img src="https://flat.badgen.net/badge/website/iruixos.com/00a884" alt="Visit Duskweaver on iruixos.com" /></a>
  <a href="https://github.com/iruixos/Duskweaver/releases/latest"><img src="https://flat.badgen.net/github/release/iruixos/Duskweaver/latest?color=00a884&amp;label=release" alt="Latest published release" /></a>
  <a href="LICENSE"><img src="https://flat.badgen.net/github/license/iruixos/Duskweaver?color=f07832" alt="MIT license" /></a>
  <a href="https://github.com/iruixos/Duskweaver/releases"><img src="https://flat.badgen.net/github/assets-dl/iruixos/Duskweaver/total?color=00a884&amp;label=downloads" alt="GitHub release asset downloads" /></a>
</p>

<p align="center">
  <img src="assets/header2.png" alt="Duskweaver above a lakeside cottage at sunset and a lantern-lit bed under a moonlit mountain sky." width="100%" />
</p>

Set the length of day and night, choose how many players need to sleep and let a daytime nap clear a thunderstorm. On Normal and Hard, a dark path to an unsafe bed can wake the sleeper into a three-wave Nightmare.

**Duskweaver 1.5.2** runs on **Paper 26.4.1** with **Java 25**. Tested on build 88 beta. Players can use a vanilla **Minecraft Java Edition 26.4.1** client.

[Published downloads](https://github.com/iruixos/Duskweaver/releases) · [Installation](#installation-and-updating) · [Sleep settings](#time-and-sleep) · [Nightmares](#nightmares) · [Commands](#commands) · [Release notes](RELEASE-NOTES-1.5.2.md)

**Security update.** Duskweaver respects player visibility when announcing nightmares. Repeated bed use produces at most one omen announcement per world every ten seconds.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Installation and updating

This release includes a detached Ed25519 signature. For a manual install, keep `Duskweaver-1.5.2.jar.sig` beside `Duskweaver-1.5.2.jar` in `plugins/` for VanillaPlusSuite’s verified plugin list. [iruixos Courier](https://github.com/iruixos/Courier) verifies and retains the signature when it stages an update.

1. Stop Paper. Back up the worlds, player data, previous JAR and the entire `plugins/Duskweaver/` folder together.
2. Put one copy of `Duskweaver-1.5.2.jar` in `plugins/`. Remove the previous Duskweaver JAR from that directory.
3. Start Paper and check the Duskweaver banner for the plugin and server versions. Run `/dw status` in the console to see every managed world.
4. Compare your settings with the [commented defaults](src/main/resources/config.yml). Use exact world names and run `/dw reload` after editing. Restart the server when changing JARs.

Existing files stay in place. Missing settings inherit defaults in memory. The first installation creates `config.yml`. An invalid reload leaves the current settings in effect. If startup fails, read the console before editing any recovery files.

The plugin targets Paper's main-thread scheduler. Folia is unsupported. [VanillaPlusSuite](https://github.com/iruixos/VanillaPlusSuite) is optional.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Time and sleep

| Setting | Default behaviour |
| --- | --- |
| `worlds` | Only `world` is managed. An empty list releases all worlds. Fixed-time dimensions and dimensions without a default clock are skipped. |
| `day-length-minutes` | 15 minutes for ticks 0–11,999. |
| `night-length-minutes` | 5 minutes for ticks 12,000–23,999. |
| `sleep.countdown-seconds` | The quorum must hold for 10 seconds. Set to 0 to skip on the next successful vote. |
| `sleep.inactivity-timeout-minutes` | Exclude awake players after 5 minutes without activity. Set to 0 to disable local inactivity filtering. |
| `sleep.clear-weather-on-skip` | Clear active rain, snow and thunder after a successful skip. A daytime thunderstorm vote leaves the clock alone. |
| `sleep.clear-weather-duration-minutes` | Keep cleared weather for 10 minutes. Set to 0 to resume normal scheduling. |

Day and night lengths assume 20 server ticks per second. Each phase rounds to the nearest server tick, with a minimum duration of one tick. External time changes reset the fractional progress. Sleep votes run once per second, and a daytime weather countdown cannot turn into a vote to skip the night.

<img src="assets/subsection-divider.svg" alt="" width="100%" />

### Choosing a quorum

Set the following options under `sleep`. Spectators never count. Sleeping players count even when the activity timer has expired.

| `one-player-sleep` | `majority-vote` | Sleepers needed |
| --- | --- | --- |
| `true` | `false` | One player, the default. |
| `false` | `true` | More than half of eligible players. Three of four players must sleep. |
| `false` | `false` | The world's original sleeping percentage, rounded up, with at least one sleeper. |

Use `sleep.use-vanillaplussuite-afk: true` to count manual and automatic AFK status when VanillaPlusSuite's AFK module is active. Otherwise Duskweaver uses its own timer for movement, interaction and chat.

While managing a world, Duskweaver sets `advance_time` to `false` and `players_sleeping_percentage` to `101`. Turning `sleep.enabled` off prevents sleep skips while the custom clock continues. Remove the world from `worlds` to return control to the server. Avoid running another clock controller in the same world.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Nightmares

Nightmares are enabled by default on **Normal** and **Hard**. Both regular and straw beds qualify. On Easy or Peaceful there are no encounters or sleep locks.

1. **A sleeper enters a bed.** The default chance is 5%. A valid route must reach a standing space with zero block light at least three horizontal blocks from the bed. The search follows corners, open doors and one-block steps in loaded chunks. It checks at most 3,000 nodes per search by default.
2. **An omen gives the sleeper five seconds.** The world cannot skip the night while the encounter is pending. Leaving the bed, blocking the route or lighting the remaining dark spaces can prevent the encounter without spending the cooldown. The route is checked again before the first wave.
3. **The fight begins.** A monster appears in a clear space, preferably two to six blocks from the player. That space can be lit. A glowing display follows the mob. The spawn effect uses sound and particles and does not damage blocks.
4. **The owner clears three waves.** The pink countdown covers the entire encounter. A separate purple health bar appears for the final boss. The night waits at tick 23,999 until the encounter ends.

| Wave | Default opponents | Health and equipment | Distinct reward rolls |
| --- | --- | --- | --- |
| 1 | Zombie, skeleton or spider | 30 HP, no configured armour | 1 |
| 2 | Zombie, skeleton or bogged | 45 HP, Protection I iron | 2 |
| 3 | Wither skeleton or husk | 60 HP, Protection II and Thorns I diamond. The husk carries a netherite sword. | 3 |

The owner earns rewards for defeated waves, including credited projectile and tamed-pet kills. Normal gives the rolled quantity and Hard doubles it. Items go into inventory first. Only overflow drops at the player. Cancelling a drop reduces the amount reported to the player.

Each custom table under `nightmares.rewards.tiers` replaces that tier's defaults. Use `{}` for no loot. Give each material a whole-number `weight` and optional inclusive `min` and `max` quantities. Weight 0 excludes the item. To limit item entities when an inventory is full, a wave may award at most **256 stacks** after difficulty multipliers. Invalid pools and out-of-range timers reject the configuration.

The default **240-minute cooldown** starts once the first mob spawns successfully and the sleeper wakes. The **300-second timeout** spans all three waves. Quitting, dying, changing worlds, disabling the module or unloading the world ends the fight. Already-earned rewards and the cooldown remain. A failed first spawn costs no cooldown.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Commands

| Command | Access | Purpose |
| --- | --- | --- |
| `/dw status` | Everyone | Show the phase, sleep quorum and encounter state. Players see their own cooldown. Console lists all managed worlds. |
| `/dw reload` | `duskweaver.reload`, operators by default | Validate the configuration and apply changes. |

`/duskweaver` and `/dw` are interchangeable.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Backups and recovery

Keep these files together under `plugins/Duskweaver/`. Some appear only when needed.

| File | Purpose |
| --- | --- |
| `config.yml` | World names, sleep options, encounter settings and reward pools. |
| `world-rule-recovery.yml` | Original rules saved before taking control. Duskweaver restores rules it still owns when releasing a world or shutting down. |
| `nightmare-progress.yml` | Player UUIDs and cooldown deadlines. |
| `nightmare-progress.journal` | Recent cooldown writes awaiting consolidation into the snapshot. |

If a cooldown file is damaged, new Nightmares pause while clocks and voting continue. If the recovery record for world rules is invalid, Duskweaver disables itself. Stop the server, preserve the affected files, repair them or restore a consistent backup, then restart. For a rollback, restore the previous JAR and the matching backed-up data.

<img src="assets/section-divider.svg" alt="" width="100%" />

## Build and verify

Use JDK 25 and Maven. The pinned Paper API is `26.4.1.build.88-beta`. Maven supplies the plugin version from `pom.xml`.

```bash
mvn clean verify
python3 tools/verify-release.py
```

For a release build, run the following with Python 3.10 or newer from a clean `main` checkout.

```bash
python3 tools/verify-release.py --build --tag release-1.5.2
```

The verifier exports the current commit, builds and tests the export, and checks the packaged descriptor, resources, license and Java classes. It writes `target/Duskweaver-1.5.2.jar` and `target/Duskweaver-1.5.2-source.zip` and prints both SHA-256 checksums. It leaves tags and remotes unchanged.

<img src="assets/section-divider.svg" alt="" width="100%" />

## License

[MIT](LICENSE) · [iruixos.com](https://iruixos.com/#plugins/duskweaver)
