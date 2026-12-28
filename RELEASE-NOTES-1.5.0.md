# Duskweaver 1.5.0

![Duskweaver 1.5.0 Release](https://raw.githubusercontent.com/iruixos/Duskweaver/3a64119926f98156b4c0f7cec644d1d9beb44ab8/assets/releases/duskweaver-1.5.0.png)

Duskweaver 1.5.0 brings the main release to **Minecraft Java Edition 26.4.1**, **Paper 26.4.1** and **Java 25**. The build uses Paper API `26.4.1.build.88-beta`. The startup banner reads the running server's version and build number.

## Time, sleep and recovery

- The default 15-minute day and 5-minute night now end on their exact server ticks at 20 TPS. Faster clocks stop at dusk and dawn before changing pace.
- A daytime storm vote cannot carry into a night skip. A vetoed time or weather change no longer triggers a false completion message or resets the vetoed weather timer.
- Sleep voting skips unnecessary AFK lookups. The optional VanillaPlusSuite integration still follows both manual and automatic AFK status.
- Startup can restore saved world rules even when `config.yml` is invalid. Duskweaver checks whether the server accepted the requested rule values and respects independent administrator changes.

## Nightmares

- Bed searches reuse their working memory, stay within loaded chunks and check the route again after the omen. Sealing a room or lighting the last reachable dark cell can prevent a fight.
- Cancelled bed entry and exit events respect the final sleep state. Straw beds work independently of a player's respawn point.
- The fight ends when its world is removed, the owner leaves or the difficulty drops to Easy or Peaceful. Expired and cancelled encounters cannot start queued waves or grant unfinished rewards.
- The owner receives credit for projectile and tamed-pet kills. Nightmare mobs cannot collect dropped equipment. Reward messages reflect blocked overflow drops.
- Countdown and boss health bars use Adventure. Beams stop updating when unused. Incomplete cooldown journal entries pause new encounters and preserve the damaged files.

## Updating from 1.4.7 or a development build

Stop Paper, back up worlds, player data and the full `plugins/Duskweaver/` folder, then replace the old JAR with `Duskweaver-1.5.0.jar`. Keep the existing configuration, rule journal and cooldown files. Start Paper, check the console and run `/dw status`. Older servers should keep the matching older build.

Default settings, rewards and encounter balance are unchanged. Check custom settings against [config.yml](src/main/resources/config.yml) before restarting. Integer fields reject fractional and overflowing values. Each reward item needs a `weight`. An explicit empty tier gives no loot. The largest possible award per wave must fit in 256 stacks after multipliers. An invalid reload keeps the current settings.

[Installation and recovery](README.md#installation-and-updating) · [Commands](README.md#commands) · [Build instructions](README.md#build-and-verify)
