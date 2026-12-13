package dev.macekill.api;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shared NightX screen: a TAB-style layout in the spirit of the NightX client.
 *
 * <p>Geometry, in GUI-scaled pixels (all values are multiplied by {@link NightXTheme#uiScale()}):
 * a centred 420x236 panel with a 14 px outer margin, a 108 px tab column and a list area filling
 * the rest. The header band is 22 px tall, every setting row is 18 px, group headers are 20 px, and
 * each row is separated by a 1 px translucent line. Rows are clipped to the list area with a
 * scissor, so a long list scrolls under the panel edge instead of drawing over the tabs.</p>
 *
 * <p>Columns are aligned: the label starts at listX + 12, the value right-aligns to listRight - 12,
 * and the key/colour swatch sits immediately left of the value text. Navigation: mouse wheel or
 * Up/Down scrolls, Left/Right adjusts the selected row, Enter activates it, and pressing any key
 * while a key row is armed rebinds it - the same gesture as the old {@code /macekill key} prompt,
 * without leaving the screen.</p>
 */
public final class NightXScreen extends Screen {

    /** Panel size in GUI pixels before scaling. */
    private static final int PANEL_WIDTH = 520;
    private static final int PANEL_HEIGHT = 300;
    private static final int TAB_COLUMN_WIDTH = 120;
    private static final int HEADER_HEIGHT = 22;
    private static final int ROW_HEIGHT = 18;
    private static final int GROUP_HEIGHT = 20;
    private static final int PADDING = 12;

    private static final int COLOR_DIM = 0xC0101216;
    private static final int COLOR_PANEL = 0xF01A1D25;
    private static final int COLOR_HEADER = 0xFF232734;
    private static final int COLOR_ROW = 0xFF161922;
    private static final int COLOR_ROW_ALT = 0xFF1B1F2A;
    private static final int COLOR_SEPARATOR = 0x33FFFFFF;
    private static final int COLOR_TEXT = 0xFFE6EAF2;
    private static final int COLOR_MUTED = 0xFF8A93A6;

    private final List<NightXTab> tabs = new ArrayList<>();
    private int activeTab;
    private double scroll;
    private int selected;

    /** Row armed for key capture, or {@code null}. */
    private Setting.Key capturing;

    /** Numeric row currently being dragged, or {@code null}. */
    private Setting<?> dragging;

    /** Numeric row being typed into, or {@code null}. */
    private Setting<?> editing;

    private String editBuffer = "";

    /** Smoothed 0..1 bar positions, animated towards the real value like Meteor's sliders. */
    private final Map<Setting<?>, Float> barAnim = new IdentityHashMap<>();

    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int tabX;
    private int listX;
    private int listWidth;
    private int listTop;
    private int listBottom;

    private final List<Row> rows = new ArrayList<>();

    /** One laid-out row: a group header when {@code setting} is null. */
    private record Row(int top, SettingGroup group, Setting<?> setting) {
    }

    public NightXScreen() {
        super(Component.literal("设置"));
    }

    @Override
    protected void init() {
        font = minecraft.font;
        tabs.clear();
        tabs.addAll(MaceApi.tabs());
        activeTab = Math.max(0, Math.min(activeTab, tabs.size() - 1));
        scroll = 0;
        selected = 0;
        layout();
    }

    private void layout() {
        double scale = NightXTheme.uiScale();
        panelWidth = (int) Math.min(width - 16, PANEL_WIDTH * scale);
        panelHeight = (int) Math.min(height - 16, PANEL_HEIGHT * scale);
        panelX = (width - panelWidth) / 2;
        panelY = (height - panelHeight) / 2;

        boolean tabsLeft = NightXTheme.tabSide() == NightXTheme.TabSide.LEFT;
        int tabWidth = (int) (TAB_COLUMN_WIDTH * scale);
        tabX = tabsLeft ? panelX : panelX + panelWidth - tabWidth;
        listX = tabsLeft ? panelX + tabWidth : panelX;
        listWidth = panelWidth - tabWidth;
        listTop = panelY + (int) (HEADER_HEIGHT * scale);
        listBottom = panelY + panelHeight - 4;
    }

    // ---------------------------------------------------------------- layout of rows

    private List<SettingGroup> groups() {
        if (tabs.isEmpty()) {
            return List.of();
        }
        return tabs.get(activeTab).groups();
    }

    private void buildRows() {
        rows.clear();
        int y = listTop - (int) scroll;
        for (SettingGroup group : groups()) {
            rows.add(new Row(y, group, null));
            y += (int) (GROUP_HEIGHT * NightXTheme.uiScale());
            for (Setting<?> setting : group.settings()) {
                rows.add(new Row(y, group, setting));
                y += (int) (ROW_HEIGHT * NightXTheme.uiScale());
            }
        }
    }

    private List<Setting<?>> flatSettings() {
        List<Setting<?>> flat = new ArrayList<>();
        for (SettingGroup group : groups()) {
            flat.addAll(group.settings());
        }
        return flat;
    }

    private int contentHeight() {
        int total = 0;
        double scale = NightXTheme.uiScale();
        for (SettingGroup group : groups()) {
            total += (int) (GROUP_HEIGHT * scale) + group.settings().size() * (int) (ROW_HEIGHT * scale);
        }
        return total;
    }

    // ---------------------------------------------------------------- rendering

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        layout();
        graphics.fill(0, 0, width, height, COLOR_DIM);
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, COLOR_PANEL);
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + (int) (HEADER_HEIGHT * NightXTheme.uiScale()),
                COLOR_HEADER);
        graphics.fill(panelX, panelY + (int) (HEADER_HEIGHT * NightXTheme.uiScale()) - 1,
                panelX + panelWidth, panelY + (int) (HEADER_HEIGHT * NightXTheme.uiScale()), NightXTheme.accent());

        String title = "MaceKill";
        graphics.drawString(font, title, panelX + PADDING, panelY + 7, COLOR_TEXT, false);
        String active = tabs.isEmpty() ? "无" : tabs.get(activeTab).title()
                + (tabs.get(activeTab).addon() ? " · 插件" : "");
        graphics.drawString(font, active, panelX + PADDING + font.width(title) + 8, panelY + 7,
                NightXTheme.accent(), false);
        String hint = "Esc 关闭";
        graphics.drawString(font, hint, panelX + panelWidth - PADDING - font.width(hint), panelY + 7, COLOR_MUTED, false);

        renderTabs(graphics, mouseX, mouseY);
        renderList(graphics);

        int footerY = panelY + panelHeight - 14;
        String help = capturing == null
                ? "拖拽/点击数值条 · Enter 输入 · 滚轮/↑↓ 滚动 · 按键行按任意键改绑"
                : "按下要绑定的键…（Esc 取消）";
        graphics.drawString(font, help, listX + PADDING, footerY, COLOR_MUTED, false);
    }

    private void renderTabs(GuiGraphics graphics, int mouseX, int mouseY) {
        double scale = NightXTheme.uiScale();
        int tabWidth = (int) (TAB_COLUMN_WIDTH * scale);
        int tabHeight = (int) (ROW_HEIGHT * scale) + 2;
        int y = listTop + 4;
        for (int i = 0; i < tabs.size(); i++) {
            boolean hovered = mouseX >= tabX && mouseX < tabX + tabWidth && mouseY >= y && mouseY < y + tabHeight;
            if (i == activeTab) {
                graphics.fill(tabX, y, tabX + tabWidth, y + tabHeight, NightXTheme.accent());
                graphics.fill(tabX, y, tabX + 2, y + tabHeight, 0xFFFFFFFF);
            } else if (hovered) {
                graphics.fill(tabX, y, tabX + tabWidth, y + tabHeight, COLOR_ROW_ALT);
            }
            String label = tabs.get(i).addon() ? tabs.get(i).title() + " ·插件" : tabs.get(i).title();
            graphics.drawString(font, label, tabX + 8, y + 5,
                    i == activeTab ? 0xFF101218 : COLOR_TEXT, false);
            y += tabHeight + 2;
        }
    }

    private void renderList(GuiGraphics graphics) {
        buildRows();
        graphics.enableScissor(listX, listTop, listX + listWidth, listBottom);
        int index = 0;
        for (Row row : rows) {
            if (row.top() + (int) (ROW_HEIGHT * NightXTheme.uiScale()) < listTop) {
                index++;
                continue;
            }
            if (row.top() > listBottom) {
                break;
            }
            if (row.setting() == null) {
                graphics.fill(listX, row.top() + 6, listX + listWidth - PADDING, row.top() + 7, NightXTheme.accent());
                graphics.drawString(font, row.group().title(), listX + PADDING, row.top() + 10, NightXTheme.accent(), false);
            } else {
                boolean selectedRow = index == selected;
                int background = selectedRow ? COLOR_ROW_ALT : (index % 2 == 0 ? COLOR_ROW : COLOR_PANEL);
                graphics.fill(listX, row.top(), listX + listWidth, row.top() + (int) (ROW_HEIGHT * NightXTheme.uiScale()),
                        background);
                graphics.fill(listX, row.top() + (int) (ROW_HEIGHT * NightXTheme.uiScale()) - 1,
                        listX + listWidth, row.top() + (int) (ROW_HEIGHT * NightXTheme.uiScale()), COLOR_SEPARATOR);
                Setting<?> setting = row.setting();
                graphics.drawString(font, setting.label(), listX + PADDING, row.top() + 5, COLOR_TEXT, false);
                drawValue(graphics, setting, row.top());
            }
            index++;
        }
        graphics.disableScissor();
        drawScrollbar(graphics);
    }

    private void drawValue(GuiGraphics graphics, Setting<?> setting, int rowTop) {
        String value = setting == capturing ? "<按任意键…>"
                : setting == editing ? editBuffer + "_" : setting.displayValue();
        int right = listX + listWidth - PADDING;
        int color = (setting == capturing || setting == editing) ? NightXTheme.accent() : COLOR_MUTED;
        if (setting instanceof Setting.Int || setting instanceof Setting.Decimal) {
            float target = setting instanceof Setting.Int integer ? integer.fraction()
                    : ((Setting.Decimal) setting).fraction();
            float previous = barAnim.getOrDefault(setting, target);
            float fraction = previous + (target - previous) * 0.28F;
            barAnim.put(setting, fraction);
            int trackLeft = listX + PADDING;
            int trackRight = Math.max(trackLeft + 1, right - font.width(value) - 12);
            int trackY = rowTop + 13;
            graphics.fill(trackLeft, trackY, trackRight, trackY + 3, COLOR_SEPARATOR);
            int filled = trackLeft + (int) ((trackRight - trackLeft) * fraction);
            graphics.fill(trackLeft, trackY, filled, trackY + 3, NightXTheme.accent());
            graphics.fill(Math.max(trackLeft, filled - 2), trackY - 1, Math.min(trackRight, filled + 1),
                    trackY + 4, 0xFFFFFFFF);
        }
        graphics.drawString(font, value, right - font.width(value), rowTop + 5, color, false);
        if (setting instanceof Setting.Color colorSetting) {
            int argb = colorSetting.get() == null ? 0xFF000000 : colorSetting.get();
            int swatchRight = right - font.width(value) - 8;
            graphics.fill(swatchRight - 8, rowTop + 4, swatchRight, rowTop + 14, argb);
        }
    }

    private void drawScrollbar(GuiGraphics graphics) {
        int content = contentHeight();
        int view = listBottom - listTop;
        if (content <= view) {
            return;
        }
        int barHeight = Math.max(16, view * view / content);
        int maxScroll = content - view;
        int barY = listTop + (int) ((view - barHeight) * (scroll / maxScroll));
        int x = listX + listWidth - 3;
        graphics.fill(x, listTop, x + 2, listBottom, 0x33FFFFFF);
        graphics.fill(x, barY, x + 2, barY + barHeight, NightXTheme.accent());
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int maxScroll = Math.max(0, contentHeight() - (listBottom - listTop));
        scroll = Math.max(0, Math.min(maxScroll, scroll - scrollY * ROW_HEIGHT));
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        double scale = NightXTheme.uiScale();
        int tabWidth = (int) (TAB_COLUMN_WIDTH * scale);
        int tabHeight = (int) (ROW_HEIGHT * scale) + 2;
        int y = listTop + 4;
        for (int i = 0; i < tabs.size(); i++) {
            if (mouseX >= tabX && mouseX < tabX + tabWidth && mouseY >= y && mouseY < y + tabHeight) {
                activeTab = i;
                scroll = 0;
                selected = 0;
                return true;
            }
            y += tabHeight + 2;
        }

        if (mouseX < listX || mouseX >= listX + listWidth || mouseY < listTop || mouseY >= listBottom) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        buildRows();
        int index = 0;
        for (Row row : rows) {
            int rowBottom = row.top() + (int) (ROW_HEIGHT * scale);
            if (row.setting() != null && mouseY >= row.top() && mouseY < rowBottom) {
                selected = index;
                Setting<?> setting = row.setting();
                if (setting instanceof Setting.Key keySetting) {
                    capturing = keySetting;
                    return true;
                }
                if (setting instanceof Setting.Int || setting instanceof Setting.Decimal) {
                    selected = index;
                    dragging = setting;
                    applyFraction(setting, mouseX);
                    return true;
                }
                if (button == 0) {
                    if (setting.kind() == Setting.Kind.BOOL || setting.kind() == Setting.Kind.CHOICE
                            || setting.kind() == Setting.Kind.ACTION) {
                        setting.activate();
                    } else {
                        setting.increment();
                    }
                } else if (button == 1) {
                    setting.decrement();
                }
                return true;
            }
            index++;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (dragging != null) {
            applyFraction(dragging, mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (dragging != null) {
            applyFraction(dragging, mouseX);
            dragging = null;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    /** Maps the pointer inside the row to the numeric range. */
    private void applyFraction(Setting<?> setting, double mouseX) {
        double left = listX + PADDING;
        double right = listX + listWidth - PADDING;
        float fraction = right <= left ? 0F : (float) ((mouseX - left) / (right - left));
        if (setting instanceof Setting.Int integer) {
            integer.setFraction(fraction);
        } else if (setting instanceof Setting.Decimal decimal) {
            decimal.setFraction(fraction);
        }
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (editing != null) {
            if ((codePoint >= '0' && codePoint <= '9') || codePoint == '.' || codePoint == '-') {
                if (editBuffer.length() < 12) {
                    editBuffer += codePoint;
                }
            }
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (capturing != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                capturing = null;
                return true;
            }
            capturing.captureKey(keyCode, scanCode);
            capturing = null;
            return true;
        }
        if (editing != null) {
            return handleEditorKey(keyCode);
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        List<Setting<?>> flat = flatSettings();
        if (flat.isEmpty()) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        switch (keyCode) {
            case GLFW.GLFW_KEY_DOWN -> selected = Math.min(flat.size() - 1, selected + 1);
            case GLFW.GLFW_KEY_UP -> selected = Math.max(0, selected - 1);
            case GLFW.GLFW_KEY_RIGHT -> flat.get(Math.min(selected, flat.size() - 1)).increment();
            case GLFW.GLFW_KEY_LEFT -> flat.get(Math.min(selected, flat.size() - 1)).decrement();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                Setting<?> setting = flat.get(Math.min(selected, flat.size() - 1));
                if (setting instanceof Setting.Key keySetting) {
                    capturing = keySetting;
                } else if (setting instanceof Setting.Int || setting instanceof Setting.Decimal) {
                    editing = setting;
                    editBuffer = "";
                } else {
                    setting.activate();
                }
            }
            default -> {
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
        }
        scrollToSelected();
        return true;
    }

    /** Typing state for a numeric row: digits, sign and one dot; Enter commits, Esc cancels. */
    private boolean handleEditorKey(int keyCode) {
        switch (keyCode) {
            case GLFW.GLFW_KEY_ESCAPE -> {
                editing = null;
                editBuffer = "";
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                applyText(editing, editBuffer);
                editing = null;
                editBuffer = "";
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!editBuffer.isEmpty()) {
                    editBuffer = editBuffer.substring(0, editBuffer.length() - 1);
                }
                return true;
            }
            default -> {
                return true;
            }
        }
    }

    private static String typedCharacter(int keyCode) {
        if (keyCode >= GLFW.GLFW_KEY_0 && keyCode <= GLFW.GLFW_KEY_9) {
            return String.valueOf((char) ('0' + keyCode - GLFW.GLFW_KEY_0));
        }
        if (keyCode >= GLFW.GLFW_KEY_KP_0 && keyCode <= GLFW.GLFW_KEY_KP_9) {
            return String.valueOf((char) ('0' + keyCode - GLFW.GLFW_KEY_KP_0));
        }
        return switch (keyCode) {
            case GLFW.GLFW_KEY_MINUS, GLFW.GLFW_KEY_KP_SUBTRACT -> "-";
            case GLFW.GLFW_KEY_PERIOD, GLFW.GLFW_KEY_KP_DECIMAL -> ".";
            default -> null;
        };
    }

    private static void applyText(Setting<?> setting, String text) {
        if (setting instanceof Setting.Int integer) {
            integer.setFromText(text);
        } else if (setting instanceof Setting.Decimal decimal) {
            decimal.setFromText(text);
        }
    }

    private void scrollToSelected() {
        buildRows();
        int index = 0;
        for (Row row : rows) {
            if (row.setting() != null && index == selected) {
                if (row.top() < listTop) {
                    scroll = Math.max(0, scroll - (listTop - row.top()) - ROW_HEIGHT);
                } else if (row.top() + ROW_HEIGHT > listBottom) {
                    scroll += row.top() + ROW_HEIGHT - listBottom;
                }
                return;
            }
            index++;
        }
    }

    @Override
    public void onClose() {
        MaceApi.saveAll();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
