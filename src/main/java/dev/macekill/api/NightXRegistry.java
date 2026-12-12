package dev.macekill.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The single registry behind {@link MaceApi}: tabs, their settings and the two services.
 *
 * <p>Persistence lives here as well, at {@code config/macekill/nightx.json}. The layout mirrors the
 * GUI - tab id, then group id, then setting id - so a diff of the file reads like the screen. The
 * legacy flat {@code config/macekill.json} is <em>not</em> replaced: it stays the MaceKill module's
 * own file and is still written on every save, which is what keeps older builds and external tools
 * working.</p>
 */
final class NightXRegistry {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final List<NightXTab> tabs = new ArrayList<>();
    private final EventBus events = new EventBus();
    private final HudService hud = new HudService();
    private final CommandService commands = new CommandService();

    EventBus events() {
        return events;
    }

    HudService hud() {
        return hud;
    }

    CommandService commands() {
        return commands;
    }

    /** Adds a tab, replacing any tab with the same id (a reload must not duplicate buttons). */
    synchronized void registerTab(NightXTab tab) {
        tabs.removeIf(existing -> existing.id().equals(tab.id()));
        tabs.add(tab);
    }

    synchronized List<NightXTab> tabs() {
        return Collections.unmodifiableList(new ArrayList<>(tabs));
    }

    static Path settingsPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("macekill").resolve("nightx.json");
    }

    /** Writes every registered setting. Failures are logged, never propagated into the GUI. */
    synchronized void saveAll() {
        JsonObject root = new JsonObject();
        for (NightXTab tab : tabs) {
            JsonObject tabJson = new JsonObject();
            for (SettingGroup group : tab.groups()) {
                JsonObject groupJson = new JsonObject();
                for (Setting<?> setting : group.settings()) {
                    groupJson.add(setting.id(), setting.toJson());
                }
                tabJson.add(group.id(), groupJson);
            }
            root.add(tab.id(), tabJson);
        }

        Path path = settingsPath();
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                GSON.toJson(root, writer);
            }
        } catch (IOException exception) {
            System.err.println("[NightX] failed to write settings: " + exception);
        }
    }

    /** Reads the file back; a missing, unreadable or partial file leaves defaults in place. */
    synchronized void loadAll() {
        Path path = settingsPath();
        if (!Files.exists(path)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject root = parsed.getAsJsonObject();
            for (NightXTab tab : tabs) {
                JsonElement tabJson = root.get(tab.id());
                if (tabJson == null || !tabJson.isJsonObject()) {
                    continue;
                }
                for (SettingGroup group : tab.groups()) {
                    JsonElement groupJson = tabJson.getAsJsonObject().get(group.id());
                    if (groupJson == null || !groupJson.isJsonObject()) {
                        continue;
                    }
                    for (Setting<?> setting : group.settings()) {
                        JsonElement value = groupJson.getAsJsonObject().get(setting.id());
                        if (value != null) {
                            setting.fromJson(value);
                        }
                    }
                }
            }
        } catch (Exception exception) {
            System.err.println("[NightX] failed to read settings, keeping current values: " + exception);
        }
    }
}
