package neo.music;

import neo.menu.config.ModManagerConfig;
import neo.menu.config.MusicHudPosition;
import neo.music.MusicTools.Track;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * 再生中の曲名を、HUD の隅に小さく出す。描画は Hud#extractRenderState の末尾 (neo.mixin.MixinHudMusic) から毎フレーム呼ばれる。
 * 音楽が OFF・位置が OFF・再生していない・画面が開いている・F1 で HUD を隠している間は、入口で即 return する。
 */
public final class MusicHud {
    private static final int MARGIN = 4;
    private static final int MAX_WIDTH = 160;
    private static final int PADDING = 4;
    private static final int BACKGROUND = 0x80000000;

    private MusicHud() {}

    public static void render(GuiGraphicsExtractor graphics) {
        if (!ModManagerConfig.MUSIC.getValue()) {
            return;
        }
        MusicHudPosition position = ModManagerConfig.MUSIC_HUD.getValue();
        if (position == MusicHudPosition.OFF) {
            return;
        }
        Track track = MusicPlayer.current();
        MusicPlayer.State state = MusicPlayer.state();
        if (track == null || (state != MusicPlayer.State.PLAYING && state != MusicPlayer.State.LOADING)) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gui.screen() != null || minecraft.gui.hud.isHidden()) {
            return;
        }

        Font font = minecraft.font;
        String title = clip(font, "\u266A " + track.title(), MAX_WIDTH - PADDING * 2);
        String second;
        if (state == MusicPlayer.State.LOADING) {
            second = Component.translatable("neo.music.hud.loading").getString();
        } else if (MusicPlayer.isPaused()) {
            second = Component.translatable("neo.music.hud.paused").getString();
        } else {
            second = clip(font, track.channel(), MAX_WIDTH - PADDING * 2);
        }

        int lines = second.isEmpty() ? 1 : 2;
        int width = Math.max(font.width(title), font.width(second)) + PADDING * 2;
        int height = lines * 10 + PADDING * 2 - 2;
        int screenWidth = graphics.guiWidth();
        int screenHeight = graphics.guiHeight();
        int x = position == MusicHudPosition.TOP_LEFT || position == MusicHudPosition.BOTTOM_LEFT ? MARGIN : screenWidth - width - MARGIN;
        int y = position == MusicHudPosition.TOP_LEFT || position == MusicHudPosition.TOP_RIGHT ? MARGIN : screenHeight - height - MARGIN;

        graphics.fill(x, y, x + width, y + height, BACKGROUND);
        graphics.text(font, title, x + PADDING, y + PADDING, 0xFFFFFFFF, true);
        if (!second.isEmpty()) {
            graphics.text(font, second, x + PADDING, y + PADDING + 10, 0xFFA0A0A0, true);
        }
    }

    private static String clip(Font font, String text, int maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("\u2026"))) + "\u2026";
    }
}
