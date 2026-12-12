# 室内最大化与"三段式 / 斜向 / 绕方块"的机制结论

日期：2026-11-23　对象：macekill 1.11.0 / meteor-fly 1.12.0
验证材料：`D:\server\versions\1.21\server-1.21.jar`（混淆，`aru` = `ServerPlayNetworkHandler`）
＋ Fabric Loom 本地 named 镜像 `minecraft-merged-1.21-yarn+build.9`（同版本同字节码，仅映射不同）

---

## 0. 结论摘要

| 命题 | 结论 | 置信度 |
|---|---|---|
| 斜向移动能加伤害 | **不能**。`fallDistance` 只吃实际 `dy`，水平分量完全不进 | 确定（字节码） |
| 斜向/三段能穿墙 | **不能**。`move()` 分轴裁剪 + `isPlayerNotCollidingWithBlocks` 新碰撞检测 + `movedWrongly` 拉回 | 确定（字节码） |
| 单 tick 三段式能超过 19 | **不能**。19 是"不赌 q 起点"的稳健上限；22 只在"客户端包不在本 tick + 5 段全中"时成立 | 高 |
| 跨 tick 三段式能堆更高 | 机制上**可以**（服务端不跑 `travel`，位置只由包驱动），但有 4 个硬约束；室内因天花板**无意义** | 中高（未实测） |
| 室内能打出最大伤害 | **能，但上限 = 脚下净空**（房间高 − 2，封顶 19）。当前实现已吃到；真正的损失在"没去找房间里净空更高的点" | 确定 |
| escape 能绕过方块 | 只能走**真实开口**。1.11.0 的 escape 有一个包数漏洞，净空 ≥18 时第 4 段必被拒 | 确定（代码+机制） |

**两个新发现的缺陷**

1. **escape 的包数没计入名额**：`climbSlots = 5 - usedPackets` 没有减去 escape 那 1 个包。`usedPackets=1`（日志里 93%）时，客户端包 + escape + 4 段爬升 + 落地 = 7 个包，第 6 个（第 4 段爬升）触发 `q > 5 → q = 1`，19² = 361 > 100，**必被拒并把玩家传回 17 格**（真摔 17）。净空 12–17（只需 2–3 段）时安全，≥18 时必挂。
2. **`clearFallDistance` 无效**：`Entity.fall(d, onGround, …)` 在 `d > 0` 时什么都不做（既不加也不清零）。清零只发生在 `onGround=true`（`onLanding()`）或命中 smash（`MaceItem.postDamageEntity` 调 `attacker.onLanding()`）。所以打空/攻击包被丢弃后，19 格 `fallDistance` 会留到下一次真正落地，摔 19 格。

---

## 1. 验证到的机制事实（每条都有字节码出处）

### F1 预算基准 = tick 起点，q = 本 tick 包数，>5 回 1

`ServerPlayNetworkHandler.onPlayerMove`：

```
d17 = packetX - lastTickX;  d19 = packetY - lastTickY;  d21 = packetZ - lastTickZ
d23 = player.getVelocity().lengthSquared()
d25 = d17² + d19² + d21²
if (world.getTickManager().shouldTick()) {
    movePacketsCount++
    i = movePacketsCount - lastTickMovePacketsCount
    if (i > 5) { log("… too frequently"); i = 1; }
    f = isFallFlying ? 300.0f : 100.0f
    if (d25 - d23 > (double)(f * i)) { requestTeleport(player.x,y,z,…); return; }
}
```

- `tick()` 开头 `syncWithPlayerPosition()` 把 `lastTickX/Y/Z` 设为玩家当前位置（上一 tick 的落点）；
- `tick()` 末尾 `lastTickMovePacketsCount = movePacketsCount`，所以 `i` 就是"本 tick 第几个移动包"；
- 判定是**相对 tick 起点的距离平方差**，不是单步位移；`- d23` 是减掉服务端认为的实体速度（通常 0）。
- README 里的 `firstGood` 是旧名字，1.21 实际字段是 `lastTickX/Y/Z`，语义相同。
- 混淆 jar 里 `aru` 同样出现 `float 100.0f`、`float 300.0f`、`iconst_5`、`0.0625d`、`"{} moved wrongly!"`，与 named 镜像一致。

### F2 `q` 到 6 就回 1 —— 这是"包数"上限，不是"高度"上限

| 本 tick 第 n 个包 | q | 预算 | `isqrt(预算−8)` |
|---:|---:|---:|---:|
| 1 | 1 | 100 | 9 |
| 2 | 2 | 200 | 13 |
| 3 | 3 | 300 | 17 |
| 4 | 4 | 400 | 19 |
| 5 | 5 | 500 | 22 |
| 6+ | 1 | 100 | 9 |

`SAFETY_MARGIN=8` 让第一段只能到 9（不是 9.5），所以实际阶梯是 **9 → 13 → 17 → 19**，不是 README 写的 9.5/13.9/17.1/19.8。19.8 是"没有 −8 余量"的理论值。

### F3 预算通过后服务端真的 `move()`，并按轴裁剪

`onPlayerMove` 后段：

```
oldBox = player.getBoundingBox()
dx = packetX - updatedX; dy = packetY - updatedY; dz = packetZ - updatedZ
if (player.isOnGround() && !packet.isOnGround() && dy > 0) player.jump()
player.move(MovementType.PLAYER, new Vec3(dx, dy, dz))
// 用 move 后的残差算 movedWrongly
d25 = (packetX - player.x)² + clamp(dy)² + (packetZ - player.z)²
if (!teleporting && d25 > 0.0625 && !sleeping && !creative && !spectator) {
    movedWrongly = true; log("{} moved wrongly!")
}
if (!noClip && !sleeping && (movedWrongly && world.isSpaceEmpty(player, oldBox)
        || !isPlayerNotCollidingWithBlocks(world, oldBox, packetX, packetY, packetZ))) {
    requestTeleport(oldX, oldY, oldZ, …)
    player.handleFall(player.x - oldX, player.y - oldY, player.z - oldZ, packet.isOnGround())
    return
}
```

- `Entity.move` 内部 `adjustMovementForCollisions` 分轴裁剪（Y→X→Z），斜向穿墙角会被逐轴挡下；
- `isPlayerNotCollidingWithBlocks` 的实现是：把**旧 box** 平移到目标位置，遍历目标位置碰撞到的方块，**只要存在一个"旧 box 没碰到"的方块就返回 true**（= 有新碰撞）→ 调用处 `!true` 为 false → 不跳过 → 传送回去；
- 唯一豁免是 `player.noClip`（旁观/部分插件）和 `isSpaceEmpty(oldBox)==false`（**移动前就卡在方块里**）。后者对纯客户端包不可达：你没法先把自己塞进墙里。

### F4 `fallDistance` 只吃 `dy`，且只有两处清零

`Entity.move` 末尾：`this.fall(vec3.y, this.isOnGround(), blockState, blockPos)` —— 传的是**裁剪后的实际 y 分量**。

`Entity.fall(d, onGround, state, pos)`：

```
if (onGround) {
    if (fallDistance > 0) { state.getBlock().onLandedUpon(…, fallDistance); emit(HIT_GROUND) }
    onLanding();                 // fallDistance = 0
} else if (d < 0.0) {
    fallDistance -= (float) d;   // d 负 → 增加
}
```

`fallDistance` 的全部写入点（Entity 字节码）：`baseTick` 岩浆 ×0.5、NBT 读档、入流体时压到 1、`onLanding()` 清零、`fall()` 累加。**没有任何"上升包会清零"的分支**。

清零的第二条路径：`MaceItem.postDamageEntity` →

```
if (shouldDealAdditionalDamage(attacker)) attacker.onLanding();
```

而 `PlayerEntity.attack` 里 `postDamageEntity` 只在 `postHit` 返回 true（命中）时调用。所以：

- 命中 smash → 服务端自己清零，不会摔；
- 打空 / 攻击包被服务端丢弃（超距、目标已移除）→ **不清零**，下一次 `onGround=true` 的包触发 `onLandedUpon(19)`，真摔 19。

`clearFallDistance` 发的 `y + 0.05` 属于 `d > 0` 分支，**不清零**；随后客户端真实包把服务端拉回地面 0.05，`d = −0.05` 反而 `+0.05`。它是无效的（甚至微增）。

### F5 攻击距离以**服务端**位置算，3.0 + 1.0 = 4.0

```
onPlayerInteractEntity:
  if (player.canInteractWithEntityIn(entity.getBoundingBox(), 1.0)) packet.handle(...)
PlayerEntity.canInteractWithEntityIn(box, pad):
  range = getEntityInteractionRange() + pad        // 3.0 + 1.0
  return box.squaredMagnitude(getEyePos()) < range²
```

`player.entity_interaction_range` 的 `ClampedEntityAttribute` 构造是 `3.0d`（0–64）。所以眼睛到 hitbox 最近点 < 4.0 才处理。

关键：`getEyePos()` 是**服务端玩家**的眼睛。escape 之后服务端站在出口，距离要按出口重算；客户端算的 `eyeDistance` 不算数。

### F6 服务端玩家不做物理模拟，位置只由包驱动

`ServerPlayNetworkHandler.tick()`：

```
syncWithPlayerPosition()          // lastTick = 当前
player.prevX/Y/Z = player.x/y/z
player.playerTick()               // 饥饿/经验等，不动位置
player.updatePositionAndAngles(lastTickX, lastTickY, lastTickZ, yaw, pitch)
ticks++
lastTickMovePacketsCount = movePacketsCount
```

`PlayerEntity.aiStep` 的 `travel` 分支要求 `isControlledByLocalInstance()`，服务端为 false。所以服务端玩家不会自己下落，`fallDistance` 也不会漂移——完全由包决定。这是 spoof 可行的根基，也是"跨 tick 堆高"在机制上可能的原因。

### F7 重锤伤害分段与暴击

`MaceItem.getBonusAttackDamage`：`h = fallDistance`

```
h ≤ 3  → 4h
h ≤ 8  → 12 + 2(h − 3)
h > 8  → 22 + (h − 8)
再 + EnchantmentHelper.getSmashDamagePerFallenBlock(...) * h    // 密度附魔
```

`shouldDealAdditionalDamage` = `fallDistance > 1.5 && !isFallFlying()`。
`PlayerEntity.attack`：`damage += bonus` 之后才判暴击，条件里包含 **`attackCooldownProgress > 0.9`**、`fallDistance > 0`、`!onGround`、`!isClimbing`、`!isTouchingWater`、无失明、无载具、`!isSprinting()`，满足则 `damage *= 1.5`。**mace 加成会被 1.5 放大**。

---

## 2. 假设树推演

### H1「三段式 TP 能突破 19」

**若成立**：分三段把服务端推得更高，fallDistance 更大。
**若不成立（事实）**：单 tick 内高度受 `100·q` 抛物线与 `q ≤ 5` 双重约束。第 5 个包最高 22，第 6 个包回落到 9。`MAX_HEIGHT=19` 让 4 段（9/13/17/19）在 q=1..4 与 q=2..5 两种时序下都安全。
**再假设**：把 `MAX_HEIGHT` 提到 22、`usedPackets=0` 时，阶梯 9/13/17/19/22 的第 5 段 q=5（500 ≥ 484）成立。但只要客户端本 tick 有任何移动包（含 Look/OnGroundOnly），第 5 段就是第 6 个包 → q=1 → 484 > 100 → 被拒 → 传送回 19 并真摔。`usedPackets` 统计的是"客户端已发送"，服务端收包时序不可观测，所以这是一次**赌 7% 概率**的下注。结论：19 是正确工程上限，22 不值得。

**若"三段式"指跨 tick**：见 H4。

### H2「斜向移动能加伤害」

**若成立**：斜着下落，水平分量也算。
**若不成立（事实）**：`fall(vec3.y, …)`，水平分量不进 `fallDistance`；而预算按 `dx²+dy²+dz²` 计。斜向 = 花更多预算换同样伤害，纯亏损。
**再假设**：斜向有没有别的收益？有且只有一个——**escape**：水平走出门/窗，让后续爬升有净空。代价是 `d²` 要从每个 climb 包的预算里扣（`maxAbs = isqrt(100q − 8 − d²)`）。所以 escape 的距离越近越好，`findEscape` 按距离从 2 格起扫是对的。

### H3「能绕过方块（穿墙/穿天花板）」

**若成立**：室内可以直接顶穿屋顶打 19。
**若不成立（事实）**：`move()` 裁剪 → 位置停在方块表面；残差 `> 0.0625` → `movedWrongly`；旧 box 为空 → `requestTeleport` 回原位。即使残差为 0（正好贴在表面），`isPlayerNotCollidingWithBlocks` 也会因为"新位置碰到旧位置没碰到的方块"而拉回。
**再假设**：有没有豁免？
- `noClip`：生存不可得；
- 旧 box 已卡在方块里：`movedWrongly` 不拉回，但新碰撞检查仍会拉回；且纯客户端无法先卡进去；
- **半砖/楼梯/活板门的缝隙**：不是"绕过"，是真实开口，`sweepClear` 用 0.5 格步长 + 0.6 宽 box 能正确识别；
- **爬行姿态**：1 格高缝隙可以爬过去，但 `headroom` 用的是当前 pose 的 box（0.6 高），会在 1 格空间里返回 1，而 smash 需要 >1.5，无意义；且站起来会被卡。
结论：**穿墙没有第三种可能**，唯一路径是真实开口。

### H4「跨 tick 三段式能堆更高」

**若成立**：每 tick 爬 2–4 段，几 tick 堆到 40+，再一次落回。
**机制核查**：服务端不跑 `travel`（F6），位置在 tick 间保留；`q` 每 tick 重置；每段 ≤9.5 时跨 tick 安全。所以**位置层面可行**。
**若不成立的情形**（四个硬约束）：
1. **客户端自己的位置包**：站定且不转头时 `ClientPlayerEntity.sendMovementPackets` 什么都不发（位移 ≤2e-4 且 20 tick 未发才强制发一次）；一旦移动/被击退，`PositionAndOnGround` 会把服务端从高空拽向地面，残差 19 格 → `movedWrongly` → 传送回高空，客户端被反复拉上去。所以只能在"完全站定"时用。
2. **`floating` 检测**：每 tick 的包 `dy ≥ −0.03125` 且无 ground collision → `floating=true` → `floatingTicks++`，超过阈值踢 "floating too long"。短跨 tick（2–3 tick）不触发，长悬空会。
3. **可见性**：服务端玩家真的在高空，实体追踪会把位置广播给周围玩家。
4. **攻击距离**：下降没回到目标 4 格内，攻击包被静默丢弃。
**再假设**：室内呢？天花板把每 tick 的爬升卡在净空，跨 tick 一点用都没有。所以"跨 tick 三段式"只对**室外/无顶**有意义，而室外直接跳下来就行，收益不成比例。结论：**不建议实现**。

### H5「室内能打出最大伤害」

**若成立**：室内也能 19 格。
**若不成立**：室内上限 = `headroom` = 房间高度 − 2（整数），封顶 19。表：

| 房间高 | 净空 | smash 加成 | 暴击后总伤（空手重锤，无甲） |
|---:|---:|---:|---:|
| 3 | 1 | 0（<1.5 无 smash） | 9 |
| 4 | 2 | 8 | 21 |
| 5 | 3 | 12 | 27 |
| 6 | 4 | 14 | 30 |
| 8 | 6 | 18 | 36 |
| 10 | 8 | 22 | 42 |
| 12 | 10 | 24 | 45 |
| 15 | 13 | 27 | 49.5 |
| 19 | 17 | 31 | 55.5 |
| 21 | 19 | 33 | 58.5 |

**再假设**：室内真正的损失不是"爬不上去"，而是**没有去找房间里净空最高的点**。站在吊灯/横梁下面净空 3，旁边楼梯井净空 10，当前逻辑只在脚下爬 3（+12），不会横移 5 格去打 10（+24）。`findEscape` 只在 `effective < 12` 时触发，且要求出口净空 ≥12，把"室内 3 → 室内 10"这条路排除了。
若把门槛改成"收益 > 成本"（比如 `room ≥ effective + 3`），收益是每多 1 格 +1～2 点伤害，成本是 1 个 escape 包 + 水平偏移压缩爬升预算。以 3→10 为例：escape 5 格（25），10 格需 2 段（9/10），第 2 段预算 200−8−25=167 ≥ 100 ✓，包数 1+2+1=4，安全。**净赚 +12 伤害**。
结论：室内最大化的下一步不是"更高"，是"**先走到房间里净空最高的点**"。

### H6「escape 是安全的」

**若成立**：走出去打完再走回来，无副作用。
**若不成立**：三个未处理的代价——
1. **攻击距离按服务端位置重算**（F5）。出口若在目标反方向 8 格，客户端 3 格、服务端 11 格 → 攻击包被静默丢弃 → 白费 burst + 不清零 → 下次落地摔 19。
2. **回程失败会卡在出口**。`returnFrom` 路径碰撞时选择"不发包"，但客户端下一个真实位置包会沿对角线切墙 → `movedWrongly` → 传送回出口，人被拽出房间。
3. **包数超限**（见 §3.1）：净空 ≥18 时第 4 段必被拒。
**再假设**：如果出口净空只有 8–11，escape 不划算吗？`MIN_ESCAPE_ROOM=12` 把 8–11 一刀切掉了。但 8 格已经是 +22，对比室内 3 格 +12，净赚 +10——只是"12"这个门槛把它挡了。门槛应改为"相对当前净空的增量"，不是绝对值。

---

## 3. 代码层缺陷（按严重度）

### 3.1 escape 的包数没有计入名额（严重，会真摔）

`FallSpoof.spoof`：

```java
int climbSlots = MAX_BURST_PACKETS - Math.max(0, usedPackets);   // 5 - 1 = 4
List<Double> up = climb(budgetBase, effective, climbSlots, escape);
```

`path` 实际是 `[escape] + up + [landing]`。`usedPackets=1` 时总包数 = 1(客户端) + 1(escape) + 4(climb) + 1(landing) = 7。第 6 个包（climb 第 4 段）触发 `q=6 → 1`，19² = 361 > 100 → 拒绝 → `requestTeleport` 回第 3 段（17）→ 真摔 17。

- 净空 ≤17（2–3 段）：最后一段是第 4/5 个包，安全；
- 净空 ≥18（4 段）：必挂；
- `usedPackets=0`：安全（第 5 个包 q=5）。

修复：`climbSlots = MAX_BURST_PACKETS - usedPackets - (escape > 0 ? 1 : 0)`。

### 3.2 `clearFallDistance` 无效（中，打空会摔）

见 F4。`d > 0` 不清零。命中 smash 时由 `MaceItem.postDamageEntity` 清零，所以"命中就没事"；打空/包被丢弃时 fallDistance 留到下次落地。

可行的修法只有三种：
- 接受（原版真实下落打空也会摔）；
- 打空前确认"一定会命中"（目标存在、距离 <4、无无敌帧）；
- 落地前用水/干草堆/床/蜘蛛网缓冲（环境依赖）。

不建议发 `onGround=true` 的包——那会直接触发 `onLandedUpon(19)`。

### 3.3 `headroom` 整数化（轻，损失 0.5 格档）

半砖天花板净空 5.5 时返回 5，少 1 点伤害。改成 `double` 只需把 `for (int height…)` 换成 0.5 步长；但 `climb` 与 `MAX_HEIGHT` 都是 int，收益 <1 点，优先级低。

### 3.4 文档与代码不一致（轻）

- README "基准是 `firstGood`" → 1.21 字段是 `lastTickX/Y/Z`；
- README 阶梯 "9.5 → 13.9 → 17.1 → 19.8" → 代码有 `SAFETY_MARGIN=8`，实际 9 / 13 / 17 / 19；
- README "打空不会自伤：攻击后补的上行包会让服务端清零" → 上行包不清零，见 F4；
- README 1.11.0 表格 "usedPackets=0 → 5 段 19.8" → `MAX_HEIGHT=19` 时 `climb` 到 19 就停，实际 4 段。

---

## 4. 合并结论

1. **伤害只能靠"垂直高度"买**。斜向、水平、三段的花样都不改变 `fallDistance` 的定义；它们唯一的价值是**把服务端送到一个净空更大的地方**。
2. **单 tick 是硬边界**。19 格是"不赌时序"的上限；22 需要 `usedPackets=0` 且 5 段全中，失败即真摔。跨 tick 在机制上能突破 19，但只在"站定不动 + 室外 + 短悬空"时成立，工程收益为负。
3. **室内上限 = 脚下净空**，当前实现已经吃到；要再提升，必须把 `findEscape` 从"找 ≥12 的室外出口"改成"找房间里净空更高的点"，收益可达 +10～+12，且包数安全。
4. **绕方块不存在**。`move` 裁剪 + 新碰撞检测 + `movedWrongly` 三重锁死；能过的只有真实开口，而真实开口的代价（距离重算、回程、包数）当前只处理了一半。
5. **最先要修的是 escape 的包数**：这是唯一"会主动造成真摔"的缺陷，且正好落在 1.11.0 新功能上。

---

## 5. 仍存在的不确定性

| 项 | 说明 |
|---|---|
| 反作弊 | 以上全部是**原版**逻辑。Grim/NCP/Vulcan 会额外记账（同 tick 多包、垂直往返），行为未在目标服务器实测 |
| 收包时序 | `usedPackets` 是客户端发送计数，服务端 `q` 是接收计数；两者在网络抖动下可差 1–2。`budgetBase=0` 已按最坏情况保守处理，但 22 格方案依赖这个差值 |
| escape 距离 | 未实测"服务端位置在出口"时攻击包被丢弃的比例；这决定 escape 是否值得默认开启 |
| `headroom` 浮点 | 半砖/楼梯/活板门/爬行姿态下的 box 高度差，可能让 `headroom` 高估 0.5–1 格 |
| 跨 tick | 未实测；`floating` 阈值、实体追踪广播、客户端 20 tick 强制位置包的交互都只有字节码推断 |
| 版本 | 只对 1.21（协议 767）。1.21.2+ 包结构与 `handleMovePlayer` 可能变动 |
