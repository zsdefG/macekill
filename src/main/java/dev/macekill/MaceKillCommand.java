package dev.macekill;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.macekill.api.MaceApi;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Client side {@code /macekill} command.
 *
 * <p>It is registered through Fabric's client command API, so the command lives in the client's own
 * {@code CommandDispatcher}: it is never sent to the server, and the vanilla suggestion popup
 * computes Tab completion for it locally. Execution is therefore also handled by Fabric, which
 * cancels {@code ClientPacketListener#sendCommand} for client commands before the packet is built.</p>
 *
 * <pre>
 * /macekill open            turn the module on
 * /macekill close           turn it off
 * /macekill speed           print the current fall height
 * /macekill speed &lt;2-34&gt;    set the fall height
 * /macekill key             print the hotkey and wait for the next key press
 * /macekill key &lt;name&gt;      bind the hotkey, e.g. g / f6 / mouse4 / none
 * /macekill debug           toggle the diagnostics
 * /macekill crit            toggle the automatic critical hit
 * /macekill offhand         toggle borrowing the mace from the offhand
 * /macekill shield          toggle axe-before-mace against a blocking target
 * /macekill charge          hold automatic attacks until the attack gauge is full
 * /macekill elytra          wear an elytra for the burst to triple the movement budget
 * </pre>
 */
public final class MaceKillCommand {

    private static final List<String> KEY_NAMES = List.of(
            "g", "f", "r", "v", "c", "x", "z",
            "space", "shift", "ctrl", "alt", "tab",
            "mouse1", "mouse2", "mouse3", "mouse4", "mouse5",
            "none", "reset", "default");

    private static final SuggestionProvider<FabricClientCommandSource> KEY_NAME_SUGGESTIONS =
            MaceKillCommand::suggestKeyNames;
    private static final SuggestionProvider<FabricClientCommandSource> CONFIG_FILE_SUGGESTIONS =
            MaceKillCommand::suggestConfigFiles;

    private MaceKillCommand() {
    }

    public static void register() {
        // The shared /mace tree: MaceKill contributes `open`, consumers add their own subcommands.
        MaceApi.commands().register(ClientCommandManager.literal("open")
                .executes(context -> openGui(context.getSource())));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(build());
            dispatcher.register(MaceApi.commands().root());
        });
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> build() {
        return ClientCommandManager.literal("macekill")
                .executes(context -> {
                    usage(context.getSource());
                    return 1;
                })
                .then(ClientCommandManager.literal("open")
                        .executes(context -> openGui(context.getSource())))
                .then(ClientCommandManager.literal("gui")
                        .executes(context -> showGui(context.getSource())))
                .then(ClientCommandManager.literal("on")
                        .executes(context -> setEnabled(context.getSource(), true)))
                .then(ClientCommandManager.literal("close")
                        .executes(context -> setEnabled(context.getSource(), false)))
                .then(ClientCommandManager.literal("off")
                        .executes(context -> setEnabled(context.getSource(), false)))
                .then(ClientCommandManager.literal("speed")
                        .executes(context -> showSpeed(context.getSource()))
                        .then(ClientCommandManager.argument("value", StringArgumentType.word())
                                .executes(context -> setSpeed(context.getSource(),
                                        StringArgumentType.getString(context, "value")))))
                .then(ClientCommandManager.literal("key")
                        .executes(context -> waitForKey(context.getSource()))
                        .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                .suggests(KEY_NAME_SUGGESTIONS)
                                .executes(context -> bindKey(context.getSource(),
                                        StringArgumentType.getString(context, "name")))))
                .then(ClientCommandManager.literal("debug")
                        .executes(context -> toggleDebug(context.getSource())))
                .then(ClientCommandManager.literal("crit")
                        .executes(context -> toggleCrit(context.getSource())))
                .then(ClientCommandManager.literal("offhand")
                        .executes(context -> toggleOffhand(context.getSource())))
                .then(ClientCommandManager.literal("shield")
                        .executes(context -> toggleShield(context.getSource())))
                .then(ClientCommandManager.literal("charge")
                        .executes(context -> toggleCharge(context.getSource())))
                .then(ClientCommandManager.literal("elytra")
                        .executes(context -> toggleElytra(context.getSource())))
                .then(ClientCommandManager.literal("addons")
                        .executes(context -> listAddons(context.getSource())))
                .then(ClientCommandManager.literal("config")
                        .executes(context -> configUsage(context.getSource()))
                        .then(ClientCommandManager.literal("list")
                                .executes(context -> configList(context.getSource())))
                        .then(ClientCommandManager.literal("save")
                                .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                        .suggests(CONFIG_FILE_SUGGESTIONS)
                                        .executes(context -> configSave(context.getSource(),
                                                StringArgumentType.getString(context, "name")))))
                        .then(ClientCommandManager.literal("load")
                                .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                        .suggests(CONFIG_FILE_SUGGESTIONS)
                                        .executes(context -> configLoad(context.getSource(),
                                                StringArgumentType.getString(context, "name"))))));
    }

    /**
     * 蓄力闸门开关。
     *
     * <p>开着的时候，自动打击（按住左键、连点器、KillAura）打出来的攻击包会被扣在客户端，等蓄力条
     * 攒满再放一包，于是每一锤都是 1.5 倍暴击，代价是出手频率降到攻击冷却那么慢。关掉回到
     * 1.8.1 的刷包节奏：频率最高，但暴击只在偶尔攒满时触发。</p>
     */
    /** MaceKill is the host; add-ons such as MaceAura are listed underneath it. */
    private static int listAddons(FabricClientCommandSource source) {
        source.sendFeedback(net.minecraft.network.chat.Component.literal(
                "MaceKill（宿主）· 已加载插件 " + MaceApi.addons().size() + " 个"));
        for (MaceApi.Addon addon : MaceApi.addons()) {
            source.sendFeedback(net.minecraft.network.chat.Component.literal(
                    " - " + addon.name() + " " + addon.version() + "（插件）"));
        }
        return 1;
    }

    private static int toggleCharge(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        module.setCharge(!module.isCharge());
        MaceKillConfig.save(module);
        if (module.isCharge()) {
            chat(source, "自动打击蓄力已开启：长按左键/连点器/KillAura 的攻击会先攒满蓄力条再打出手，"
                    + "每一锤都是 1.5 倍暴击（出手频率降到攻击冷却那么慢）", ChatFormatting.GREEN);
        } else {
            chat(source, "自动打击蓄力已关闭：回到刷包节奏，频率最高，暴击只在碰巧攒满时触发",
                    ChatFormatting.GRAY);
        }
        return 1;
    }

    /**
     * 鞘翅加速开关。
     *
     * <p>打开之后，只要 {@code FallHeight} 超过 19，就会在发包前把背包或副手里的鞘翅点进胸槽，一轮
     * 结束立刻换回来。穿着的这一 tick 服务端按 300 而不是 100 算移动额度，可到 34 格；没穿的时候
     * 依旧是 19 格封顶。背包里没有可用鞘翅（有但耐久只剩 1 也算不可用）时静默回退，不会不发包。</p>
     */
    private static int toggleElytra(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        module.setElytraBoost(!module.isElytraBoost());
        MaceKillConfig.save(module);
        if (module.isElytraBoost()) {
            chat(source, "鞘翅加速已开启：FallHeight 超过 " + FallSpoof.MAX_HEIGHT + " 格时，"
                    + "会把背包或副手里的鞘翅点进胸槽借移动额度（服务端按 300 而不是 100 算），"
                    + "最高 " + FallSpoof.GLIDE_MAX_HEIGHT + " 格，打完立刻换回。"
                    + "没有可用鞘翅时按 " + FallSpoof.MAX_HEIGHT + " 格发。", ChatFormatting.GREEN);
        } else {
            chat(source, "鞘翅加速已关闭：不再穿鞘翅，FallHeight 超过 " + FallSpoof.MAX_HEIGHT
                    + " 格的部分无效。", ChatFormatting.GRAY);
        }
        return 1;
    }

    /**
     * Axe-before-mace. Only an axe satisfies {@code LivingEntity#canDisableShield}; the mace has no
     * such path, so a blocking target is otherwise immune to every smash in the game.
     */
    private static int toggleShield(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        module.setShieldBreak(!module.isShieldBreak());
        MaceKillConfig.save(module);
        if (module.isShieldBreak()) {
            chat(source, "破盾已开启：目标举盾时，先切斧头打一下（原版只有斧头能让盾牌进入 5 秒冷却），"
                    + "再打重锤。需要快捷栏里有斧头，且目标在 4 格内。", ChatFormatting.GREEN);
        } else {
            chat(source, "破盾已关闭：重锤会正面打在盾牌上，不掉血也不消耗无敌帧。", ChatFormatting.YELLOW);
        }
        return 1;
    }

    private static int toggleOffhand(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        module.setAllowOffhand(!module.isAllowOffhand());
        MaceKillConfig.save(module);
        if (module.isAllowOffhand()) {
            chat(source, "副手重锤已开启：主手没有重锤时，会在攻击瞬间让服务端交换双手"
                    + "（打完立刻换回，客户端看不到）。代价是攻击那一刻松开右键，"
                    + "举盾/进食会被打断", ChatFormatting.GREEN);
        } else {
            chat(source, "副手重锤已关闭：只认主手和快捷栏 1-9 里的重锤", ChatFormatting.GRAY);
        }
        return 1;
    }

    private static int toggleCrit(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        module.setForceCrit(!module.isForceCrit());
        MaceKillConfig.save(module);
        if (module.isForceCrit()) {
            chat(source, "自动暴击已开启：疾跑时攻击前会临时停疾跑，换取 1.5 倍伤害（击退会略小）",
                    ChatFormatting.GREEN);
        } else {
            chat(source, "自动暴击已关闭：疾跑攻击不再有 1.5 倍加成", ChatFormatting.GRAY);
        }
        return 1;
    }

    private static int toggleDebug(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        Diagnostics diagnostics = module.diagnostics();
        diagnostics.setDebug(!diagnostics.isDebug());
        chat(source, "调试输出 " + (diagnostics.isDebug() ? "已开启" : "已关闭") + " · " + diagnostics.summary(),
                diagnostics.isDebug() ? ChatFormatting.YELLOW : ChatFormatting.GRAY);
        return 1;
    }

    /**
     * {@code /macekill open}: switches the module on (as it always did) and opens the NightX screen.
     *
     * <p>The enable step is kept because {@code open} has meant "turn it on" since 1.0; the screen
     * is the new part. {@code /macekill gui} opens the screen without touching the switch, and
     * {@code /macekill on} still only enables.</p>
     */
    private static int openGui(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        if (!module.isEnabled()) {
            module.setEnabled(true);
            MaceKillConfig.save(module);
        }
        MaceApi.openScreen();
        chat(source, "界面已打开 · FallHeight " + module.getFallHeight(), ChatFormatting.GREEN);
        return 1;
    }

    /** {@code /macekill gui}: opens the screen without changing the module switch. */
    private static int showGui(FabricClientCommandSource source) {
        MaceApi.openScreen();
        chat(source, "界面已打开", ChatFormatting.GRAY);
        return 1;
    }

    private static int setEnabled(FabricClientCommandSource source, boolean enabled) {
        MaceKill module = MaceKill.get();
        module.setEnabled(enabled);
        MaceKillConfig.save(module);
        if (enabled) {
            chat(source, "MaceKill 已开启 · FallHeight " + module.getFallHeight(),
                    ChatFormatting.GREEN);
        } else {
            chat(source, "MaceKill 已关闭", ChatFormatting.RED);
        }
        return 1;
    }

    private static int showSpeed(FabricClientCommandSource source) {
        chat(source, "当前 FallHeight = " + MaceKill.get().getFallHeight(), ChatFormatting.GRAY);
        return 1;
    }

    private static int setSpeed(FabricClientCommandSource source, String raw) {
        MaceKill module = MaceKill.get();
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException exception) {
            chat(source, "参数无效：需要 " + MaceKill.MIN_FALL_HEIGHT + "-" + MaceKill.MAX_FALL_HEIGHT + " 的整数",
                    ChatFormatting.RED);
            return 0;
        }

        module.setFallHeight(value);
        MaceKillConfig.save(module);
        String clamped = value != module.getFallHeight() ? "（超出范围，已截断）" : "";
        String note = "";
        if (module.getFallHeight() > FallSpoof.MAX_HEIGHT) {
            note = module.isElytraBoost()
                    ? "（需要背包或副手里有可用鞘翅，否则实际只到 " + FallSpoof.MAX_HEIGHT + " 格）"
                    : "（鞘翅加速已关闭，超过 " + FallSpoof.MAX_HEIGHT + " 格的部分无效）";
        }
        chat(source, "FallHeight 已设为 " + module.getFallHeight() + clamped + note,
                ChatFormatting.GREEN);
        return 1;
    }

    private static int waitForKey(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        ToggleKeybind keybind = module.keybind();
        chat(source, "当前快捷键：" + keybind.describe()
                + (keybind.isUnbound() ? "" : " (" + keybind.get().getName() + ")"),
                ChatFormatting.GRAY);
        keybind.beginListening();
        chat(source, "请直接按下要绑定的按键，Esc 取消（15 秒内有效）", ChatFormatting.YELLOW);
        chat(source, "也可以输入 /macekill key g、/macekill key mouse4、/macekill key none",
                ChatFormatting.DARK_GRAY);
        return 1;
    }

    private static int bindKey(FabricClientCommandSource source, String raw) {
        MaceKill module = MaceKill.get();

        if (raw.equalsIgnoreCase("reset") || raw.equalsIgnoreCase("default")) {
            module.keybind().bind(ToggleKeybind.parse(MaceKillConfig.DEFAULT_TOGGLE_KEY));
            chat(source, "快捷键已重置为 " + module.keybind().describe(), ChatFormatting.GREEN);
            return 1;
        }

        com.mojang.blaze3d.platform.InputConstants.Key key = ToggleKeybind.parse(raw);
        if (key == null) {
            chat(source, "无法识别的按键名：" + raw + "（试试 g、f6、space、mouse4 或 none）", ChatFormatting.RED);
            return 0;
        }

        module.keybind().bind(key);
        chat(source, "快捷键已绑定：" + module.keybind().describe()
                + (module.keybind().isUnbound() ? "（快捷开关已停用）" : ""), ChatFormatting.GREEN);
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestKeyNames(
            CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (String name : KEY_NAMES) {
            if (name.startsWith(remaining)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    private static void usage(FabricClientCommandSource source) {
        MaceKill module = MaceKill.get();
        chat(source, "MaceKill " + MaceKillClient.VERSION + " · " + (module.isEnabled() ? "已开启" : "已关闭")
                + " · FallHeight " + module.getFallHeight() + " · 快捷键 " + module.keybind().describe(),
                ChatFormatting.GOLD);
        chat(source, "用法：/macekill open | close | speed <" + MaceKill.MIN_FALL_HEIGHT
                + "-" + MaceKill.MAX_FALL_HEIGHT
                + "> | key [按键名] | debug | crit | offhand | shield | charge | elytra | addons"
                + " | config save|load <文件名>",
                ChatFormatting.GRAY);
    }

    private static int configUsage(FabricClientCommandSource source) {
        chat(source, "用法：/macekill config save <文件名> | load <文件名> | list"
                + "（文件位于 config/" + dev.macekill.api.ConfigManager.FOLDER_NAME
                + "，只保存/加载 MaceKill 模块；load 前自动备份当前设置）", ChatFormatting.GRAY);
        return 1;
    }

    private static int configList(FabricClientCommandSource source) {
        java.util.List<dev.macekill.api.ConfigEngine.ConfigFileInfo> files = MaceApi.configFiles();
        if (files.isEmpty()) {
            chat(source, "还没有配置文件（config/" + dev.macekill.api.ConfigManager.FOLDER_NAME + "）", ChatFormatting.GRAY);
            return 1;
        }
        chat(source, "Mace_config 配置文件（" + files.size() + " 个）：", ChatFormatting.GOLD);
        for (dev.macekill.api.ConfigEngine.ConfigFileInfo info : files) {
            chat(source, " - " + info.fileName() + " [" + info.kindLabel() + "] " + info.summary(), ChatFormatting.GRAY);
        }
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestConfigFiles(
            CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (dev.macekill.api.ConfigEngine.ConfigFileInfo info : MaceApi.configFiles()) {
            if (info.fileName().toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(info.fileName());
            }
        }
        return builder.buildFuture();
    }

    private static int configSave(FabricClientCommandSource source, String rawName) {
        try {
            chat(source, MaceApi.saveModuleConfig(MaceKillConfigModule.MODULE_ID, rawName), ChatFormatting.GREEN);
            return 1;
        } catch (RuntimeException exception) {
            chat(source, "保存失败：" + exception.getMessage(), ChatFormatting.RED);
            return 0;
        }
    }

    private static int configLoad(FabricClientCommandSource source, String rawName) {
        try {
            chat(source, MaceApi.loadModuleConfig(MaceKillConfigModule.MODULE_ID, rawName), ChatFormatting.GREEN);
            return 1;
        } catch (RuntimeException exception) {
            chat(source, "加载失败：" + exception.getMessage(), ChatFormatting.RED);
            return 0;
        }
    }

    private static void chat(FabricClientCommandSource source, String message, ChatFormatting color) {
        source.sendFeedback(Component.literal(message).withStyle(color));
    }
}
