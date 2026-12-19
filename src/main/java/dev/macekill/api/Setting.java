package dev.macekill.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One editable value of the shared NightX settings system.
 *
 * <p>A setting is a <em>live view</em>: it never copies the value out of the module that owns it.
 * The {@code getter}/{@code setter} pair is bound at construction time to the real field (or to the
 * little wrapper that also persists it), so the GUI edits the running module instead of a shadow
 * copy that has to be pushed back before closing. That is what makes "closing the screen persists
 * the settings" true without a separate commit step.</p>
 *
 * <p>Six kinds are supported, matching the widgets the NightX screen draws: {@link Bool} (toggle),
 * {@link Int} and {@link Decimal} (step buttons), {@link Choice} (cycle an enum), {@link Color}
 * (cycle a palette) and {@link Key} (rebind by pressing the key inside the GUI). Subclasses are
 * final and only constructible through the static factories, so a consumer never has to touch the
 * getter/setter plumbing directly.</p>
 *
 * @param <T> the value type this setting exposes
 */
public abstract class Setting<T> {

    /** The widget kind the NightX screen uses to draw and edit this setting. */
    public enum Kind {
        BOOL, INT, DOUBLE, CHOICE, COLOR, KEY, ACTION
    }

    /** Palette the {@link Color} kind cycles through; first entry is the NightX accent. */
    private static final int[] PALETTE = {
            0xFF6C7BFF, 0xFF62D2A2, 0xFFF0C05A, 0xFFE06C9F, 0xFF7FD1E8, 0xFFB48CF2, 0xFFE8663F, 0xFFB9C2D0};

    private final String id;
    private final String label;
    private final Kind kind;
    private final Supplier<T> getter;
    private final Consumer<T> setter;
    private String description = "";
    private T initialValue;

    protected Setting(String id, String label, Kind kind, Supplier<T> getter, Consumer<T> setter) {
        this.id = id;
        this.label = label;
        this.kind = kind;
        this.getter = getter;
        this.setter = setter;
        // Captured while the owning settings object still holds its field initialisers, i.e. the
        // shipped default; NightX loadAll() runs afterwards. Host rows whose module fields were
        // already filled from the legacy file override this with defaultOf(...).
        this.initialValue = getter.get();
    }

    /** Optional one-line explanation shown while the row is hovered. */
    public final Setting<T> description(String text) {
        this.description = text == null ? "" : text;
        return this;
    }

    public final String description() {
        return description;
    }

    /** Overrides the value {@link #reset()} restores; used where load order hides the default. */
    public final Setting<T> defaultOf(T value) {
        this.initialValue = value;
        return this;
    }

    /** Restores the default this row was created with (or given via {@link #defaultOf}). */
    public void reset() {
        if (kind != Kind.ACTION) {
            set(initialValue);
        }
    }

    /** Applies a preset value written as text; {@code false} when the text is not valid here. */
    public abstract boolean applyText(String raw);

    /** Stable machine name, unique inside its group. Used as the JSON key. */
    public final String id() {
        return id;
    }

    /** Human readable row label. */
    public final String label() {
        return label;
    }

    public final Kind kind() {
        return kind;
    }

    public final T get() {
        return getter.get();
    }

    public final void set(T value) {
        setter.accept(value);
    }

    /** What the value column shows. */
    public abstract String displayValue();

    /** Serialises the current value; used by the NightX JSON store. */
    public abstract JsonElement toJson();

    /**
     * Applies a value read back from disk. Implementations must be defensive: a corrupt or foreign
     * value leaves the current setting untouched and never throws.
     */
    public abstract void fromJson(JsonElement json);

    /** Left click / Enter on the value cell. */
    public void activate() {
    }

    /** Shift-left click, or the right-arrow key, on the value cell. */
    public void increment() {
    }

    /** Right click, or the left-arrow key, on the value cell. */
    public void decrement() {
    }

    /**
     * Feeds a captured key press into this setting. Only {@link Key} consumes it; every other kind
     * ignores it, so the screen can stay kind-agnostic while capturing.
     *
     * @return {@code true} when the setting consumed the press
     */
    public boolean captureKey(int keyCode, int scanCode) {
        return false;
    }

    // ---------------------------------------------------------------- factories

    public static Bool bool(String id, String label, Supplier<Boolean> getter, Consumer<Boolean> setter) {
        return new Bool(id, label, getter, setter);
    }

    public static Int integer(String id, String label, int min, int max,
                               Supplier<Integer> getter, Consumer<Integer> setter) {
        return new Int(id, label, min, max, getter, setter);
    }

    public static Decimal decimal(String id, String label, double min, double max, double step,
                                  Supplier<Double> getter, Consumer<Double> setter) {
        return new Decimal(id, label, min, max, step, getter, setter);
    }

    public static <E extends Enum<E>> Choice<E> choice(String id, String label, E[] values,
                                                       Supplier<E> getter, Consumer<E> setter) {
        return new Choice<>(id, label, values, getter, setter);
    }

    public static Color color(String id, String label, Supplier<Integer> getter, Consumer<Integer> setter) {
        return new Color(id, label, getter, setter);
    }

    /** A row that just runs something when clicked (opens a sub-screen, for example). */
    public static Action action(String id, String label, Supplier<String> display, Runnable action) {
        return new Action(id, label, display, action);
    }

    public static Key key(String id, String label,
                          Supplier<InputConstants.Key> getter, Consumer<InputConstants.Key> setter) {
        return new Key(id, label, getter, setter);
    }

    // ---------------------------------------------------------------- kinds

    /** Click-to-run row: carries no value, so it is never persisted. */
    public static final class Action extends Setting<Void> {

        private final Supplier<String> display;
        private final Runnable action;

        private Action(String id, String label, Supplier<String> display, Runnable action) {
            super(id, label, Kind.ACTION, () -> null, value -> { });
            this.display = display;
            this.action = action;
        }

        @Override
        public String displayValue() {
            return display == null ? "打开" : display.get();
        }

        @Override
        public void activate() {
            action.run();
        }

        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(true);
        }

        @Override
        public void fromJson(JsonElement json) {
        }

        @Override
        public boolean applyText(String raw) {
            return false;
        }
    }

    /** On/off switch. */
    public static final class Bool extends Setting<Boolean> {

        private Bool(String id, String label, Supplier<Boolean> getter, Consumer<Boolean> setter) {
            super(id, label, Kind.BOOL, getter, setter);
        }

        @Override
        public String displayValue() {
            return Boolean.TRUE.equals(get()) ? "开" : "关";
        }

        @Override
        public void activate() {
            set(!Boolean.TRUE.equals(get()));
        }

        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(Boolean.TRUE.equals(get()));
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json != null && json.isJsonPrimitive() && json.getAsJsonPrimitive().isBoolean()) {
                set(json.getAsBoolean());
            }
        }

        @Override
        public boolean applyText(String raw) {
            String text = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (text.equals("true") || text.equals("1") || text.equals("on") || text.equals("开")) {
                set(true);
                return true;
            }
            if (text.equals("false") || text.equals("0") || text.equals("off") || text.equals("关")) {
                set(false);
                return true;
            }
            return false;
        }
    }

    /** Bounded integer with step buttons. */
    public static final class Int extends Setting<Integer> {

        private final int min;
        private final int max;

        private Int(String id, String label, int min, int max,
                    Supplier<Integer> getter, Consumer<Integer> setter) {
            super(id, label, Kind.INT, getter, setter);
            this.min = min;
            this.max = max;
        }

        public int min() {
            return min;
        }

        public int max() {
            return max;
        }

        /** 0..1 position inside the range, used to draw the slider-style bar. */
        public float fraction() {
            int value = get() == null ? min : get();
            return max == min ? 0F : (float) (value - min) / (float) (max - min);
        }

        public int step() {
            return 1;
        }

        /** Applies a 0..1 slider position. */
        public void setFraction(float value) {
            float clamped = Math.max(0F, Math.min(1F, value));
            set(min + Math.round((max - min) * clamped));
        }

        /** Applies a typed value; {@code false} when the text is not a number. */
        public boolean setFromText(String text) {
            try {
                set(Math.max(min, Math.min(max, Integer.parseInt(text.trim()))));
                return true;
            } catch (NumberFormatException notANumber) {
                return false;
            }
        }

        @Override
        public boolean applyText(String raw) {
            return setFromText(raw);
        }

        @Override
        public String displayValue() {
            return String.valueOf(get());
        }

        @Override
        public void increment() {
            set(Math.min(max, (get() == null ? min : get()) + 1));
        }

        @Override
        public void decrement() {
            set(Math.max(min, (get() == null ? min : get()) - 1));
        }

        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(get() == null ? min : get());
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json != null && json.isJsonPrimitive() && json.getAsJsonPrimitive().isNumber()) {
                set(Math.max(min, Math.min(max, json.getAsInt())));
            }
        }
    }

    /** Bounded floating point value. */
    public static final class Decimal extends Setting<Double> {

        private final double min;
        private final double max;
        private final double step;

        private Decimal(String id, String label, double min, double max, double step,
                        Supplier<Double> getter, Consumer<Double> setter) {
            super(id, label, Kind.DOUBLE, getter, setter);
            this.min = min;
            this.max = max;
            this.step = step;
        }

        public double min() {
            return min;
        }

        public double max() {
            return max;
        }

        public double step() {
            return step;
        }

        /** 0..1 position inside the range, used to draw the slider-style bar. */
        public float fraction() {
            double value = get() == null ? min : get();
            return max == min ? 0F : (float) ((value - min) / (max - min));
        }

        /** Applies a 0..1 slider position, snapped to the step. */
        public void setFraction(float value) {
            float clamped = Math.max(0F, Math.min(1F, value));
            double raw = min + (max - min) * clamped;
            double snapped = Math.round(raw / step) * step;
            set(Math.max(min, Math.min(max, snapped)));
        }

        /** Applies a typed value; {@code false} when the text is not a number. */
        public boolean setFromText(String text) {
            try {
                double parsed = Double.parseDouble(text.trim());
                set(Math.max(min, Math.min(max, parsed)));
                return true;
            } catch (NumberFormatException notANumber) {
                return false;
            }
        }

        @Override
        public boolean applyText(String raw) {
            return setFromText(raw);
        }

        @Override
        public String displayValue() {
            return String.format(Locale.ROOT, "%.2f", get() == null ? min : get());
        }

        @Override
        public void increment() {
            set(Math.min(max, (get() == null ? min : get()) + step));
        }

        @Override
        public void decrement() {
            set(Math.max(min, (get() == null ? min : get()) - step));
        }

        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(get() == null ? min : get());
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json != null && json.isJsonPrimitive() && json.getAsJsonPrimitive().isNumber()) {
                set(Math.max(min, Math.min(max, json.getAsDouble())));
            }
        }
    }

    /** Enum value; clicking cycles forward. */
    public static final class Choice<E extends Enum<E>> extends Setting<E> {

        private final E[] values;

        private Choice(String id, String label, E[] values, Supplier<E> getter, Consumer<E> setter) {
            super(id, label, Kind.CHOICE, getter, setter);
            this.values = values.clone();
        }

        public E[] values() {
            return values.clone();
        }

        @Override
        public String displayValue() {
            E value = get();
            return value == null ? "-" : value.name().toLowerCase(Locale.ROOT);
        }

        @Override
        public void activate() {
            increment();
        }

        @Override
        public void increment() {
            E value = get();
            int next = value == null ? 0 : (value.ordinal() + 1) % values.length;
            set(values[next]);
        }

        @Override
        public void decrement() {
            E value = get();
            int next = value == null ? 0 : (value.ordinal() - 1 + values.length) % values.length;
            set(values[next]);
        }

        @Override
        public JsonElement toJson() {
            E value = get();
            return new JsonPrimitive(value == null ? "" : value.name());
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json == null || !json.isJsonPrimitive()) {
                return;
            }
            String name = json.getAsString();
            for (E candidate : values) {
                if (candidate.name().equalsIgnoreCase(name)) {
                    set(candidate);
                    return;
                }
            }
        }

        @Override
        public boolean applyText(String raw) {
            String name = raw == null ? "" : raw.trim();
            for (E candidate : values) {
                if (candidate.name().equalsIgnoreCase(name)) {
                    set(candidate);
                    return true;
                }
            }
            return false;
        }
    }

    /** Packed ARGB colour; clicking cycles the NightX palette (no per-channel editing yet). */
    public static final class Color extends Setting<Integer> {

        private Color(String id, String label, Supplier<Integer> getter, Consumer<Integer> setter) {
            super(id, label, Kind.COLOR, getter, setter);
        }

        @Override
        public String displayValue() {
            int value = get() == null ? PALETTE[0] : get();
            return String.format(Locale.ROOT, "#%06X", value & 0xFFFFFF);
        }

        @Override
        public void activate() {
            increment();
        }

        @Override
        public void increment() {
            int value = get() == null ? PALETTE[0] : get();
            int index = 0;
            for (int i = 0; i < PALETTE.length; i++) {
                if (PALETTE[i] == value) {
                    index = i;
                    break;
                }
            }
            set(PALETTE[(index + 1) % PALETTE.length]);
        }

        @Override
        public void decrement() {
            int value = get() == null ? PALETTE[0] : get();
            int index = 0;
            for (int i = 0; i < PALETTE.length; i++) {
                if (PALETTE[i] == value) {
                    index = i;
                    break;
                }
            }
            set(PALETTE[(index - 1 + PALETTE.length) % PALETTE.length]);
        }

        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(displayValue());
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json == null || !json.isJsonPrimitive()) {
                return;
            }
            String raw = json.getAsString().trim();
            try {
                set(0xFF000000 | Integer.parseInt(raw.startsWith("#") ? raw.substring(1) : raw, 16));
            } catch (NumberFormatException ignored) {
                // keep the current colour
            }
        }

        @Override
        public boolean applyText(String raw) {
            String text = raw == null ? "" : raw.trim();
            if (text.startsWith("#")) {
                text = text.substring(1);
            }
            try {
                set(0xFF000000 | Integer.parseInt(text, 16));
                return true;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
    }

    /** Keyboard/mouse binding; the NightX screen captures the next press while this row is armed. */
    public static final class Key extends Setting<InputConstants.Key> {

        private Key(String id, String label,
                    Supplier<InputConstants.Key> getter, Consumer<InputConstants.Key> setter) {
            super(id, label, Kind.KEY, getter, setter);
        }

        @Override
        public String displayValue() {
            InputConstants.Key value = get();
            return value == null ? "none" : value.getName();
        }

        @Override
        public boolean captureKey(int keyCode, int scanCode) {
            set(InputConstants.Type.KEYSYM.getOrCreate(keyCode));
            return true;
        }

        @Override
        public JsonElement toJson() {
            InputConstants.Key value = get();
            return new JsonPrimitive(value == null ? "" : value.getName());
        }

        @Override
        public void fromJson(JsonElement json) {
            if (json == null || !json.isJsonPrimitive()) {
                return;
            }
            String name = json.getAsString();
            // An unbound row ("unknown") keeps the default the mapping was constructed with, so a
            // stored "nothing" never erases a shipped default such as F12.
            if (name.isEmpty() || "key.keyboard.unknown".equals(name)) {
                return;
            }
            try {
                set(InputConstants.getKey(name));
            } catch (RuntimeException ignored) {
                // unknown key name: leave the binding alone
            }
        }

        @Override
        public boolean applyText(String raw) {
            String name = raw == null ? "" : raw.trim();
            if (name.isEmpty()) {
                return false;
            }
            try {
                set(InputConstants.getKey(name));
                return true;
            } catch (RuntimeException ignored) {
                return false;
            }
        }
    }
}
