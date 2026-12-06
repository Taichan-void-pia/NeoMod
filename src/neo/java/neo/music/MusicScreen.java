package neo.music;

import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import neo.menu.config.ModManagerConfig;
import neo.menu.config.MusicHudPosition;
import neo.music.MusicTools.Track;
import neo.util.SideTab;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;

/**
 * 音楽の画面。入力欄に YouTube のリンクを入れるか、検索語を入れて Enter (または「検索」) を押す。
 * リンクならその曲をすぐ再生し、検索語なら候補を一覧に出して、クリックした曲を再生する。
 * 検索・リンクの確認・再生・yt-dlp の更新は、どれも押したときだけ別スレッドで外部コマンドを呼ぶ (入力中は何も実行しない)。
 * 画面を閉じても再生は続く (停止は「停止」ボタン、または設定で音楽を OFF にして設定画面を閉じる)。
 * 見た目は SoundBrowserScreen と同じ、バニラのスプライトと部品だけで作る。
 */
public final class MusicScreen extends Screen {
    private static final int ROW = 22;
    private static final int SCROLLER_WIDTH = 12, SCROLLER_HEIGHT = 15;
    private static final int STAR_WIDTH = 12;

    // バニラのスプライト (SoundBrowserScreen と同じもの)
    private static final Identifier PANEL = Identifier.withDefaultNamespace("popup/background");
    private static final Identifier SCROLLER = Identifier.withDefaultNamespace("container/creative_inventory/scroller");
    private static final Identifier SCROLLER_DISABLED = Identifier.withDefaultNamespace("container/creative_inventory/scroller_disabled");

    // バニラのコンテナ画面の色
    private static final int LABEL = 0xFF404040;
    private static final int SLOT_DARK = 0xFF373737, SLOT_FILL = 0xFF8B8B8B, SLOT_LIGHT = 0xFFFFFFFF;

    /** 画面を閉じても残す表示状態 (ゲームの起動中だけ。ファイルには保存しない)。 */
    private static String query = "";
    private static List<Track> results = List.of();
    /** 一覧に出すのを、検索結果 (false) か再生リスト (true) か。 */
    private static boolean showPlaylist;

    private final Screen parent;
    private EditBox searchBox;
    private Button pauseButton;
    private Button viewButton;
    private Button toolsButton;
    private Button hudButton;
    private Component status = Component.empty();
    private boolean busy;
    private int scroll;
    private boolean draggingScroller;

    private int left, top, panelWidth, panelHeight;
    private int listLeft, listRight, listTop, listBottom, nowY;

    public MusicScreen(Screen parent) {
        super(Component.translatable("neo.music.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 8 - (SideTab.WIDTH - SideTab.OVERLAP) * 2, 400);
        panelHeight = Math.min(height - 8, 260);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        int x = left + 8;
        int inner = panelWidth - 16;
        int bottom = top + panelHeight - 8;

        // 戻る: サウンドブラウザと同じく、右側面の上に出る選択中のタブ (ジュークボックス)。押すと、開いた元の画面へ戻る
        addRenderableWidget(new SideTab(left + panelWidth - SideTab.OVERLAP, top + 6, MusicTab.icon(),
                Component.translatable("neo.music.tab"), true, false, this::onClose));

        // 1 行目: 音楽の設定 (曲名の表示位置・音量)。音楽の ON/OFF は Mod の設定にある
        int hudWidth = inner * 40 / 100;
        hudButton = Button.builder(hudLabel(), b -> cycleHud())
                .bounds(x, top + 18, hudWidth, 20).build();
        addRenderableWidget(hudButton);
        addRenderableWidget(new VolumeSlider(x + hudWidth + 4, top + 18, inner - hudWidth - 4));

        // 2 行目: 入力欄・検索・一覧の切り替え
        searchBox = new EditBox(font, x + 1, top + 43, inner - 138, 18, Component.translatable("neo.music.search"));
        searchBox.setHint(Component.translatable("neo.music.search").withStyle(ChatFormatting.DARK_GRAY));
        searchBox.setMaxLength(256);
        searchBox.setValue(query);
        searchBox.setResponder(text -> query = text); // 入力中は何も実行しない (保存するのはこの画面の表示用だけ)
        addRenderableWidget(searchBox);
        addRenderableWidget(Button.builder(Component.translatable("neo.music.search_button"), b -> submit())
                .bounds(x + inner - 132, top + 42, 58, 20).build());
        viewButton = Button.builder(viewLabel(), b -> {
            showPlaylist = !showPlaylist;
            scroll = 0;
            b.setMessage(viewLabel());
        }).bounds(x + inner - 70, top + 42, 70, 20).build();
        addRenderableWidget(viewButton);

        // 下から: ボタン行 (一時停止・停止・連続再生・yt-dlp 導入/更新) / 再生中の表示
        int fifth = (inner - 12) / 4;
        int y = bottom - 20;
        pauseButton = Button.builder(pauseLabel(), b -> MusicPlayer.togglePause())
                .bounds(x, y, fifth, 20).build();
        addRenderableWidget(pauseButton);
        addRenderableWidget(Button.builder(Component.translatable("neo.music.stop"), b -> MusicPlayer.stop())
                .bounds(x + (fifth + 4), y, fifth, 20).build());
        addRenderableWidget(Button.builder(autoLabel(), b -> {
            MusicPlayer.setAutoNext(!MusicPlayer.autoNext());
            b.setMessage(autoLabel());
        }).bounds(x + (fifth + 4) * 2, y, fifth, 20).build());
        // yt-dlp / ffmpeg が見つからないときは「導入」、揃っているときは yt-dlp の「更新」
        MusicToolInstaller.refresh();
        toolsButton = Button.builder(toolsLabel(), b -> onTools())
                .bounds(x + (fifth + 4) * 3, y, inner - (fifth + 4) * 3, 20).build();
        addRenderableWidget(toolsButton);
        nowY = y - 14;

        listLeft = x + 1;
        listRight = x + inner - 1;
        listTop = top + 67;
        listBottom = nowY - 4;
        scroll = Mth.clamp(scroll, 0, maxScroll());
        setInitialFocus(searchBox);
    }

    // ---- 検索・再生 ----

    /** 入力を確定する: リンクならその曲、そうでなければ検索語として、候補を取りに行く。 */
    private void submit() {
        String input = searchBox.getValue().trim();
        if (input.isEmpty() || busy) {
            return;
        }
        boolean link = MusicTools.looksLikeUrl(input);
        String url = link ? MusicTools.youtubeUrl(input) : null;
        if (link && url == null) {
            status = Component.translatable("neo.music.error.link");
            return;
        }
        busy = true;
        status = Component.translatable(link ? "neo.music.resolving" : "neo.music.searching");
        Thread thread = new Thread(() -> {
            List<Track> found = null;
            Component error = null;
            try {
                found = link ? MusicTools.resolve(url) : MusicTools.search(input);
            } catch (MusicTools.ToolMissingException e) {
                error = Component.translatable("neo.music.error.missing");
            } catch (IOException e) {
                error = Component.translatable("neo.music.error.failed", String.valueOf(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            List<Track> tracks = found;
            Component failure = error;
            minecraft.execute(() -> finishSearch(tracks, failure, link));
        }, "neo-music-search");
        thread.setDaemon(true);
        thread.start();
    }

    private void finishSearch(List<Track> tracks, Component error, boolean link) {
        busy = false;
        if (error != null || tracks == null) {
            status = error != null ? error : Component.empty();
            return;
        }
        results = tracks;
        showPlaylist = false;
        viewButton.setMessage(viewLabel());
        scroll = 0;
        status = Component.translatable("neo.music.found", tracks.size());
        if (link && tracks.size() == 1) {
            MusicPlayer.play(tracks.get(0)); // リンクは、候補を選ばせずにそのまま再生する
        }
    }

    private void updateYtDlp() {
        if (busy) {
            return;
        }
        busy = true;
        status = Component.translatable("neo.music.updating");
        Thread thread = new Thread(() -> {
            Component result;
            try {
                result = Component.literal(MusicTools.updateYtDlp());
            } catch (MusicTools.ToolMissingException e) {
                result = Component.translatable("neo.music.error.missing");
            } catch (IOException e) {
                result = Component.translatable("neo.music.error.failed", String.valueOf(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = Component.empty();
            }
            Component text = result;
            minecraft.execute(() -> {
                busy = false;
                status = text;
            });
        }, "neo-music-update");
        thread.setDaemon(true);
        thread.start();
    }

    private Component hudLabel() {
        return Component.translatable("neo.music.hud_label",
                Component.translatable("option.modmenu.music_hud." + ModManagerConfig.MUSIC_HUD.getValue().name().toLowerCase(Locale.ROOT)));
    }

    /** 曲名の HUD の位置を、出さない → 左上 → 右上 → 左下 → 右下 の順に切り替える。 */
    private void cycleHud() {
        MusicHudPosition[] all = MusicHudPosition.values();
        MusicHudPosition next = all[(ModManagerConfig.MUSIC_HUD.getValue().ordinal() + 1) % all.length];
        ModManagerConfig.MUSIC_HUD.setValue(next);
        hudButton.setMessage(hudLabel());
    }

    /** ボタンの表示は、押すと切り替わる先の名前。 */
    private Component viewLabel() {
        return Component.translatable(showPlaylist ? "neo.music.view.results" : "neo.music.view.playlist");
    }

    private List<Track> shown() {
        return showPlaylist ? MusicPlaylist.tracks() : results;
    }

    private void toggleStar(Track track) {
        if (!MusicPlaylist.toggle(track)) {
            status = Component.translatable("neo.music.playlist_full", MusicPlaylist.MAX);
            return;
        }
        minecraft.options.save(); // options.txt の neo_music_playlist 行に保存される (MixinOptions)
        scroll = Mth.clamp(scroll, 0, maxScroll());
    }

    private Component toolsLabel() {
        return Component.translatable(MusicToolInstaller.missing() ? "neo.music.install" : "neo.music.update");
    }

    private void onTools() {
        if (busy) {
            return;
        }
        if (!MusicToolInstaller.missing()) {
            updateYtDlp();
        } else if (MusicToolInstaller.supported()) {
            installTools();
        } else {
            status = Component.translatable("neo.music.error.nosupport");
        }
    }

    /** 見つからない yt-dlp / ffmpeg を取得する (Windows・Linux・Mac)。押したときだけ、別スレッドで通信する。 */
    private void installTools() {
        busy = true;
        status = Component.translatable("neo.music.install.start");
        Thread thread = new Thread(() -> {
            Component result;
            try {
                result = MusicToolInstaller.install(text -> minecraft.execute(() -> status = text));
            } catch (IOException e) {
                result = Component.translatable("neo.music.error.failed", String.valueOf(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result = Component.empty();
            }
            Component text = result;
            minecraft.execute(() -> {
                busy = false;
                status = text;
                MusicToolInstaller.refresh();
            });
        }, "neo-music-install");
        thread.setDaemon(true);
        thread.start();
    }

    private Component pauseLabel() {
        return Component.translatable(MusicPlayer.isPaused() ? "neo.music.resume" : "neo.music.pause");
    }

    private Component autoLabel() {
        return Component.translatable(MusicPlayer.autoNext() ? "neo.music.auto.on" : "neo.music.auto.off");
    }

    // ---- 一覧の計算 ----

    private int visibleRows() {
        return Math.max(1, (listBottom - listTop) / ROW);
    }

    private int maxScroll() {
        return Math.max(0, shown().size() - visibleRows());
    }

    private int textRight() {
        return listRight - SCROLLER_WIDTH - 2;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void removed() {
        minecraft.options.save(); // 音量を options.txt の neo_music_volume 行に保存する (MixinOptions)
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ---- 描画 ----

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        toolsButton.setMessage(toolsLabel());
        pauseButton.setMessage(pauseLabel());
        pauseButton.active = MusicPlayer.state() == MusicPlayer.State.PLAYING;
        g.blitSprite(RenderPipelines.GUI_TEXTURED, PANEL, left, top, panelWidth, panelHeight);
        inset(g, listLeft - 1, listTop - 1, listRight + 1, listBottom + 1);
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        g.text(font, title, left + 8, top + 7, LABEL, false);
        Component line = status;
        if (!line.getString().isEmpty()) {
            String text = clip(line.getString(), panelWidth - 24 - font.width(title));
            g.text(font, text, left + panelWidth - 8 - font.width(text), top + 7, 0xFF707070, false);
        }
        extractList(g, mouseX, mouseY);
        extractScroller(g);
        extractNowPlaying(g);
    }

    private static void inset(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1) {
        g.fill(x0, y0, x1, y1, SLOT_FILL);
        g.fill(x0, y0, x1 - 1, y0 + 1, SLOT_DARK);
        g.fill(x0, y0, x0 + 1, y1 - 1, SLOT_DARK);
        g.fill(x0 + 1, y1 - 1, x1, y1, SLOT_LIGHT);
        g.fill(x1 - 1, y0 + 1, x1, y1, SLOT_LIGHT);
    }

    private void extractList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int x0 = listLeft, x1 = textRight();
        g.enableScissor(x0, listTop, x1, listBottom);
        Track playing = MusicPlayer.current();
        List<Track> list = shown();
        int end = Math.min(list.size(), scroll + visibleRows());
        for (int i = scroll; i < end; i++) {
            Track track = list.get(i);
            int y = listTop + (i - scroll) * ROW;
            boolean hovered = mouseX >= x0 && mouseX < x1 && mouseY >= y && mouseY < y + ROW;
            boolean isPlaying = playing != null && playing.id().equals(track.id());
            if (isPlaying) {
                g.fill(x0, y, x1, y + ROW, 0xFFFFFFFF);
                g.fill(x0 + 1, y + 1, x1 - 1, y + ROW - 1, 0xFF000000);
            } else if (hovered) {
                g.fill(x0, y, x1, y + ROW, 0x80FFFFFF);
            }
            boolean starred = MusicPlaylist.contains(track.id());
            g.text(font, starred ? "\u2605" : "\u2606", x1 - STAR_WIDTH + 1, y + 7, starred ? 0xFFFFD040 : (isPlaying ? 0xFF909090 : 0xFF555555), starred);
            int width = x1 - x0 - 8 - STAR_WIDTH;
            g.text(font, clip(track.title(), width), x0 + 4, y + 3, isPlaying ? 0xFFFFFFFF : 0xFF202020, false);
            String sub = track.channel().isEmpty() ? track.duration() : track.duration().isEmpty() ? track.channel() : track.channel() + "  " + track.duration();
            g.text(font, clip(sub, width), x0 + 4, y + 13, isPlaying ? 0xFFA0A0A0 : 0xFF3F3F7F, false);
        }
        g.disableScissor();
        if (list.isEmpty()) {
            g.centeredText(font, Component.translatable(showPlaylist ? "neo.music.empty_playlist" : "neo.music.empty"), (x0 + x1) / 2, listTop + 6, 0xFFFFFFFF);
        }
    }

    private void extractScroller(GuiGraphicsExtractor g) {
        int x = listRight - SCROLLER_WIDTH;
        g.fill(x - 1, listTop, x, listBottom, SLOT_DARK);
        int track = listBottom - listTop - SCROLLER_HEIGHT;
        int y = listTop + (maxScroll() == 0 ? 0 : track * scroll / maxScroll());
        g.blitSprite(RenderPipelines.GUI_TEXTURED, maxScroll() > 0 ? SCROLLER : SCROLLER_DISABLED, x, y, SCROLLER_WIDTH, SCROLLER_HEIGHT);
    }

    /** 一覧と音量の間に、いまの状態 (読み込み中・再生中の曲・失敗の理由) を 1 行で出す。 */
    private void extractNowPlaying(GuiGraphicsExtractor g) {
        Component text = switch (MusicPlayer.state()) {
            case IDLE -> Component.translatable("neo.music.idle");
            case LOADING -> Component.translatable("neo.music.loading", MusicPlayer.current() == null ? "" : MusicPlayer.current().title());
            case PLAYING -> Component.translatable(MusicPlayer.isPaused() ? "neo.music.paused" : "neo.music.playing", MusicPlayer.current() == null ? "" : MusicPlayer.current().title());
            case ERROR -> MusicPlayer.message();
        };
        int color = MusicPlayer.state() == MusicPlayer.State.ERROR ? 0xFF8B0000 : LABEL;
        g.text(font, clip(text.getString(), panelWidth - 16), left + 8, nowY + 1, color, false);
    }

    private String clip(String text, int maxWidth) {
        if (font.width(text) <= maxWidth) {
            return text;
        }
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("\u2026"))) + "\u2026";
    }

    // ---- 入力 ----

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (searchBox.isFocused() && (event.key() == InputConstants.KEY_RETURN || event.key() == InputConstants.KEY_NUMPADENTER)) {
            submit();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        double mx = event.x(), my = event.y();
        if (my < listTop || my >= listBottom) {
            return false;
        }
        if (mx >= listRight - SCROLLER_WIDTH && mx < listRight) {
            draggingScroller = maxScroll() > 0;
            scrollTo(my);
            return true;
        }
        if (mx < listLeft || mx >= textRight()) {
            return false;
        }
        int index = scroll + (int) ((my - listTop) / ROW);
        List<Track> list = shown();
        if (index < list.size()) {
            if (mx >= textRight() - STAR_WIDTH) {
                toggleStar(list.get(index)); // 右端の星で、再生リストへの出し入れ
            } else {
                MusicPlayer.play(list, index); // クリックした曲から再生する (連続再生が ON なら、続く曲へ進む)
            }
        }
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingScroller) {
            scrollTo(event.y());
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingScroller = false;
        return super.mouseReleased(event);
    }

    private void scrollTo(double mouseY) {
        int track = listBottom - listTop - SCROLLER_HEIGHT;
        if (track > 0) {
            float f = (float) (mouseY - listTop - SCROLLER_HEIGHT / 2.0) / track;
            scroll = Mth.clamp(Math.round(f * maxScroll()), 0, maxScroll());
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseY >= listTop && mouseY < listBottom && scrollY != 0) {
            scroll = Mth.clamp(scroll - (int) Math.signum(scrollY) * 3, 0, maxScroll());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    /** 音量のスライダー (0〜100%)。動かすとすぐ再生中の音に反映し、設定 music_volume にも入れる。 */
    private static final class VolumeSlider extends AbstractSliderButton {
        VolumeSlider(int x, int y, int width) {
            super(x, y, width, 20, Component.empty(), ModManagerConfig.MUSIC_VOLUME.getValue() / 100.0);
            updateMessage();
        }

        private int percent() {
            return (int) Math.round(value * 100.0);
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable("neo.music.volume", percent()));
        }

        @Override
        protected void applyValue() {
            ModManagerConfig.MUSIC_VOLUME.setValue(percent());
            MusicPlayer.setVolume(percent());
        }
    }
}
