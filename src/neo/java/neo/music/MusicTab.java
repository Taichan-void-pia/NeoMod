package neo.music;

import neo.event.NeoClientEvents;
import neo.menu.config.ModManagerConfig;
import neo.util.ContainerScreenGeometry;
import neo.util.ScreenWidgets;
import neo.util.SideTab;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * 音楽のタブ: クリエイティブインベントリとインベントリ (生存モード) の右側面に出て、音楽の画面を開く。
 * クリエイティブでは、サウンドブラウザ・コマンドヘルパーのタブがあれば、その下に並ぶ。
 * タブを出すかどうかは、Mod の設定の「音楽」(music) で決める。OFF のときは、タブを作らない (画面を開いたとき、設定を 1 回引いて戻るだけ)。
 */
public final class MusicTab {
    private MusicTab() {}

    public static void init() {
        NeoClientEvents.registerAfterScreenInit(MusicTab::afterScreenInit);
    }

    private static void afterScreenInit(Minecraft client, Screen screen, int width, int height) {
        if (!ModManagerConfig.MUSIC.getValue()) {
            return;
        }
        Component tooltip = Component.translatable("neo.music.tab");
        Runnable open = () -> client.gui.setScreen(new MusicScreen(screen));
        if (screen instanceof CreativeModeInventoryScreen) {
            // 右側面の上から並べる。サウンドブラウザ・コマンドヘルパーのタブがあれば、その下
            int index = (ModManagerConfig.SOUND_BROWSER.getValue() ? 1 : 0) + (ModManagerConfig.COMMAND_STUDIO.getValue() ? 1 : 0);
            ScreenWidgets.getWidgets(screen).add(new SideTab(SideTab.creativeRightX(width), SideTab.creativeRightY(height, index), icon(),
                    tooltip, false, false, open));
        } else if (screen instanceof InventoryScreen) {
            // インベントリは、レシピ本の開閉で画面全体がずれるので、描くたびに本体の位置から引き直す
            ContainerScreenGeometry geometry = (ContainerScreenGeometry) screen;
            ScreenWidgets.getWidgets(screen).add(new SideTab(tabX(geometry), tabY(geometry), icon(), tooltip, false, false, open,
                    () -> tabX(geometry), () -> tabY(geometry)));
        }
    }

    private static int tabX(ContainerScreenGeometry geometry) {
        return geometry.neo$getLeftPos() + geometry.neo$getImageWidth() - SideTab.OVERLAP;
    }

    private static int tabY(ContainerScreenGeometry geometry) {
        return geometry.neo$getTopPos() + 4;
    }

    /** タブのアイコン。MOD の初期化はアイテムの登録より前なので、画面を作る時に作る (クラスの初期化で作らない)。 */
    static ItemStack icon() {
        return new ItemStack(Items.JUKEBOX);
    }
}
