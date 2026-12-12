package dev.macekill.api;

/**
 * Look-and-feel of the NightX screen: the accent colour, the UI scale and which side the tab
 * column sits on.
 *
 * <p>These are deliberately mutable statics owned by the API rather than by the screen: they are
 * themselves NightX settings (a colour, a double and an enum), so the screen renders from the same
 * values the settings tab edits. That is what proves the three less common widget kinds are not
 * decorative - changing them changes the next frame.</p>
 */
public final class NightXTheme {

    /** Which side the tab column is drawn on. */
    public enum TabSide {
        LEFT, RIGHT
    }

    private static final double MIN_SCALE = 0.75D;
    private static final double MAX_SCALE = 1.25D;

    private static int accent = 0xFF6C7BFF;
    private static double uiScale = 1.0D;
    private static TabSide tabSide = TabSide.LEFT;

    private NightXTheme() {
    }

    public static int accent() {
        return accent;
    }

    public static void setAccent(int value) {
        accent = value;
    }

    public static double uiScale() {
        return uiScale;
    }

    public static void setUiScale(double value) {
        uiScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, value));
    }

    public static TabSide tabSide() {
        return tabSide;
    }

    public static void setTabSide(TabSide value) {
        tabSide = value == null ? TabSide.LEFT : value;
    }
}
