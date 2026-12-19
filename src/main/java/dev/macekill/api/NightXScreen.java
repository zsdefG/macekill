package dev.macekill.api;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The shared NightX screen: a TAB-style layout in the spirit of the NightX client.
 *
 * <p>Geometry, in GUI-scaled pixels (all values are multiplied by {@link NightXTheme#uiScale()}):
 * a centred 520x300 panel with a 14 px outer margin, a 120 px tab column and a list area filling
 * the rest. The header band is 22 px tall, every setting row is 18 px, group headers are 20 px, and
 * each row is separated by a 1 px translucent line. Rows are clipped to the list area with a
 * scissor, so a long list scrolls under the panel edge instead of drawing over the tabs.</p>
 *
 * <p>Footer controls (2026-12): a search box filters rows by label, id and description; clicking a
 * group header collapses or expands it; "重置本页" restores the current tab's defaults; and one
 * button per {@link NightXPresets.Preset} applies that preset to every tab. Hovering any row shows
 * its {@link Setting#description()} in a small tooltip.</p>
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
    private static final int FOOTER_HEIGHT = 18;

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

    /** Row label/description search text; empty shows everything. */
    private String search = "";
    private boolean searchFocused;

    /** Group ids collapsed in the current tab. */
    private final Set<String> collapsed = new HashSet<>();

    /** Setting row under the pointer last frame, for the description tooltip. */
    private Setting<?> hoveredSetting;

    /** Footer hit rectangles, rebuilt every render. */
    private int searchX0;
    private int searchX1;
    private int footerY0;
    private int footerY1;
    private final List<FooterButton> footerButtons = new ArrayList<>();

    private record FooterButton(int x0, int x1, String action, String label) {
        boolean hit(double x, double y, int y0, int y1) {
            return x >= x0 && x < x1 && y >= y0 && y < y1;
        }
    }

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
        listBottom = panelY + panelHeight - (int) (FOOTER_HEIGHT * scale);
    }

    // ---------------------------------------------------------------- layout of rows

    private List<SettingGroup> groups() {
        if (tabs.isEmpty()) {
            return List.of();
        }
        return tabs.get(activeTab).groups();
    }

    private boolean matchesSearch(Setting<?> setting) {
        if (search.isEmpty()) {
            return true;
        }
        String query = search.toLowerCase(Locale.ROOT);
        return setting.label().toLowerCase(Locale.ROOT).contains(query)
                || setting.id().toLowerCase(Locale.ROOT).contains(query)
                || setting.description().toLowerCase(Locale.ROOT).contains(query);
    }

    private boolean groupCollapsed(SettingGroup group) {
        // Searching temporarily expands collapsed groups so matches cannot hide behind a header.
        return search.isEmpty() && collapsed.contains(group.id());
    }

    private List<Setting<?>> visibleSettings(SettingGroup group) {
        List<Setting<?>> visible = new ArrayList<>();
        if (groupCollapsed(group)) {
            return visible;
        }
        for (Setting<?> setting : group.settings()) {
            if (matchesSearch(setting)) {
                visible.add(setting);
            }
        }
        return visible;
    }

    private void buildRows() {
        rows.clear();
        double scale = NightXTheme.uiScale();
        int y = listTop - (int) scroll;
        for (SettingGroup group : groups()) {
            List<Setting<?>> visible = visibleSettings(group);
            if (!search.isEmpty() && visible.isEmpty()) {
                continue;
            }
            rows.add(new Row(y, group, null));
            y += (int) (GROUP_HEIGHT * scale);
            for (Setting<?> setting : visible) {
                rows.add(new Row(y, group, setting));
                y += (int) (ROW_HEIGHT * scale);
            }
        }
    }

    private List<Setting<?>> flatSettings() {
        List<Setting<?>> flat = new ArrayList<>();
        for (SettingGroup group : groups()) {
            flat.addAll(visibleSettings(group));
        }
        return flat;
    }

    private int contentHeight() {
        int total = 0;
        double scale = NightXTheme.uiScale();
        for (SettingGroup group : groups()) {
            int count = visibleSettings(group).size();
            if (!search.isEmpty() && count == 0) {
                continue;
            }
            total += (int) (GROUP_HEIGHT * scale) + count * (int) (ROW_HEIGHT * scale);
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
        renderList(graphics, mouseX, mouseY);
        renderFooter(graphics, mouseX, mouseY);
        renderTooltip(graphics, mouseX, mouseY);
    }

    private void renderFooter(GuiGraphics graphics, int mouseX, int mouseY) {
        footerY0 = listBottom + 1;
        footerY1 = panelY + panelHeight;
        int baseline = footerY0 + 4;

        // Search box on the left.
        String searchText = search.isEmpty()
                ? (searchFocused ? "输入关键词…" : "搜索设置…")
                : (search + (searchFocused ? "_" : ""));
        int searchWidth = Math.min((int) (listWidth * 0.34), 132);
        searchX0 = listX + PADDING;
        searchX1 = Math.min(listX + listWidth - PADDING, searchX0 + searchWidth);
        graphics.fill(searchX0 - 3, footerY0, searchX1 + 3, footerY1 - 1, COLOR_ROW);
        if (searchFocused) {
            graphics.fill(searchX0 - 3, footerY0, searchX1 + 3, footerY0 + 1, NightXTheme.accent());
        }
        graphics.drawString(font, searchText, searchX0, baseline,
                search.isEmpty() && !searchFocused ? COLOR_MUTED : COLOR_TEXT, false);

        // Buttons on the right: 重置本页 then one per preset.
        footerButtons.clear();
        List<String> labels = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        labels.add("重置本页");
        actions.add("reset");
        for (NightXPresets.Preset preset : MaceApi.presets()) {
            labels.add(preset.label());
            actions.add("preset:" + preset.id());
        }
        int totalWidth = 0;
        int[] widths = new int[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            widths[i] = font.width(labels.get(i)) + 10;
            totalWidth += widths[i] + 6;
        }
        int x = listX + listWidth - PADDING - (totalWidth - 6);
        for (int i = 0; i < labels.size(); i++) {
            int x1 = x + widths[i];
            boolean hovered = mouseX >= x && mouseX < x1 && mouseY >= footerY0 && mouseY < footerY1 - 1;
            graphics.fill(x, footerY0, x1, footerY1 - 1, hovered ? NightXTheme.accent() : COLOR_ROW_ALT);
            graphics.drawString(font, labels.get(i), x + 5, baseline, hovered ? 0xFF101218 : COLOR_TEXT, false);
            footerButtons.add(new FooterButton(x, x1, actions.get(i), labels.get(i)));
            x = x1 + 6;
        }
    }

    private void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (capturing != null || hoveredSetting == null || hoveredSetting.description().isEmpty()) {
            return;
        }
        String text = hoveredSetting.description();
        int textWidth = font.width(text);
        int x = Math.min(width - textWidth - 10, mouseX + 8);
        int y = Math.min(height - 14, mouseY + 12);
        x = Math.max(2, x);
        graphics.fill(x - 4, y - 3, x + textWidth + 4, y + 10, 0xF0101216);
        graphics.fill(x - 4, y - 3, x + textWidth + 4, y - 2, NightXTheme.accent());
        graphics.drawString(font, text, x, y, COLOR_TEXT, false);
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

    private void renderList(GuiGraphics graphics, int mouseX, int mouseY) {
        buildRows();
        double scale = NightXTheme.uiScale();
        hoveredSetting = null;
        graphics.enableScissor(listX, listTop, listX + listWidth, listBottom);
        int index = 0;
        boolean pointerInList = mouseX >= listX && mouseX < listX + listWidth
                && mouseY >= listTop && mouseY < listBottom;
        for (Row row : rows) {
            int rowHeight = (int) ((row.setting() == null ? GROUP_HEIGHT : ROW_HEIGHT) * scale);
            if (row.top() + rowHeight < listTop) {
                if (row.setting() != null) {
                    index++;
                }
                continue;
            }
            if (row.top() > listBottom) {
                break;
            }
            if (row.setting() == null) {
                boolean isCollapsed = groupCollapsed(row.group());
                graphics.fill(listX, row.top() + 6, listX + listWidth - PADDING, row.top() + 7, NightXTheme.accent());
                String marker = isCollapsed ? "▸ " : "▾ ";
                graphics.drawString(font, marker + row.group().title(), listX + PADDING, row.top() + 10,
                        NightXTheme.accent(), false);
            } else {
                boolean selectedRow = index == selected;
                int background = selectedRow ? COLOR_ROW_ALT : (index % 2 == 0 ? COLOR_ROW : COLOR_PANEL);
                graphics.fill(listX, row.top(), listX + listWidth, row.top() + rowHeight, background);
                graphics.fill(listX, row.top() + rowHeight - 1,
                        listX + listWidth, row.top() + rowHeight, COLOR_SEPARATOR);
                Setting<?> setting = row.setting();
                if (pointerInList && mouseY >= row.top() && mouseY < row.top() + rowHeight) {
                    hoveredSetting = setting;
                }
                graphics.drawString(font, setting.label(), listX + PADDING, row.top() + 5, COLOR_TEXT, false);
                drawValue(graphics, setting, row.top());
                index++;
            }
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
                search = "";
                searchFocused = false;
                return true;
            }
            y += tabHeight + 2;
        }

        // Footer: search box and buttons.
        if (mouseY >= footerY0 && mouseY < footerY1) {
            if (mouseX >= searchX0 - 3 && mouseX <= searchX1 + 3) {
                searchFocused = true;
                capturing = null;
                editing = null;
                return true;
            }
            for (FooterButton footerButton : footerButtons) {
                if (footerButton.hit(mouseX, mouseY, footerY0, footerY1)) {
                    actOnFooterButton(footerButton.action());
                    return true;
                }
            }
            searchFocused = false;
            return true;
        }

        if (mouseX < listX || mouseX >= listX + listWidth || mouseY < listTop || mouseY >= listBottom) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        searchFocused = false;
        buildRows();
        int groupHeight = (int) (GROUP_HEIGHT * scale);
        for (Row row : rows) {
            if (row.setting() == null) {
                if (mouseY >= row.top() && mouseY < row.top() + groupHeight) {
                    if (collapsed.contains(row.group().id())) {
                        collapsed.remove(row.group().id());
                    } else {
                        collapsed.add(row.group().id());
                    }
                    selected = 0;
                    scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight() - (listBottom - listTop))));
                    return true;
                }
                continue;
            }
            int rowBottom = row.top() + (int) (ROW_HEIGHT * scale);
            if (mouseY >= row.top() && mouseY < rowBottom) {
                selected = flatSettings().indexOf(row.setting());
                Setting<?> setting = row.setting();
                if (setting instanceof Setting.Key keySetting) {
                    capturing = keySetting;
                    return true;
                }
                if (setting instanceof Setting.Int || setting instanceof Setting.Decimal) {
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
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void actOnFooterButton(String action) {
        if (action.equals("reset")) {
            for (SettingGroup group : groups()) {
                for (Setting<?> setting : group.settings()) {
                    setting.reset();
                }
            }
            return;
        }
        if (action.startsWith("preset:")) {
            MaceApi.applyPreset(action.substring("preset:".length()));
        }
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
        if (searchFocused) {
            if (codePoint >= 32 && codePoint != 127 && !Character.isISOControl(codePoint)
                    && search.length() < 48) {
                search += codePoint;
                scroll = 0;
            }
            return true;
        }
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
        if (searchFocused) {
            switch (keyCode) {
                case GLFW.GLFW_KEY_ESCAPE -> {
                    search = "";
                    searchFocused = false;
                    scroll = 0;
                }
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> searchFocused = false;
                case GLFW.GLFW_KEY_BACKSPACE -> {
                    if (!search.isEmpty()) {
                        search = search.substring(0, search.length() - 1);
                        scroll = 0;
                    }
                }
                default -> {
                }
            }
            return true;
        }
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
            if (row.setting() != null) {
                if (index == selected) {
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
