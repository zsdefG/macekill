package dev.macekill;

import com.mojang.blaze3d.platform.InputConstants;
import dev.macekill.api.MaceApi;
import dev.macekill.api.NightXTab;
import dev.macekill.api.NightXTheme;
import dev.macekill.api.Setting;
import dev.macekill.api.SettingGroup;
import net.minecraft.network.chat.Component;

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
                .add(Setting.bool("enabled", "启用模组", module::isEnabled, module::setEnabled))
                .add(Setting.integer("fallHeight", "模拟下落高度", MaceKill.MIN_FALL_HEIGHT,
                        MaceKill.MAX_FALL_HEIGHT, module::getFallHeight, module::setFallHeight))
                .add(Setting.key("toggleKey", "开关热键", () -> module.keybind().get(),
                        key -> module.keybind().set(key)));

        SettingGroup combat = new SettingGroup("combat", "战斗")
                .add(Setting.bool("forceCrit", "强制暴击（停疾跑）", module::isForceCrit, module::setForceCrit))
                .add(Setting.bool("allowOffhand", "允许副手重锤", module::isAllowOffhand, module::setAllowOffhand))
                .add(Setting.bool("shieldBreak", "先破盾再重锤", module::isShieldBreak, module::setShieldBreak))
                .add(Setting.bool("charge", "满蓄力才出手", module::isCharge, module::setCharge));

        SettingGroup movement = new SettingGroup("movement", "移动")
                .add(Setting.bool("elytraBoost", "鞘翅借移动预算", module::isElytraBoost, module::setElytraBoost));

        SettingGroup diagnostics = new SettingGroup("diagnostics", "诊断")
                .add(Setting.bool("debug", "调试输出", () -> module.diagnostics().isDebug(),
                        value -> module.diagnostics().setDebug(value)));

        SettingGroup theme = new SettingGroup("nightx", "界面")
                .add(Setting.color("accent", "强调色", NightXTheme::accent, NightXTheme::setAccent))
                .add(Setting.decimal("uiScale", "界面缩放", 0.75D, 1.25D, 0.05D,
                        NightXTheme::uiScale, NightXTheme::setUiScale))
                .add(Setting.choice("tabSide", "标签栏位置", NightXTheme.TabSide.values(),
                        NightXTheme::tabSide, NightXTheme::setTabSide))
                .add(Setting.key("guiKey", "界面热键",
                        () -> MaceKillClient.guiBinding,
                        key -> {
                            MaceKillClient.guiBinding = key;
                            MaceKillClient.GUI_KEY.setKey(key);
                        }));

        NightXSettings tab = new NightXSettings(List.of(moduleGroup, combat, movement, diagnostics, theme));
        MaceApi.registerTab(tab);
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
