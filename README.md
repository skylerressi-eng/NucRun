# NucRun

A Fabric mod for Minecraft **26.2** that's built for Crystal Nucleus runs in Hypixel SkyBlock.

![preview](docs/preview.png)

## Features

- **Crystal tracker**: shows all 5 crystals (Amber, Amethyst, Jade, Sapphire, Topaz) as Missing, Found or Placed, with the split time for each one.
- **Run timer**: starts on its own when you find the first crystal of a run and stops when you get the Nucleus loot. Tracks your PB and average.
- **Run counter**: counts lifetime and session runs. Stats are saved to `config/nucrun.json`.
- **Nucleus Slots**: a slot machine spins after every run.
  - **Divan's Alloy** drops: all 3 reels land on Alloy and you get a JACKPOT.
  - **Dye** drops: all 3 reels land on Dye and you get a JACKPOT.
  - Anything else (Gemstone Mixture, etc.): the reels miss and it says **FAILED**. Sometimes it's a near miss where 2 jackpots line up and the third slides just past.
  - It has sounds, confetti, screen shake, a dry-streak counter and some salty messages when you lose.

The HUD only shows in the Crystal Hollows. It reads the `Area:` line in the tab list.

## Commands

| Command | What it does |
|---|---|
| `/nucrun start` / `stop` / `reset` | Control the timer and crystals by hand |
| `/nucrun complete` | Count a run by hand (also spins) |
| `/nucrun spin [alloy\|dye\|fail]` | Test the slot machine |
| `/nucrun hud` / `anywhere` / `slots` / `sounds` | Toggle features on and off |
| `/nucrun pos <x> <y>` | Move the HUD |
| `/nucrun stats` / `resetstats` | Show or wipe lifetime stats |

## Install

Requires Fabric Loader 0.20.1+, Fabric API and Java 25.
Put `nucrun-1.0.0.jar` in your `mods` folder.

## Build

```bash
./gradlew build
```

The jar is written to `build/libs/`.
