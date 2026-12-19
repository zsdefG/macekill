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

## 命名配置档案（Mace_config）

启动时在 `config/Mace_config/` 创建配置文件夹；所有 `/config save|load` 文件都放在这里，文件名自动补 `.json`。

- `/macekill config save <文件名>`：只保存 MaceKill 模块（模块 / 战斗 / 移动 / 诊断 / 界面设置）；
- `/macekill config load <文件名>`：加载 MaceKill 配置（也接受全体配置并只提取 MaceKill 部分），加载前自动把当前设置备份到 `config/Mace_config/_backup/`，失败会回滚并打印原因；文件名可用 Tab 补全；
- `/macekill config list`：列出 `Mace_config` 中全部文件及摘要（类型 / 模块数 / 项数）；
- `/macegui config save <文件名>` 保存**全体模块**，`/macegui config load` 自动识别单模块/全体两种文件；
- 各模块命令：`/mace config ...`（MaceAura）、`/macetarget config ...`（Target）、`/macegui config ...`（MaceGUI，全体保存 + 双格式识别）；
- 界面入口：F12 → `MaceGUI ·插件` 页 → 配置管理 →「模块配置（MaceKill / Aura / Target / MaceGUI）」；顶部并列芯片选择保存范围（全部 / 单模块）；加载会先打开**加载预览**，显示各模块改动项数 / 变动键 / schema 迁移或错误并支持勾选要应用的模块，确认后按文件自身类型恢复并自动备份当前设置。

界面热键默认 **F12**，可在界面「界面」页修改。

## 插件

- [MaceAura](https://github.com/zsdefG/maceaura) —— 蓄力 / MaxDPS
- [MaceTarget](https://github.com/zsdefG/macetarget) —— 独立索敌与 TargetHUD
- [MaceGUI](https://github.com/zsdefG/macegui) —— 水印、FPS/Ping、HUD 布局

## 界面与状态（2.0.16 起）

- 设置页支持**搜索**（按名称/ID/说明过滤）、**点击分组标题折叠/展开**、悬停显示**说明提示**；
- 底栏提供 **重置本页** 与三个预设：`原版PvP` / `高压防空` / `BY_HAND`；
- 底部常驻一行 HUD 状态：`MaceKill 开/关 · 冷却 Nt · 最近跳过原因`；
- 内置界面组件在插件列表里的名称为 `NightX`，MaceGUI 插件名为 `MaceGUI`（不再重名）。

## 旧版本

见 [zsdefG/macekill-legacy](https://github.com/zsdefG/macekill-legacy)。

## 许可证

GPL-3.0，移植自 LiquidBounce 的 MaceKill 模块（CCBlueX）。
