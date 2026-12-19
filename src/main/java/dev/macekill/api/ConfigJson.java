package dev.macekill.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Shared JSON shape for one module's NightX settings.
 *
 * <p>A module config stores {@code settings} as the same tab → group → setting tree the live
 * NightX store uses, so a saved file reads like the screen. Modules that own state outside the
 * NightX settings table (MaceTarget's per-entity-type selection) add their own keys next to
 * {@code settings}. Action buttons have no persisted value and are skipped.</p>
 */
public final class ConfigJson {

    private ConfigJson() {
    }

    /** Serialises every persisted group/setting of {@code tab} into a plain JSON object. */
    public static JsonObject exportTab(NightXTab tab) {
        JsonObject root = new JsonObject();
        for (SettingGroup group : tab.groups()) {
            JsonObject groupJson = new JsonObject();
            for (Setting<?> setting : group.settings()) {
                if (setting.kind() == Setting.Kind.ACTION) {
                    continue;
                }
                try {
                    groupJson.add(setting.id(), setting.toJson());
                } catch (RuntimeException ignored) {
                    // A setting whose getter is unavailable right now is simply omitted.
                }
            }
            root.add(group.id(), groupJson);
        }
        return root;
    }

    /** Applies a bare tab tree ({@code {group: {setting: value}}}) and returns persisted rows touched. */
    public static int applyTab(NightXTab tab, JsonElement settingsJson) {
        if (settingsJson == null || !settingsJson.isJsonObject()) {
            throw new IllegalArgumentException("配置缺少 settings 对象");
        }
        JsonObject root = settingsJson.getAsJsonObject();
        int applied = 0;
        for (SettingGroup group : tab.groups()) {
            JsonElement groupElement = root.get(group.id());
            if (groupElement == null || !groupElement.isJsonObject()) {
                continue;
            }
            JsonObject groupJson = groupElement.getAsJsonObject();
            for (Setting<?> setting : group.settings()) {
                if (setting.kind() == Setting.Kind.ACTION) {
                    continue;
                }
                JsonElement value = groupJson.get(setting.id());
                if (value == null) {
                    continue;
                }
                try {
                    setting.fromJson(value);
                    applied++;
                } catch (RuntimeException ignored) {
                    // One malformed value must not abort the rest of the module's settings.
                }
            }
        }
        return applied;
    }

    /** Wraps {@code tab} as {@code {"settings": {...}}} for a module config content object. */
    public static JsonObject tabContent(NightXTab tab) {
        JsonObject content = new JsonObject();
        content.add("settings", exportTab(tab));
        return content;
    }

    /** Checks that a tab module's content has a {@code settings} object. */
    public static void validateTabContent(JsonObject content) {
        if (content == null || !content.has("settings") || !content.get("settings").isJsonObject()) {
            throw new IllegalArgumentException("配置缺少 settings 对象");
        }
    }

    /** Applies a module config content object that contains a {@code settings} tree. */
    public static int applyTabContent(NightXTab tab, JsonObject content) {
        validateTabContent(content);
        return applyTab(tab, content.get("settings"));
    }
}
