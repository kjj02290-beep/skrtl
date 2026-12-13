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
- Players need Cataclysm on the client. This event mod should be installed on the server and clients.

## Current event rules

- Mining a block in the `forge:ores` tag has a 1-in-100 chance (1%) to create a portal.
- Portal expires after 60 seconds if nobody enters.
- The first entrant starts the shared event and a 3-second countdown.
- The portal remains open for 20 seconds after the first entrant, allowing other players to join the same event.
- 20 regular Amethyst Crabs (50 HP) and 3 event-labelled rare Amethyst Crabs (200 HP) spawn. All 23 are assigned Mine and Slash Common rarity when Mine and Slash is installed. The three event-labelled rare crabs have the Glowing effect. All retain their original model size.
- The shared cave timer is 60 seconds after the countdown.
- On the first entrant, one of five cave variants is selected uniformly at random (20% each) and remains fixed for the whole shared event: Moss (low), Amethyst (low), Dripstone (medium), Deep Dark (medium), or Magma Trace (hard). Later entrants join the same variant.
- Each generated cave is an 81×81 mixed layout with one large central chamber, four side chambers, and connecting passages. The visible inner walls, floor, and ceiling use the selected cave theme; an outer bedrock shell is hidden behind the visible walls and above/below the ceiling. Ore clusters scale with difficulty (4–8 low, 6–10 medium, 8–12 hard), with diamond and emerald weights increasing at higher difficulties. Hidden treasure chests are placed in the four side chambers, away from the central spawn area. Counts scale from 2–3 low to 4–5 hard; hard chests can contain Netherite Scrap.
- At event completion, each online participant receives a risk bonus: low = 1 diamond + 2 emeralds, medium = 3 diamonds + 5 emeralds, hard = 5 diamonds + 8 emeralds.
- The 81×81 arena has a visible themed dungeon interior and a concealed bedrock outer shell (side walls, floor, and ceiling). Only the exact generated rare vein positions can be mined; all other block breaking and all block placement are disabled in the cave dimension.
- At 5, 4, 3, 2, and 1 seconds remaining, players see a centered title countdown and chime. At zero, a centered “종료!” title is shown for one second before players are returned.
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
- The cave is a separate custom dimension supplied as data-pack registry data in this mod JAR. The generated arena uses one of five randomly selected visual variants, rare ore clusters, and treasure chests. Its outer shell is bedrock and the dimension blocks player block placement and breaking. No water blocks are placed. The JAR includes `pack.mcmeta` for the Minecraft 1.20.1 data pack format; fully stop and restart the server after installing an updated JAR so the dimension registry is loaded.
- The event has not yet been verified in a live server with the user's full modpack. GitHub Actions verifies Java compilation; an in-game multiplayer test is still required.
