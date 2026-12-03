package neo.studio;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/** コマンドヘルパーの 1 ページ。部品は init のたびに作り直し、内容 (編集中の値) はページのオブジェクトが持ち続ける。 */
abstract class Page {
    StudioScreen screen;

    /** 本文の範囲 (タブの下〜コマンド欄の上) に部品を並べる。 */
    abstract void init(int x, int y, int w, int h);

    /** 下のコマンド欄に出すコマンド (先頭の / なし)。 */
    String command() {
        return "";
    }

    boolean usesCommandBar() {
        return true;
    }

    /** 部品の下に描く物 (一覧の背景など)。 */
    void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY) {}

    /** 部品の上に描く物。 */
    void extract(GuiGraphicsExtractor g, int mouseX, int mouseY) {}

    boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return false;
    }

    boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        return false;
    }

    boolean keyPressed(KeyEvent event) {
        return false;
    }

    void tick() {}

    void removed() {}

    Font font() {
        return screen.font();
    }

    /** 検索欄 (薄い字の案内つき)。 */
    EditBox searchBox(int x, int y, int w, String hintKey, String value, java.util.function.Consumer<String> responder) {
        EditBox box = screen.widget(new EditBox(font(), x + 1, y + 1, w - 2, 16, Component.translatable(hintKey)));
        box.setHint(StudioScreen.hint(hintKey));
        box.setMaxLength(256);
        box.setValue(value);
        box.setResponder(responder);
        return box;
    }

    void changed() {
        screen.refreshCommand();
    }
}
