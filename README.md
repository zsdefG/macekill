# MaceKill

> 中文文档 / Chinese: [README.zh-CN.md](README.zh-CN.md)

Client-side Fabric mod for **Minecraft 1.21 / 1.21.1** that makes the mace smash attack land reliably: it fakes the fall distance right before the attack, optionally wears an elytra so the burst has a much larger movement budget, and holds uncharged swings until the attack gauge is full.

MaceKill is also the **host** for the MaceKill add-on family. Its NightX GUI, settings framework, HUD service and command bus are exposed as a small public API (`dev.macekill.api`) that the add-ons build on.

## Requirements

- Minecraft 1.21.1
- Fabric Loader >= 0.16.5
- Fabric API
- Java 21

## Usage

| Command | Effect |
|---|---|
| `/macekill open` | open the NightX GUI |
| `/macekill gui` | same, opened on the next client tick |
| `/macekill on` / `off` | enable / disable the module |
| `/macekill speed <2-34>` | fall height used for the spoof |
| `/macekill key <name>` | bind the toggle key |
| `/macekill debug` / `crit` / `offhand` / `shield` / `charge` / `elytra` | toggles |
| `/macekill addons` | list loaded add-ons |

## Named config profiles (Mace_config)

`config/Mace_config/` is created at startup; all config files live there (`.json` is appended automatically). `/macekill config save <file>` stores only MaceKill; `/macekill config load <file>` restores it (and accepts an all-module bundle by extracting MaceKill) with chat feedback, auto-backing up current settings to `config/Mace_config/_backup/` and rolling back on failure; `/macekill config load|save` complete file names with Tab and `/macekill config list` prints file summaries. `/macegui config save` stores every module; `/macegui config load` recognises both single-module and all-module files. Per-module commands: `/mace config ...` (MaceAura), `/macetarget config ...` (Target), `/macegui config ...` (MaceGUI); the GUI manager is under the MaceGUI tab.

The GUI key is **F12** by default and can be changed in the GUI's 界面 tab.

## Add-ons

- [MaceAura](https://github.com/zsdefG/maceaura) - combat modes (charge / MaxDPS)
- [MaceTarget](https://github.com/zsdefG/macetarget) - independent target selection and TargetHUD
- [MaceGUI](https://github.com/zsdefG/macegui) - watermark, FPS/ping, HUD layout

## Screen and status (since 2.0.16)

- Settings can be **searched** (label/id/description), groups **collapse** on header click, and hovering a row shows its **tooltip**;
- The footer has **Reset tab** plus three presets: `原版PvP` / `高压防空` / `BY_HAND`;
- A persistent HUD line shows `MaceKill on/off · cooldown Nt · last skip reason`;
- The built-in tab is registered as `NightX`; the MaceGUI add-on registers as `MaceGUI` (no name collision).

## Legacy builds

Older versions (including the pre-add-on 1.9.x / 1.14.x builds) are archived in [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy).

## License

GPL-3.0. Ported from LiquidBounce's MaceKill module (CCBlueX).
