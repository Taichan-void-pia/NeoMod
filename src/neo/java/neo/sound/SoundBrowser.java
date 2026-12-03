package neo.sound;

import neo.util.SideTab;
import java.util.Locale;
import neo.event.NeoClientEvents;
import neo.menu.config.ModManagerConfig;
import neo.util.ScreenWidgets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * サウンドブラウザ (クリエイティブインベントリの右側面の一番上のタブ)。
 * 設定 sound_browser が OFF のときは、クリエイティブ画面を開いたときに設定を 1 回引いて何もしない (タブを作らない)。
 */
public final class SoundBrowser {

    private SoundBrowser() {}

    public static void init() {
        NeoClientEvents.registerAfterScreenInit(SoundBrowser::afterScreenInit);
    }

    private static void afterScreenInit(Minecraft client, Screen screen, int width, int height) {
        if (!(screen instanceof CreativeModeInventoryScreen) || !ModManagerConfig.SOUND_BROWSER.getValue()) {
            return;
        }
        ScreenWidgets.getWidgets(screen).add(new SideTab(SideTab.creativeRightX(width), SideTab.creativeRightY(height, 0), icon(),
                Component.translatable("neo.sound.tab"), false, false, () -> client.gui.setScreen(new SoundBrowserScreen(screen))));
    }

    /** /playsound の本文 (先頭の / なし)。数値は小数 2 桁までで、末尾の 0 は省く。 */
    static String command(Identifier id, SoundSource source, float volume, float pitch) {
        return "playsound " + id + " " + source.getName() + " @s ~ ~ ~ " + number(volume) + " " + number(pitch);
    }

    static String number(float value) {
        String s = String.format(Locale.ROOT, "%.2f", value);
        int end = s.length();
        while (s.charAt(end - 1) == '0') end--;
        if (s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }

    /** タブのアイコン。MOD の初期化はアイテムの登録より前なので、画面を作る時に作る (クラスの初期化で作らない)。 */
    static ItemStack icon() {
        return new ItemStack(Items.NOTE_BLOCK);
    }
}
