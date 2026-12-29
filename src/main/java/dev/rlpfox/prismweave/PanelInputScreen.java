package dev.rlpfox.prismweave;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/** 自绘面板只负责排版。焦点、输入法预编辑、选区和剪贴板交给游戏原生输入框。 */
abstract class PanelInputScreen extends Screen {
    protected enum Format { TEXT, INTEGER, DECIMAL }
    private EditBox editor;

    PanelInputScreen(Component title) { super(title); }

    protected final void beginInput(String label, String initial, Format format, int limit) {
        endInput();
        editor = new EditBox(font, 160, 16, Component.literal(label)) {
            private int anchor;
            @Override public void setHighlightPos(int position) {
                super.setHighlightPos(position);
                anchor = Math.clamp(position, 0, getValue().length());
            }

            @Override public void insertText(String text) {
                if (format != Format.TEXT) {
                    // 先验证替换选区后的完整数值，避免把过长的粘贴内容截成另一个数。
                    String old = getValue();
                    int start = Math.min(anchor, getCursorPosition()), end = Math.max(anchor, getCursorPosition());
                    if (!text.isEmpty() && text.isBlank()) return;
                    text = text.strip();
                    if (text.length() > limit - old.length() + end - start) return;
                    text = text.replace('。', '.').replace('．', '.').replace('－', '-').replace('−', '-');
                    for (char digit = '０'; digit <= '９'; digit++) text = text.replace(digit, (char)('0' + digit - '０'));
                    String next = old.substring(0, start) + text + old.substring(end);
                    if (!next.matches(format == Format.INTEGER ? "[0-9]*" : "-?[0-9]*(\\.[0-9]*)?")) return;
                }
                super.insertText(text);
            }
        };
        editor.setMaxLength(limit);
        editor.setValue(initial);
        editor.setHighlightPos(0);
        setFocused(addWidget(editor));
    }

    @Override protected void init() {
        // 更改窗口尺寸时 Screen 会清空控件和焦点，保留原来的文字与选区。
        if (editor != null) setFocused(addWidget(editor));
    }

    protected final String inputValue() { return editor.getValue(); }
    protected final void inputKey(KeyEvent event) { editor.keyPressed(event); }

    protected final void drawInput(GuiGraphicsExtractor g, int x, int y, int w, int mx, int my, float partial) {
        if (editor.getWidth() != w) {
            editor.setWidth(w);
            editor.setCursorPosition(editor.getCursorPosition());
        }
        editor.setX(x);
        editor.setY(y);
        editor.extractRenderState(g, mx, my, partial);
    }

    protected final void endInput() {
        if (editor == null) return;
        setDragging(false);
        removeWidget(editor);
        editor = null;
    }

    @Override public void removed() {
        endInput();
        super.removed();
    }
}
