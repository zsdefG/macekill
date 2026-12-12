package dev.macekill;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;
import java.util.Map;

/**
 * The module's hotkey: name parsing, the {@code /macekill key} binding prompt, and the per tick
 * edge detection that fires the toggle.
 *
 * <p>Everything that happens between "user typed a key name" and "module toggled" lives here:
 * the alias table for names vanilla spells differently, the capture mode that swallows the next
 * key press so binding G does not also open the inventory, and the rule that an open screen owns
 * its input (typing "g" in chat must never rebind or toggle).</p>
 *
 * <p>The module does not know what the key toggles; it reports events through {@link Listener}
 * and the caller decides what they mean.</p>
 */
public final class ToggleKeybind {

    /** How long the binding prompt waits for a key press, in client ticks (15 seconds). */
    private static final int LISTEN_TICKS = 300;

    /** Names vanilla spells differently from what people type. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("esc", "escape"),
            Map.entry("return", "enter"),
            Map.entry("del", "delete"),
            Map.entry("ins", "insert"),
            Map.entry("pgup", "page.up"),
            Map.entry("pgdn", "page.down"),
            Map.entry("shift", "left.shift"),
            Map.entry("ctrl", "left.control"),
            Map.entry("control", "left.control"),
            Map.entry("alt", "left.alt"),
            Map.entry("win", "left.super"),
            Map.entry("super", "left.super"),
            Map.entry("meta", "left.super"),
            Map.entry("caps", "caps.lock"),
            Map.entry("capslock", "caps.lock"),
            Map.entry("backtick", "grave.accent"),
            Map.entry("grave", "grave.accent"),
            Map.entry("plus", "equal"),
            Map.entry("dot", "period"),
            Map.entry("lbracket", "left.bracket"),
            Map.entry("rbracket", "right.bracket"));

    /** What the keybind is bound to; the events it raises. */
    public interface Listener {

        /** The bound key was pressed (rising edge, in game, no screen open). */
        void onToggleRequested();

        /** A new key was bound through the capture prompt; the caller persists and reports it. */
        void onBound(InputConstants.Key key);

        /** The prompt ended without a binding (timeout or Esc). */
        void onPromptEnded(String message);
    }

    private final Listener listener;

    private InputConstants.Key key = InputConstants.getKey(MaceKillConfig.DEFAULT_TOGGLE_KEY);

    /** Last polled state, so the toggle fires once per press instead of every tick. */
    private boolean lastDown;

    /** True while the binding prompt waits for the next key press. */
    private boolean listening;
    private int listenTicksLeft;

    public ToggleKeybind(Listener listener) {
        this.listener = listener;
    }

    public InputConstants.Key get() {
        return key;
    }

    /** Plain setter used while loading the config; the command path goes through {@link #bind}. */
    public void set(InputConstants.Key key) {
        this.key = key;
    }

    public boolean isUnbound() {
        return InputConstants.UNKNOWN.equals(key);
    }

    /** Human readable name of the key, e.g. {@code G} or {@code Left Button}. */
    public String describe() {
        if (isUnbound()) {
            return "未绑定";
        }
        String name = key.getDisplayName().getString();
        return name.isEmpty() ? key.getName() : name;
    }

    /** Binds a new key and reports it through the listener. */
    public void bind(InputConstants.Key newKey) {
        listening = false;
        key = newKey;
        // Pretend the key is already held, otherwise a still pressed key toggles immediately.
        lastDown = true;
        listener.onBound(newKey);
    }

    public void beginListening() {
        listening = true;
        listenTicksLeft = LISTEN_TICKS;
        lastDown = true;
    }

    public boolean isListening() {
        return listening;
    }

    public void cancelListening() {
        listening = false;
    }

    /**
     * Called from the head of {@code KeyboardHandler#keyPress} so that binding a key is possible
     * without guessing translation key names.
     *
     * @return {@code true} when the event belongs to the binding prompt and must not reach the game.
     */
    public boolean handleKeyCapture(int keyCode, int action) {
        if (!listening) {
            return false;
        }
        if (Minecraft.getInstance().screen != null) {
            // A screen owns its input; typing in chat must never rebind the module.
            return false;
        }
        if (action == InputConstants.RELEASE) {
            return false;
        }
        if (action != InputConstants.PRESS) {
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            listening = false;
            listener.onPromptEnded("已取消按键绑定");
            return true;
        }

        bind(InputConstants.Type.KEYSYM.getOrCreate(keyCode));
        return true;
    }

    /**
     * Runs once per client tick. Handles the prompt countdown and the toggle edge detection.
     * Screens own their input, so nothing happens while one is open.
     */
    public void pollToggle(Minecraft minecraft) {
        if (minecraft.getWindow() == null) {
            return;
        }

        if (listening) {
            // The countdown only runs in game, so an open chat window does not burn the timeout.
            if (minecraft.screen == null && --listenTicksLeft <= 0) {
                listening = false;
                listener.onPromptEnded("按键绑定已超时，未做修改");
            }
            lastDown = true;
            return;
        }

        if (minecraft.screen != null) {
            lastDown = true;
            return;
        }

        boolean down = isKeyDown(minecraft, key);
        if (down && !lastDown) {
            listener.onToggleRequested();
        }
        lastDown = down;
    }

    /**
     * Resolves a name typed after {@code /macekill key}: {@code g}, {@code f6}, {@code space},
     * {@code mouse4}, {@code mouse.left}, {@code key.keyboard.g} or {@code none}.
     *
     * @return the key, or {@code null} when the name is unknown.
     */
    public static @Nullable InputConstants.Key parse(String raw) {
        String name = raw.trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) {
            return null;
        }
        if (name.equals("none") || name.equals("off") || name.equals("unbound")) {
            return InputConstants.UNKNOWN;
        }
        if (name.startsWith("key.")) {
            return keyOrNull(name);
        }

        String mouse = mouseButtonKey(name);
        if (mouse != null) {
            return keyOrNull(mouse);
        }

        InputConstants.Key direct = keyOrNull("key.keyboard." + name);
        if (direct != null) {
            return direct;
        }
        String alias = ALIASES.get(name);
        return alias == null ? null : keyOrNull("key.keyboard." + alias);
    }

    private static @Nullable String mouseButtonKey(String name) {
        if (!name.startsWith("mouse")) {
            return null;
        }
        String button = name.substring("mouse".length());
        if (button.startsWith(".") || button.startsWith("-") || button.startsWith("_")) {
            button = button.substring(1);
        }
        return switch (button) {
            case "1", "left" -> "key.mouse.left";
            case "2", "right" -> "key.mouse.right";
            case "3", "middle" -> "key.mouse.middle";
            case "4", "5", "6", "7", "8" -> "key.mouse." + button;
            default -> null;
        };
    }

    private static @Nullable InputConstants.Key keyOrNull(String name) {
        try {
            return InputConstants.getKey(name);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static boolean isKeyDown(Minecraft minecraft, InputConstants.Key key) {
        if (InputConstants.UNKNOWN.equals(key)) {
            return false;
        }

        long window = minecraft.getWindow().getWindow();
        if (key.getType() == InputConstants.Type.MOUSE) {
            // InputConstants only polls the keyboard, mouse buttons need GLFW directly.
            return GLFW.glfwGetMouseButton(window, key.getValue()) == InputConstants.PRESS;
        }
        return InputConstants.isKeyDown(window, key.getValue());
    }
}
