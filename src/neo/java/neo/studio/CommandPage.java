package neo.studio;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * コマンドのページ。長いコマンドを折り返して書け、接続中のサーバーのコマンドの木で 1 文字ごとに検査し、
 * 次に書ける引数の形と候補 (チャット欄の Tab と同じ候補) を一覧で出す。候補をクリックすると入る。
 * 文が空のときは、使えるコマンドの一覧 (= 自分の権限で使えるコマンドの木の根) になる。
 */
final class CommandPage extends Page {
    private static final int HISTORY = 30;
    private static final Deque<String> history = new ArrayDeque<>();

    private String text = "";
    private MultiLineEditBox box;
    private final PickList<Suggestion> suggestions = new PickList<>(false, this::applySuggestion);
    private CompletableFuture<Suggestions> pending;
    private CommandCheck.Result check;
    private final PickList<String> past = new PickList<>(false, s -> setText(s));
    private int infoX, infoY, infoW, infoBottom;

    void setText(String s) {
        text = s.replace('\n', ' ');
        if (box != null) {
            box.setValue(text);
        }
        update();
    }

    @Override
    void init(int x, int y, int w, int h) {
        int sw = Math.max(140, Math.min(220, w * 32 / 100));
        int lw = w - sw - 4;
        int boxH = Math.max(40, h / 3);
        box = screen.widget(MultiLineEditBox.builder().setX(x).setY(y).setShowBackground(true)
                .setPlaceholder(StudioScreen.hint("neo.studio.command.placeholder"))
                .build(font(), lw, boxH, Component.translatable("neo.studio.command")));
        box.setCharacterLimit(Studio.COMMAND_BLOCK_LIMIT);
        box.setValue(text);
        box.setValueListener(v -> {
            String one = v.replace('\n', ' ');
            if (!one.equals(v)) {
                box.setValue(one);
                return;
            }
            text = one;
            update();
        });
        int by = y + boxH + 4;
        int bw = (lw - 8) / 5;
        Button run = screen.widget(Button.builder(Component.translatable("neo.studio.run"), b -> run()).bounds(x, by, bw, 18).build());
        run.setTooltip(Tooltip.create(Component.translatable("neo.studio.run.tip", Studio.CHAT_LIMIT)));
        screen.widget(Button.builder(Component.translatable("neo.studio.copy"), b -> {
            Studio.copy("/" + Studio.stripSlash(text));
            screen.notice(Component.translatable("neo.studio.copied"));
        }).bounds(x + bw + 2, by, bw, 18).build());
        screen.widget(Button.builder(Component.translatable("neo.studio.paste"), b -> setText(Studio.mc().keyboardHandler.getClipboard()))
                .bounds(x + (bw + 2) * 2, by, bw, 18).build());
        Button block = screen.widget(Button.builder(Component.translatable("neo.studio.command_block"), b -> commandBlock()).bounds(x + (bw + 2) * 3, by, bw, 18).build());
        block.setTooltip(Tooltip.create(Component.translatable("neo.studio.command_block.tip")));
        screen.widget(Button.builder(Component.translatable("neo.studio.clear"), b -> setText("")).bounds(x + (bw + 2) * 4, by, lw - (bw + 2) * 4, 18).build());

        infoX = x;
        infoY = by + 24;
        infoW = lw;
        int histH = Math.min(90, (y + h - infoY) / 2);
        infoBottom = y + h - histH - 12;
        past.bounds(x, y + h - histH, lw, histH);
        refreshHistory();

        sx = x + lw + 4;
        sy = y + 1;
        suggestions.bounds(x + lw + 4, y + 12, sw, h - 12);
        update();
    }

    private void update() {
        check = CommandCheck.check(text);
        String s = Studio.stripSlash(text);
        if (pending != null) {
            pending.cancel(false);
        }
        CompletableFuture<Suggestions> f = CommandCheck.suggest(s);
        pending = f;
        f.thenAcceptAsync(sug -> {
            if (pending != f) return;
            List<PickList.Entry<Suggestion>> entries = new ArrayList<>();
            for (Suggestion sg : sug.getList()) {
                String tip = sg.getTooltip() != null ? sg.getTooltip().getString() : null;
                entries.add(new PickList.Entry<>(sg, sg.getText(), tip, null));
            }
            suggestions.setEntries(entries);
        }, Studio.mc());
    }

    private void applySuggestion(Suggestion sg) {
        String s = Studio.stripSlash(text);
        String applied = sg.apply(s);
        boolean slash = text.strip().startsWith("/");
        setText((slash ? "/" : "") + applied + (applied.endsWith(" ") ? "" : " "));
        if (box != null) {
            box.setFocused(true);
        }
    }

    private void run() {
        String s = Studio.stripSlash(text);
        if (Studio.run(s)) {
            remember(s);
            screen.notice(Component.translatable("neo.studio.sent"));
        } else {
            screen.notice(Component.translatable("neo.studio.too_long", Studio.CHAT_LIMIT));
        }
    }

    private void commandBlock() {
        String s = Studio.stripSlash(text);
        if (s.isEmpty()) return;
        remember(s);
        if (Studio.isCreative()) {
            Studio.commandBlock(s).ifPresent(stack -> {
                if (Studio.putInHand(stack)) screen.notice(Component.translatable("neo.studio.command_block.done"));
            });
        } else if (!Studio.run(Studio.commandBlockGive(s))) {
            screen.notice(Component.translatable("neo.studio.too_long", Studio.CHAT_LIMIT));
        }
    }

    private void remember(String s) {
        history.remove(s);
        history.addFirst(s);
        while (history.size() > HISTORY) history.removeLast();
        refreshHistory();
    }

    private void refreshHistory() {
        List<PickList.Entry<String>> entries = new ArrayList<>();
        for (String s : history) entries.add(new PickList.Entry<>(s, s, null, null));
        past.setEntries(entries);
    }

    @Override
    boolean usesCommandBar() {
        return false;
    }

    @Override
    void extract(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int y = infoY;
        String s = Studio.stripSlash(text);
        String len = s.length() + " / " + Studio.CHAT_LIMIT + "  (" + Component.translatable("neo.studio.command.block_limit", Studio.COMMAND_BLOCK_LIMIT).getString() + ")";
        g.text(font(), len, infoX + infoW - font().width(len), y, s.length() > Studio.CHAT_LIMIT ? 0xFFB02020 : 0xFF606060, false);
        if (check != null && check.state() != CommandCheck.State.EMPTY) {
            int color = switch (check.state()) {
                case OK -> 0xFF206020;
                case INCOMPLETE -> 0xFF806000;
                default -> 0xFFB02020;
            };
            String mark = check.state() == CommandCheck.State.OK ? "✔ " : check.state() == CommandCheck.State.INCOMPLETE ? "… " : "✖ ";
            y += 11;
            y += screen.paragraph(g, List.of(mark + check.message()), infoX, y, infoW, color, infoBottom);
            if (!check.usage().isEmpty()) {
                y += 3;
                screen.label(g, Component.translatable("neo.studio.command.usage"), infoX, y);
                y += 11;
                List<String> lines = new ArrayList<>();
                String head = s.contains(" ") ? s.substring(0, s.lastIndexOf(' ')) : "";
                for (String u : check.usage()) lines.add((head.isEmpty() ? "" : "… ") + u);
                screen.paragraph(g, lines, infoX + 4, y, infoW - 4, 0xFF303080, infoBottom);
            }
        } else {
            screen.paragraph(g, List.of(Component.translatable("neo.studio.command.help").getString()), infoX, y + 11, infoW, 0xFF505050, infoBottom);
        }
        screen.label(g, Component.translatable("neo.studio.command.suggestions", suggestions.shown().size()), suggestionsX(), infoYTop());
        suggestions.extract(g, font(), mouseX, mouseY);
        screen.label(g, Component.translatable("neo.studio.command.history"), infoX, infoBottom + 2);
        past.extract(g, font(), mouseX, mouseY);
    }

    private int sx, sy;

    private int suggestionsX() {
        return sx;
    }

    private int infoYTop() {
        return sy;
    }

    @Override
    void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY) {}

    @Override
    boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return suggestions.mouseClicked(event, doubleClick) || past.mouseClicked(event, doubleClick);
    }

    @Override
    boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        return suggestions.mouseScrolled(mouseX, mouseY, amount) || past.mouseScrolled(mouseX, mouseY, amount);
    }

    @Override
    boolean keyPressed(KeyEvent event) {
        // Tab で一番上の候補を入れる (チャット欄と同じ)
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_TAB && box != null && box.isFocused() && !suggestions.shown().isEmpty()) {
            applySuggestion(suggestions.shown().get(0).value());
            return true;
        }
        if (event.key() == com.mojang.blaze3d.platform.InputConstants.KEY_RETURN && box != null && box.isFocused() && !event.hasShiftDown()) {
            run();
            return true;
        }
        return false;
    }
}
