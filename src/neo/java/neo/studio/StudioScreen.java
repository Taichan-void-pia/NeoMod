package neo.studio;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import neo.util.SideTab;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * コマンドヘルパーの画面。上のタブでページ (アイテム・エンティティ・ブロック・テキスト・コマンド・データパック) を切り替え、
 * 下のコマンド欄に、ページで組み立てたコマンドを出す (そのまま書き換え・検査・実行・コピー・コマンドブロック化ができる)。
 * 各ページの内容はゲームの起動中は残る (画面を閉じても消えない)。
 */
public final class StudioScreen extends Screen {
    enum Tab {
        ITEM(ItemPage::new), ENTITY(EntityPage::new), BLOCK(BlockPage::new), TEXT(TextPage::new), COMMAND(CommandPage::new), DATAPACK(DatapackPage::new);

        final Supplier<Page> factory;

        Tab(Supplier<Page> factory) {
            this.factory = factory;
        }
    }

    private static final Identifier PANEL = Identifier.withDefaultNamespace("popup/background");
    static final int LABEL = 0xFF404040;
    private static final Map<Tab, Page> PAGES = new EnumMap<>(Tab.class);
    private static Tab current = Tab.ITEM;

    private final Screen parent;
    private Page page;
    private int left, top, panelWidth, panelHeight;
    private int barY;
    private EditBox commandBox;
    private Button runButton, blockButton;
    private CommandCheck.Result check;
    private String notice;
    private int noticeTicks;
    private boolean settingCommand;

    public StudioScreen(Screen parent) {
        super(Component.translatable("neo.studio.title"));
        this.parent = parent;
    }

    Font font() {
        return font;
    }

    <T extends GuiEventListener & Renderable & NarratableEntry> T widget(T widget) {
        return addRenderableWidget(widget);
    }

    @Override
    protected void init() {
        panelWidth = Math.max(300, width - 8 - (SideTab.WIDTH - SideTab.OVERLAP) * 2);
        panelHeight = Math.max(200, height - 8);
        left = (width - panelWidth) / 2;
        top = (height - panelHeight) / 2;
        int x = left + 7, inner = panelWidth - 14;

        // タブ
        Tab[] tabs = Tab.values();
        int tw = (inner - (tabs.length - 1) * 2) / tabs.length;
        for (int i = 0; i < tabs.length; i++) {
            Tab t = tabs[i];
            int bx = x + i * (tw + 2);
            Button b = widget(Button.builder(Component.translatable("neo.studio.tab." + t.name().toLowerCase(java.util.Locale.ROOT)), btn -> switchTo(t))
                    .bounds(bx, top + 17, i == tabs.length - 1 ? x + inner - bx : tw, 20).build());
            b.active = t != current;
        }

        page = PAGES.computeIfAbsent(current, t -> t.factory.get());
        page.screen = this;
        boolean bar = page.usesCommandBar();
        int bodyTop = top + 41;
        int bodyBottom = bar ? top + panelHeight - 50 : top + panelHeight - 7;
        barY = top + panelHeight - 46;
        if (bar) {
            commandBox = widget(new EditBox(font, x + 1, barY + 11, inner - 2, 16, Component.translatable("neo.studio.command")));
            commandBox.setMaxLength(Studio.COMMAND_BLOCK_LIMIT);
            commandBox.setResponder(text -> {
                if (!settingCommand) {
                    check = CommandCheck.check(text);
                    updateBarButtons();
                }
            });
            int bw = (inner - 8) / 5;
            int by = barY + 29;
            runButton = widget(Button.builder(Component.translatable("neo.studio.run"), b -> runCommand()).bounds(x, by, bw, 18).build());
            runButton.setTooltip(Tooltip.create(Component.translatable("neo.studio.run.tip", Studio.CHAT_LIMIT)));
            widget(Button.builder(Component.translatable("neo.studio.copy"), b -> copyCommand(true)).bounds(x + (bw + 2), by, bw, 18).build());
            widget(Button.builder(Component.translatable("neo.studio.copy_no_slash"), b -> copyCommand(false)).bounds(x + (bw + 2) * 2, by, bw, 18).build());
            blockButton = widget(Button.builder(Component.translatable("neo.studio.command_block"), b -> giveCommandBlock()).bounds(x + (bw + 2) * 3, by, bw, 18).build());
            blockButton.setTooltip(Tooltip.create(Component.translatable("neo.studio.command_block.tip")));
            widget(Button.builder(Component.translatable("neo.studio.edit_command"), b -> openInCommandTab()).bounds(x + (bw + 2) * 4, by, inner - (bw + 2) * 4, 18).build());
        } else {
            commandBox = null;
        }
        page.init(x, bodyTop, inner, bodyBottom - bodyTop);
        if (bar) {
            refreshCommand();
        }
        widget(new SideTab(left + panelWidth - SideTab.OVERLAP, top + 6, Studio.icon(), Component.translatable("neo.studio.tab"), true, false, this::onClose));
    }

    void rebuild() {
        rebuildWidgets();
    }

    private void switchTo(Tab tab) {
        current = tab;
        rebuildWidgets();
    }

    /** ページの組み立てたコマンドを下の欄に出し直す。 */
    void refreshCommand() {
        if (commandBox == null || page == null) {
            return;
        }
        String command = page.command();
        settingCommand = true;
        commandBox.setValue(command == null ? "" : command);
        commandBox.moveCursorToStart(false);
        settingCommand = false;
        check = CommandCheck.check(commandBox.getValue());
        updateBarButtons();
    }

    String currentCommand() {
        return commandBox == null ? "" : commandBox.getValue();
    }

    private void updateBarButtons() {
        if (commandBox == null) {
            return;
        }
        String s = Studio.stripSlash(commandBox.getValue());
        runButton.active = !s.isEmpty() && s.length() <= Studio.CHAT_LIMIT;
        blockButton.active = !s.isEmpty() && (Studio.isCreative() || Studio.commandBlockGive(s).length() <= Studio.CHAT_LIMIT);
    }

    void notice(Component text) {
        notice = text.getString();
        noticeTicks = 60;
    }

    void runCommand() {
        String s = currentCommand();
        if (Studio.run(s)) {
            notice(Component.translatable("neo.studio.sent"));
        } else {
            notice(Component.translatable("neo.studio.too_long", Studio.CHAT_LIMIT));
        }
    }

    private void copyCommand(boolean slash) {
        String s = Studio.stripSlash(currentCommand());
        Studio.copy(slash ? "/" + s : s);
        notice(Component.translatable("neo.studio.copied"));
    }

    private void giveCommandBlock() {
        String s = currentCommand();
        if (Studio.isCreative()) {
            Studio.commandBlock(s).ifPresent(stack -> {
                if (Studio.putInHand(stack)) {
                    notice(Component.translatable("neo.studio.command_block.done"));
                }
            });
        } else if (Studio.run(Studio.commandBlockGive(s))) {
            notice(Component.translatable("neo.studio.sent"));
        }
    }

    private void openInCommandTab() {
        String s = currentCommand();
        CommandPage cp = (CommandPage) PAGES.computeIfAbsent(Tab.COMMAND, t -> t.factory.get());
        cp.setText(Studio.stripSlash(s));
        switchTo(Tab.COMMAND);
    }

    /** コマンドのページを開いて、指定の文を入れる (他のページから)。 */
    void openCommand(String command) {
        CommandPage cp = (CommandPage) PAGES.computeIfAbsent(Tab.COMMAND, t -> t.factory.get());
        cp.setText(Studio.stripSlash(command));
        switchTo(Tab.COMMAND);
    }

    @Override
    public void tick() {
        if (noticeTicks > 0 && --noticeTicks == 0) {
            notice = null;
        }
        if (page != null) {
            page.tick();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public void removed() {
        if (page != null) {
            page.removed();
        }
    }

    // ---- 描画 ----

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.blitSprite(RenderPipelines.GUI_TEXTURED, PANEL, left, top, panelWidth, panelHeight);
        g.text(font, title, left + 8, top + 6, LABEL, false);
        String version = net.minecraft.SharedConstants.getCurrentVersion().name();
        Component scope = Component.translatable(Studio.hasFullRegistries() ? "neo.studio.scope.full" : "neo.studio.scope.client", version);
        g.text(font, scope, left + panelWidth - 8 - font.width(scope), top + 6, 0xFF707070, false);
        if (page != null) {
            page.extractBackground(g, mouseX, mouseY);
        }
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        if (page != null) {
            page.extract(g, mouseX, mouseY);
        }
        if (commandBox != null) {
            extractBar(g);
        }
    }

    private void extractBar(GuiGraphicsExtractor g) {
        int x = left + 8;
        String s = Studio.stripSlash(commandBox.getValue());
        String len = s.length() + " / " + Studio.CHAT_LIMIT;
        int lenColor = s.length() > Studio.CHAT_LIMIT ? 0xFFB02020 : 0xFF606060;
        int right = left + panelWidth - 8;
        g.text(font, len, right - font.width(len), barY + 1, lenColor, false);
        String line;
        int color;
        if (notice != null) {
            line = notice;
            color = 0xFF206020;
        } else if (check == null || check.state() == CommandCheck.State.EMPTY) {
            line = Component.translatable("neo.studio.command").getString();
            color = LABEL;
        } else {
            line = switch (check.state()) {
                case OK -> "✔ " + check.message();
                case INCOMPLETE -> "… " + check.message();
                default -> "✖ " + check.message();
            };
            color = switch (check.state()) {
                case OK -> 0xFF206020;
                case INCOMPLETE -> 0xFF806000;
                default -> 0xFFB02020;
            };
        }
        g.text(font, clip(font, line, right - font.width(len) - 6 - x), x, barY + 1, color, false);
    }

    /** 文字列を幅に収める (入りきらないときは末尾を「…」)。 */
    static String clip(Font font, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }

    /** パネルの上の見出し (暗い灰色)。 */
    void label(GuiGraphicsExtractor g, Component text, int x, int y) {
        g.text(font, text, x, y, LABEL, false);
    }

    /** 複数行の説明を幅で折り返して描く。描いた高さを返す。 */
    int paragraph(GuiGraphicsExtractor g, List<String> lines, int x, int y, int w, int color, int maxY) {
        int yy = y;
        for (String line : lines) {
            for (var seq : font.split(Component.literal(line), w)) {
                if (yy + 9 > maxY) {
                    return yy - y;
                }
                g.text(font, seq, x, yy, color, false);
                yy += 10;
            }
        }
        return yy - y;
    }

    // ---- 入力 ----

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        return page != null && page.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (page != null && page.mouseScrolled(mouseX, mouseY, scrollY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (page != null && page.keyPressed(event)) {
            return true;
        }
        return super.keyPressed(event);
    }

    static Component hint(String key) {
        return Component.translatable(key).withStyle(ChatFormatting.DARK_GRAY);
    }
}
