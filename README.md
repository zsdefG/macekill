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

The GUI key is **F12** by default and can be changed in the GUI's 界面 tab.

## Add-ons

- [MaceAura](https://github.com/zsdefG/maceaura) - combat modes (charge / teleport strike / MaxDPS)
- [MaceTarget](https://github.com/zsdefG/macetarget) - independent target selection and TargetHUD
- [MaceGUI](https://github.com/zsdefG/macegui) - watermark, FPS/ping, HUD layout

## Legacy builds

Older versions (including the pre-add-on 1.9.x / 1.14.x builds) are archived in [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy).

## License

GPL-3.0. Ported from LiquidBounce's MaceKill module (CCBlueX).
