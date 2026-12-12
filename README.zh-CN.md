# MaceKill（宿主）

面向 **Minecraft 1.21 / 1.21.1** 的 Fabric 客户端模组：在攻击前伪造下落距离，让重锤的 smash 稳定生效；可临时穿鞘翅扩大服务端移动预算；未满蓄力的攻击会被扣在客户端，攒满再放。

MaceKill 同时是 **MaceKill 插件家族的宿主**：NightX 界面、设置框架、HUD 服务和命令总线通过 `dev.macekill.api` 对外开放，插件在此基础上扩展。

## 环境要求

- Minecraft 1.21.1
- Fabric Loader >= 0.16.5
- Fabric API
- Java 21

## 命令

| 命令 | 作用 |
|---|---|
| `/macekill open` | 打开 NightX 界面 |
| `/macekill gui` | 同上，下一客户端 tick 打开 |
| `/macekill on` / `off` | 开关模组 |
| `/macekill speed <2-34>` | 设置伪造的下落高度 |
| `/macekill key <name>` | 绑定开关热键 |
| `/macekill debug` / `crit` / `offhand` / `shield` / `charge` / `elytra` | 各项开关 |
| `/macekill addons` | 列出已加载插件 |

界面热键默认 **F12**，可在界面「界面」页修改。

## 插件

- [MaceAura](https://github.com/zsdefG/maceaura) —— 蓄力 / 传送打击 / MaxDPS
- [MaceTarget](https://github.com/zsdefG/macetarget) —— 独立索敌与 TargetHUD
- [MaceGUI](https://github.com/zsdefG/macegui) —— 水印、FPS/Ping、HUD 布局

## 旧版本

见 [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy)。

## 许可证

GPL-3.0，移植自 LiquidBounce 的 MaceKill 模块（CCBlueX）。
