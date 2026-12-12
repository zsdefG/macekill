package dev.macekill.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A titled block of settings; the NightX screen draws one header row per group followed by its
 * setting rows.
 */
public final class SettingGroup {

    private final String id;
    private final String title;
    private final List<Setting<?>> settings = new ArrayList<>();

    public SettingGroup(String id, String title) {
        this.id = id;
        this.title = title;
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    /** Adds and returns this group, so a tab can be built as one chained expression. */
    public SettingGroup add(Setting<?> setting) {
        settings.add(setting);
        return this;
    }

    public List<Setting<?>> settings() {
        return Collections.unmodifiableList(settings);
    }

    /** Finds a setting by id, or {@code null}. */
    public Setting<?> find(String settingId) {
        for (Setting<?> setting : settings) {
            if (setting.id().equals(settingId)) {
                return setting;
            }
        }
        return null;
    }
}
