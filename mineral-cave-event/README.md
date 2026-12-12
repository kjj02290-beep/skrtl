# Mineral Cave Event (Minecraft 1.20.1 Forge)

Standalone Forge server mod for the shared timed mineral-cave event.

## Build

- Minecraft: 1.20.1
- Forge: 47.4.29
- Java: 17
- Gradle: 8.8

From the repository root:

```bash
gradle --no-daemon -p mineral-cave-event clean build
```

The output JAR is written to `mineral-cave-event/build/libs/mineral-cave-event-1.0.0.jar`.

## Runtime requirements

- Install this JAR on the Forge server.
- Cataclysm for Minecraft 1.20.1 must also be installed and must register `cataclysm:amethyst_crab`.
- Players need Cataclysm on the client. This event mod must also be installed on clients for the regular-crab half-size visual effect; the server installation alone cannot change the rendered model size.

## Current event rules

- Mining a block in the `forge:ores` tag has a 1-in-100 chance (1%) to create a portal.
- Portal expires after 60 seconds if nobody enters.
- The first entrant starts the shared event and a 3-second countdown.
- The portal remains open for 20 seconds after the first entrant, allowing other players to join the same event.
- 20 regular Amethyst Crabs (200 HP) and 3 rare Amethyst Crabs (1,000 HP) spawn. Regular crabs are rendered at 50% size on clients with this mod installed; rare crabs retain their normal size. This is a visual model scale, so the entity hitbox is unchanged.
- The shared cave timer is 60 seconds after the countdown.
- At 5 seconds remaining, players receive a title warning and chime.
- Players are returned to their individual entry locations when the event ends. Return coordinates are also written to player persistent data to support death/relogin recovery. At event end, all mobs and dropped item entities in the cave arena are removed.
- Event mobs' normal item drops are replaced by one random mineral reward. Rare mobs drop four times the regular amount (emerald: 8–16).

## Admin command

Run this command as an operator (permission level 2) while in the Overworld:

```mcfunction
/mineralcave spawn
```

The portal is created one block above the command execution position. From the server console, it is created above the console's command position (normally world spawn). The command is rejected if an event or portal is already active.

## Random rewards

| Reward | Regular crab | Rare crab |
|---|---:|---:|
| Coal | 16–32 | 64–128 |
| Iron ingot | 8–16 | 32–64 |
| Gold ingot | 4–8 | 16–32 |
| Diamond | 1–3 | 4–8 |
| Emerald | 2–5 | 8–20 |
| Redstone | 16–32 | 64–128 |
| Lapis lazuli | 16–32 | 64–128 |

## Notes

- The portal is a server-side particle-based interaction point, not a vanilla Nether Portal block. Its opening is shown as a large vertical purple oval with bright End Rod highlights.
- The cave is a separate custom dimension supplied as data-pack registry data in this mod JAR. Its arena is approximately 50% wider and longer than the previous version, uses the lush caves biome, and is manually decorated with moss, rooted dirt, azaleas, hanging roots, and spore blossoms. No water blocks are placed. The JAR includes `pack.mcmeta` for the Minecraft 1.20.1 data pack format; fully stop and restart the server after installing an updated JAR so the dimension registry is loaded.
- The event has not yet been verified in a live server with the user's full modpack. GitHub Actions verifies Java compilation; an in-game multiplayer test is still required.
