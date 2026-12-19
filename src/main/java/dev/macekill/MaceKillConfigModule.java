package dev.macekill;

import com.google.gson.JsonObject;
import dev.macekill.api.ConfigJson;
import dev.macekill.api.ConfigModule;
import dev.macekill.api.NightXTab;

/**
 * MaceKill's own module config: the full MaceKill NightX tab (module, combat, movement,
 * diagnostics and NightX theme rows). Codec lives here; file storage and format live in the
 * host's {@link ConfigManager}.
 */
final class MaceKillConfigModule implements ConfigModule {

    static final String MODULE_ID = "macekill";

    private final NightXTab tab;

    MaceKillConfigModule(NightXTab tab) {
        this.tab = tab;
    }

    @Override
    public String id() {
        return MODULE_ID;
    }

    @Override
    public String displayName() {
        return "MaceKill";
    }

    @Override
    public void validateContent(JsonObject content) {
        ConfigJson.validateTabContent(content);
    }

    @Override
    public JsonObject exportContent() {
        return ConfigJson.tabContent(tab);
    }

    @Override
    public int importContent(JsonObject content) {
        return ConfigJson.applyTabContent(tab, content);
    }
}
