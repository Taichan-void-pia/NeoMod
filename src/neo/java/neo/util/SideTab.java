package neo.util;

import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/**
 * クリエイティブインベントリなどの側面に縦に出るタブ (サウンドブラウザ・コマンドヘルパー)。
 * バニラのレシピ本の横向きタブ (recipe_book/tab*.png、35 x 27) を使い、左側面ならそのまま、右側面なら左右反転して描く。
 * 選択中は本体と同じ色でつなげて描く。入口のタブはクリエイティブ画面の右側面に上から並べる (置く。
 */
public final class SideTab extends AbstractButton {
    /** クリエイティブ画面の大きさ (26.3 の CreativeModeInventoryScreen のコンストラクタ: 195 x 136)。 */
    public static final int CREATIVE_WIDTH = 195;
    public static final int CREATIVE_HEIGHT = 136;
    public static final int WIDTH = 35;
    public static final int HEIGHT = 27;
    /** タブが本体の縁に重なる幅 (レシピ本と同じく、開いた側を本体の下に潜らせる)。 */
    public static final int OVERLAP = 4;
    /** 縦に並べるときの間隔。 */
    public static final int STEP = HEIGHT + 2;
    private static final Identifier TAB_SPRITE = Identifier.withDefaultNamespace("recipe_book/tab");
    private static final Identifier TAB_SELECTED_SPRITE = Identifier.withDefaultNamespace("recipe_book/tab_selected");

    private final ItemStack icon;
    private final boolean selected;
    private final boolean leftSide;
    private final Runnable action;
    /** 画面の位置が途中で変わる画面 (インベントリのレシピ本の開閉など) 用。null なら、作ったときの位置のまま。 */
    private final IntSupplier xSource;
    private final IntSupplier ySource;

    public SideTab(int x, int y, ItemStack icon, Component tooltip, boolean selected, boolean leftSide, Runnable action) {
        this(x, y, icon, tooltip, selected, leftSide, action, null, null);
    }

    /** 描くたびに、xSource / ySource から位置を引き直すタブ。 */
    public SideTab(int x, int y, ItemStack icon, Component tooltip, boolean selected, boolean leftSide, Runnable action,
            IntSupplier xSource, IntSupplier ySource) {
        super(x, y, WIDTH, HEIGHT, tooltip);
        this.icon = icon;
        this.selected = selected;
        this.leftSide = leftSide;
        this.action = action;
        this.xSource = xSource;
        this.ySource = ySource;
    }

    /** クリエイティブ画面の右側面に、上から index 番目 (0 が一番上) のタブを置く x・y。 */
    public static int creativeRightX(int screenWidth) {
        return (screenWidth - CREATIVE_WIDTH) / 2 + CREATIVE_WIDTH - OVERLAP;
    }

    public static int creativeRightY(int screenHeight, int index) {
        return (screenHeight - CREATIVE_HEIGHT) / 2 + 4 + STEP * index;
    }

    @Override
    public void onPress(InputWithModifiers input) {
        action.run();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (xSource != null && ySource != null) {
            setPosition(xSource.getAsInt(), ySource.getAsInt());
        }
        int x = getX(), y = getY(), w = getWidth(), h = getHeight();
        int out = selected ? 2 : 0; // 選択中は 2px 外へ (バニラと同じスプライト)
        Identifier sprite = selected ? TAB_SELECTED_SPRITE : TAB_SPRITE;
        if (leftSide) {
            // レシピ本のタブは左向きなので、そのまま描く
            g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, x - out, y, w, h);
            g.item(icon, x + 9 - out, y + 5);
        } else {
            g.pose().pushMatrix();
            g.pose().translate(x + w + out, y);
            g.pose().scale(-1.0F, 1.0F);
            g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, 0, 0, w, h);
            g.pose().popMatrix();
            g.item(icon, x + w - 16 - 9 + out, y + 5);
        }
        if (isHovered()) {
            g.setTooltipForNextFrame(Minecraft.getInstance().font, getMessage(), mouseX, mouseY);
        }
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
    }
}
