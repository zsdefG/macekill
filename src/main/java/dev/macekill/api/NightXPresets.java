package dev.macekill.api;

import java.util.List;
import java.util.Map;

/**
 * Built-in option presets for the shared NightX screen.
 *
 * <p>Each preset is a sparse map of {@code tabId -> settingId -> text value}; only the rows named
 * are changed, everything else stays as the player configured it. Values are applied through
 * {@link Setting#applyText(String)} so the same clamping and enum matching as typed input is used.
 */
public final class NightXPresets {

    /** One named preset. */
    public record Preset(String id, String label, String hint,
                         Map<String, Map<String, String>> values) {
    }

    private NightXPresets() {
    }

    public static final List<Preset> ALL = List.of(
            new Preset("pvp", "原版PvP", "关闭鞘翅预算借用，保留 19 格标准阶梯与蓄力暴击闸门",
                    Map.of(
                            "macekill", Map.of(
                                    "enabled", "true",
                                    "fallHeight", "19",
                                    "elytraBoost", "false",
                                    "forceCrit", "true",
                                    "charge", "true",
                                    "shieldBreak", "true"),
                            "maceaura", Map.of(
                                    "enabled", "true",
                                    "mode", "MAX_DPS",
                                    "auto-charge", "true",
                                    "melee", "true"),
                            "macetarget", Map.of("enabled", "true"))),
            new Preset("high-pressure", "高压防空", "低高度、关鞘翅、保守升空，降低被服务端纠偏的概率",
                    Map.of(
                            "macekill", Map.of(
                                    "enabled", "true",
                                    "fallHeight", "12",
                                    "elytraBoost", "false",
                                    "charge", "true",
                                    "debug", "false"),
                            "maceaura", Map.of(
                                    "enabled", "true",
                                    "mode", "CHARGED",
                                    "charge-enabled", "true",
                                    "auto-charge", "true",
                                    "auto-charge-max", "20",
                                    "melee", "true"))),
            new Preset("by-hand", "BY_HAND", "关闭自动挥击与升空，只在手动攻击时由 MaceKill 结算",
                    Map.of(
                            "macekill", Map.of(
                                    "enabled", "true",
                                    "fallHeight", "19",
                                    "charge", "true",
                                    "elytraBoost", "false"),
                            "maceaura", Map.of(
                                    "enabled", "true",
                                    "mode", "BY_HAND"))));
}
