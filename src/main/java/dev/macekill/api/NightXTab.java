package dev.macekill.api;

import java.util.List;

/**
 * One left-hand tab of the NightX screen, supplied by whoever owns those settings.
 *
 * <p>MaceKill registers its own tab at startup; another mod registers one more tab through
 * {@link MaceApi#registerTab(NightXTab)} and immediately appears next to it. When nothing else is
 * installed the list contains the MaceKill tab alone, which is the normal single-mod case.</p>
 */
public interface NightXTab {

    /** Stable id, unique across installed mods; used as the JSON section name. */
    String id();

    /** Text drawn on the tab button. */
    String title();

    /** Groups shown in the right-hand pane, top to bottom. */
    List<SettingGroup> groups();

    /**
     * True for tabs contributed by a MaceKill add-on (MaceAura, Target, ...). The screen marks those
     * tabs as plugins so an add-on is never presented as a peer of MaceKill itself.
     */
    default boolean addon() {
        return false;
    }
}
