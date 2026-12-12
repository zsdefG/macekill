package dev.macekill;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Tiny JSON config, stored at {@code config/macekill.json}.
 */
public final class MaceKillConfig {

    /** Translation key of the default hotkey, G. */
    public static final String DEFAULT_TOGGLE_KEY = "key.keyboard.g";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("macekill.json");

    private MaceKillConfig() {
    }

    public static void load(MaceKill module) {
        if (!Files.exists(PATH)) {
            save(module);
            return;
        }

        try (Reader reader = Files.newBufferedReader(PATH, StandardCharsets.UTF_8)) {
            Data data = GSON.fromJson(reader, Data.class);
            if (data == null) {
                return;
            }
            module.setEnabled(data.enabled);
            module.setFallHeight(data.fallHeight);
            module.setForceCrit(data.forceCrit == null || data.forceCrit);
            module.setAllowOffhand(data.allowOffhand == null || data.allowOffhand);
            module.setShieldBreak(data.shieldBreak == null || data.shieldBreak);
            module.setCharge(data.charge == null || data.charge);
            module.setElytraBoost(data.elytraBoost == null || data.elytraBoost);
            module.keybind().set(resolveKey(data.toggleKey));
        } catch (Exception exception) {
            System.err.println("[MaceKill] failed to read config, using defaults: " + exception);
        }
    }

    public static void save(MaceKill module) {
        Data data = new Data();
        data.enabled = module.isEnabled();
        data.fallHeight = module.getFallHeight();
        data.forceCrit = module.isForceCrit();
        data.allowOffhand = module.isAllowOffhand();
        data.shieldBreak = module.isShieldBreak();
        data.charge = module.isCharge();
        data.elytraBoost = module.isElytraBoost();
        data.toggleKey = module.keybind().get().getName();

        try {
            Files.createDirectories(PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(PATH, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            System.err.println("[MaceKill] failed to write config: " + exception);
        }
    }

    private static InputConstants.Key resolveKey(String raw) {
        InputConstants.Key parsed = raw == null ? null : ToggleKeybind.parse(raw);
        if (parsed != null) {
            return parsed;
        }

        // Numeric forms: "71" from configs written by 1.1.0 and earlier, or "key.keyboard.348" for
        // keys GLFW has no name for (those are not in InputConstants' name lookup table).
        String trimmed = raw == null ? "" : raw.trim();
        String numeric = trimmed.substring(trimmed.lastIndexOf('.') + 1);
        try {
            InputConstants.Type type = trimmed.startsWith("key.mouse")
                    ? InputConstants.Type.MOUSE
                    : InputConstants.Type.KEYSYM;
            return type.getOrCreate(Integer.parseInt(numeric));
        } catch (NumberFormatException ignored) {
            // fall through
        }

        System.err.println("[MaceKill] unknown key in config: " + raw + ", using the default instead");
        return InputConstants.getKey(DEFAULT_TOGGLE_KEY);
    }

    private static final class Data {
        boolean enabled = false;
        int fallHeight = MaceKill.DEFAULT_FALL_HEIGHT;
        Boolean forceCrit;
        Boolean allowOffhand;
        Boolean shieldBreak;
        /** 缺省为开：老配置文件里没有这个键时也进蓄力模式。 */
        Boolean charge;
        /** 缺省为开：老配置文件里没有这个键时，高度超过 19 也会去穿鞘翅。 */
        Boolean elytraBoost;
        String toggleKey = DEFAULT_TOGGLE_KEY;
    }
}
