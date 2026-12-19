package dev.macekill;

import com.mojang.blaze3d.platform.InputConstants;
import dev.macekill.api.MaceApi;
import dev.macekill.api.NightXTab;
import dev.macekill.api.NightXTheme;
import dev.macekill.api.Setting;
import dev.macekill.api.SettingGroup;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * MaceKill's own NightX tab.
 *
 * <p>Every row is a live view of a real module field (see {@link Setting}); the only state this
 * class owns is NightX's own look-and-feel (accent colour, UI scale, tab side), which lives in
 * {@link NightXTheme} so the screen itself can read it.</p>
 *
 * <p>Persistence is two-tier on purpose: the NightX store at
 * {@code config/macekill/nightx.json} holds the full tab layout, and the legacy flat
 * {@code config/macekill.json} is still written on every save, so a build that predates NightX
 * keeps reading the same module settings. Loading reads the NightX store; when it is missing the
 * legacy file has already populated the module, so the first NightX save just mirrors it.</p>
 *
 * <p>The legacy file is read before this tab is built, so the captured default of each row would
 * be the loaded value rather than the shipped one; every row therefore states its default
 * explicitly with {@link Setting#defaultOf(Object)} (used by the screen's "重置本页" button).</p>
 */
public final class NightXSettings implements NightXTab {

    public static final String TAB_ID = "macekill";

    private final List<SettingGroup> groups;

    private NightXSettings(List<SettingGroup> groups) {
        this.groups = groups;
    }

    /** Builds and registers the tab, then loads the saved values over the defaults. */
    public static void install() {
        MaceKill module = MaceKill.get();

        SettingGroup moduleGroup = new SettingGroup("module", "模块")
                .add(Setting.bool("enabled", "启用模组", module::isEnabled, module::setEnabled)
                        .defaultOf(false)
                        .description("总闸：关闭后攻击前不伪造下落，也不做任何服务端侧准备"))
                .add(Setting.integer("fallHeight", "模拟下落高度", MaceKill.MIN_FALL_HEIGHT,
                        MaceKill.MAX_FALL_HEIGHT, module::getFallHeight, module::setFallHeight)
                        .defaultOf(MaceKill.DEFAULT_FALL_HEIGHT)
                        .description("伪造掉落的格数。19 格以内不需要鞘翅；超过 19 需配合下方鞘翅加速"))
                .add(Setting.key("toggleKey", "开关热键", () -> module.keybind().get(),
                        key -> module.keybind().set(key))
                        .defaultOf(InputConstants.getKey(MaceKillConfig.DEFAULT_TOGGLE_KEY))
                        .description("游戏内切换模组开关的按键，可在界面里直接按键改绑"));

        SettingGroup combat = new SettingGroup("combat", "战斗")
                .add(Setting.bool("forceCrit", "强制暴击（停疾跑）", module::isForceCrit, module::setForceCrit)
                        .defaultOf(true)
                        .description("出手瞬间告诉服务端停疾跑，吃到 1.5 倍暴击；客户端移动不受影响"))
                .add(Setting.bool("allowOffhand", "允许副手重锤", module::isAllowOffhand, module::setAllowOffhand)
                        .defaultOf(true)
                        .description("主手没重锤时临时交换副手重锤完成这一击"))
                .add(Setting.bool("shieldBreak", "先破盾再重锤", module::isShieldBreak, module::setShieldBreak)
                        .defaultOf(true)
                        .description("目标举盾时先切斧头砍一包使其盾牌进入 5 秒禁用，再换回重锤"))
                .add(Setting.bool("charge", "攻击蓄满才出手（暴击闸门）", module::isCharge, module::setCharge)
                        .defaultOf(true)
                        .description("自动连击时把未蓄满的攻击扣在客户端，等攻击槽 ≥95% 再放行，保证每击暴击；关闭后出手更频繁但不保证暴击"));

        SettingGroup movement = new SettingGroup("movement", "移动")
                .add(Setting.bool("elytraBoost", "鞘翅借移动预算", module::isElytraBoost, module::setElytraBoost)
                        .defaultOf(true)
                        .description("高度 >19 时临时把鞘翅点进胸槽，借助滑翔 300 倍预算爬到 34 格；结束后自动换回胸甲"));

        SettingGroup diagnostics = new SettingGroup("diagnostics", "诊断")
                .add(Setting.bool("debug", "调试输出", () -> module.diagnostics().isDebug(),
                        value -> module.diagnostics().setDebug(value))
                        .defaultOf(false)
                        .description("在聊天栏输出每次发包、跳过原因与拉回统计；排查问题时可临时打开"));

        SettingGroup theme = new SettingGroup("nightx", "界面")
                .add(Setting.color("accent", "强调色", NightXTheme::accent, NightXTheme::setAccent)
                        .defaultOf(0xFF6C7BFF)
                        .description("界面高亮色，点击循环切换预设色板"))
                .add(Setting.decimal("uiScale", "界面缩放", 0.75D, 1.25D, 0.05D,
                        NightXTheme::uiScale, NightXTheme::setUiScale)
                        .defaultOf(1.0D)
                        .description("整个 NightX 面板的缩放比例"))
                .add(Setting.choice("tabSide", "标签栏位置", NightXTheme.TabSide.values(),
                        NightXTheme::tabSide, NightXTheme::setTabSide)
                        .defaultOf(NightXTheme.TabSide.LEFT)
                        .description("标签列放在面板左侧还是右侧"))
                .add(Setting.key("guiKey", "界面热键",
                        () -> MaceKillClient.guiBinding,
                        key -> {
                            MaceKillClient.guiBinding = key;
                            MaceKillClient.GUI_KEY.setKey(key);
                        })
                        .defaultOf(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F12))
                        .description("打开本界面的按键，默认 F12；同样出现在原版按键设置里"));

        NightXSettings tab = new NightXSettings(List.of(moduleGroup, combat, movement, diagnostics, theme));
        MaceApi.registerTab(tab);
        MaceApi.registerConfigModule(new MaceKillConfigModule(tab));
        MaceApi.onSave(NightXSettings::saveLegacy);
        MaceApi.loadAll();
    }

    /** Keeps the pre-2.0 flat config in sync; run by {@link MaceApi#saveAll()} on screen close. */
    private static void saveLegacy() {
        MaceKillConfig.save(MaceKill.get());
    }

    @Override
    public String id() {
        return TAB_ID;
    }

    @Override
    public String title() {
        return "MaceKill";
    }

    @Override
    public List<SettingGroup> groups() {
        return groups;
    }
}
