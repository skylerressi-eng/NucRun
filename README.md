# NucRun

A Fabric mod for Minecraft **26.3** that's built for Crystal Nucleus runs in Hypixel SkyBlock.

![preview](docs/preview.png)

## Features

- **Crystal tracker**: shows all 5 crystals (Amber, Amethyst, Jade, Sapphire, Topaz) as Missing, Found or Placed, with the split time for each one. A row flashes when its crystal changes, and a progress bar fills as you collect them.
- **Run timer**: starts on its own when you find the first crystal of a run and stops when you get the Nucleus loot. Tracks your PB and average. While a run is going, a pace bar shows how you're doing against your PB.
- **Run counter**: counts lifetime and session runs, plus runs per hour. Stats are saved to `config/nucrun.json`.
- **Nucleus Slots**: a slot machine spins after every run.
  - **OG style** (default): it looks like a SkyBlock chest menu. You get the real chest GUI, glass-pane border lights that chase while it rolls, SkyBlock items scrolling through the slots, a tooltip with the result and an RNG Meter, and your last 9 spins along the bottom row. On a jackpot the prize floods the whole menu; on a fail the panes go red.
  - **Casino style**: the slot-machine cabinet. Switch with `/nucrun style`.
  - **Divan's Alloy** drops: all 3 reels land on Alloy and you get a JACKPOT.
  - **Dye** drops: all 3 reels land on Dye and you get a JACKPOT.
  - **Profitable run**: all 3 reels land on your best drop (e.g. a Flawless Jade Gemstone) and it says **PROFIT!** with the coins you made. Loot is valued at bazaar instant-sell prices from Hypixel's public API. The run cost is a Jungle Key plus the 6 robot parts at instant-buy (SkyHanni's convention); change it with `/nucrun cost`.
  - **Losing run** (loot worth less than the cost): the reels miss and it says **FAILED**, with the loss. Sometimes it's a near miss where 2 jackpots line up and the third slides just past.
  - It has a lever pull, motion-blurred reels, a drum roll when two jackpots line up, flying coins, confetti, screen shake, a dry-streak counter, your last 12 spins and some salty messages when you lose.
  - The reels show the **real SkyBlock items**: Divan's Alloy, Gemstone Mixture, the Flawless gems, all 6 robot parts, Sludge Juice, Treasurite, Mithril and the Jungle Key. The HUD shows the real crystals. These are SkyBlock's own head textures, loaded from Mojang's skin server, so they show up everywhere. If Hypixel's resource pack is loaded, the mod uses the pack's newer models instead. Dyes use the vanilla dye.
  - The reels spin fast (30 symbols a second) and stop one by one. When two jackpots line up, the last reel spins for an extra 3 seconds.
  - If the alloy or dye message arrives a moment late, the reels are steered to the right result, or you get a **BONUS SPIN**.
- Only *your* loot counts. Player, party and guild chat, and "WOW! Someone found…" broadcasts can't fake a run or a jackpot.

The HUD only shows in the Crystal Hollows. It reads the `Area:` line in the tab list.

## Commands

| Command | What it does |
|---|---|
| `/nucrun start` / `stop` / `reset` | Control the timer and crystals by hand |
| `/nucrun complete` | Count a run by hand (also spins) |
| `/nucrun spin [alloy\|dye\|profit\|fail]` | Test the slot machine (doesn't count in your stats) |
| `/nucrun cost [parts\|apparatus\|key\|none\|<coins>]` | What one run costs: a run worth less than this says FAILED |
| `/nucrun style [og\|casino]` | OG SkyBlock menu or casino cabinet |
| `/nucrun hud` / `anywhere` / `slots` / `sounds` | Toggle features on and off |
| `/nucrun pos <x> <y>` | Move the HUD |
| `/nucrun scale <0.5-3>` | Resize the HUD |
| `/nucrun stats` / `resetstats` | Show or wipe lifetime stats |

## Install

Requires Fabric Loader 0.20.1+, Fabric API 0.169+ and Java 25.
Download [`NucRun.jar`](../../raw/claude/pensive-clarke-cc2mkq/NucRun.jar) (Minecraft 26.3) and put it in your `mods` folder. Still on 26.2? Use [`NucRun-26.2.jar`](../../raw/claude/pensive-clarke-cc2mkq/NucRun-26.2.jar) instead.

Type `/nucrun` in game to open the dashboard (stats, run-time chart, recent loot, settings, drag-to-move HUD).

## Build

```bash
./gradlew build
```

The jar is written to `build/libs/`.
