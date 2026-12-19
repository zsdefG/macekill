package dev.macekill.api;

import java.util.List;
import java.util.Map;

/** Small helper: attaches one-line tooltips to settings by id after the groups are built. */
public final class NightXDescriptions {

    private NightXDescriptions() {
    }

    /** Every id present in {@code byId} gets its description; unknown ids are ignored. */
    public static void apply(List<SettingGroup> groups, Map<String, String> byId) {
        for (SettingGroup group : groups) {
            for (Setting<?> setting : group.settings()) {
                String text = byId.get(setting.id());
                if (text != null) {
                    setting.description(text);
                }
            }
        }
    }
}
