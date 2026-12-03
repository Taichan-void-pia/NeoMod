package neo.studio;

import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import java.util.Optional;
import neo.event.NeoClientEvents;
import neo.menu.config.ModManagerConfig;
import neo.util.ScreenWidgets;
import neo.util.SideTab;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * コマンドヘルパー (MCStacker / misode の代わりになるゲーム内のコマンド・NBT・データパックの編集画面)。
 * クリエイティブインベントリの右側面のタブ (サウンドブラウザのタブの下) から開く。設定 command_studio が OFF のときは、クリエイティブ画面を開いたときに
 * 設定を 1 回引いて何もしない (タブを作らない)。毎フレーム・毎 tick の処理は持たない (画面を開いている間だけ動く)。
 */
public final class Studio {
    /** チャット欄と同じ上限 (26.3 の ChatScreen: EditBox#setMaxLength(256))。これより長いコマンドはチャットからは送らない。 */
    public static final int CHAT_LIMIT = 256;
    /** コマンドブロックの上限 (BaseCommandBlock の Command の最大長)。 */
    public static final int COMMAND_BLOCK_LIMIT = 32500;

    private Studio() {}

    public static void init() {
        NeoClientEvents.registerAfterScreenInit(Studio::afterScreenInit);
    }

    private static void afterScreenInit(Minecraft client, Screen screen, int width, int height) {
        if (!(screen instanceof CreativeModeInventoryScreen) || !ModManagerConfig.COMMAND_STUDIO.getValue()) {
            return;
        }
        // 右側面の上から並べる。サウンドブラウザのタブがあれば、その下
        int index = ModManagerConfig.SOUND_BROWSER.getValue() ? 1 : 0;
        ScreenWidgets.getWidgets(screen).add(new SideTab(SideTab.creativeRightX(width), SideTab.creativeRightY(height, index), icon(),
                Component.translatable("neo.studio.tab"), false, false, () -> client.gui.setScreen(new StudioScreen(screen))));
    }

    /** タブのアイコン。MOD の初期化はアイテムの登録より前なので、画面を作る時に作る (クラスの初期化で作らない)。 */
    static ItemStack icon() {
        return new ItemStack(Items.COMMAND_BLOCK);
    }

    static Minecraft mc() {
        return Minecraft.getInstance();
    }

    /** シングル (統合サーバー) のときだけ、そのサーバー。 */
    static IntegratedServer server() {
        return mc().getSingleplayerServer();
    }

    /**
     * コーデックの読み書きに使うレジストリ。シングルではサーバーの全レジストリ (ワールド生成・ルートテーブルなどを含む)、
     * マルチではクライアントに同期されたレジストリだけ (ワールド生成などは参照できない)。
     */
    static HolderLookup.Provider lookup() {
        IntegratedServer server = server();
        if (server != null) {
            return server.reloadableRegistries().lookup();
        }
        ClientPacketListener connection = mc().getConnection();
        if (connection != null) {
            return connection.registryAccess();
        }
        return mc().level.registryAccess();
    }

    static boolean hasFullRegistries() {
        return server() != null;
    }

    static <T> RegistryOps<T> ops(DynamicOps<T> ops) {
        return RegistryOps.create(ops, lookup());
    }

    static RegistryOps<Tag> nbtOps() {
        return ops(NbtOps.INSTANCE);
    }

    /** DataResult のエラー文 (無ければ null)。 */
    static String error(DataResult<?> result) {
        return result.error().map(e -> e.message()).orElse(null);
    }

    static void copy(String text) {
        mc().keyboardHandler.setClipboard(text);
    }

    static String stripSlash(String command) {
        String s = command.strip();
        return s.startsWith("/") ? s.substring(1) : s;
    }

    /**
     * コマンドとしてサーバーへ送る (チャット欄から打つのと同じ。権限の判定はサーバーが行う)。
     * チャット欄の上限より長いときは送らずに false。
     */
    static boolean run(String command) {
        String s = stripSlash(command);
        ClientPacketListener connection = mc().getConnection();
        if (s.isEmpty() || s.length() > CHAT_LIMIT || connection == null) {
            return false;
        }
        connection.sendCommand(s);
        return true;
    }

    static boolean isCreative() {
        return mc().player != null && mc().player.hasInfiniteMaterials();
    }

    /** クリエイティブのときだけ、選択中のホットバーの枠にアイテムを置く (バニラのクリエイティブのアイテム取り出しと同じパケット)。 */
    static boolean putInHand(ItemStack stack) {
        var player = mc().player;
        if (player == null || mc().gameMode == null || !isCreative()) {
            return false;
        }
        int slot = player.getInventory().getSelectedSlot();
        player.getInventory().setItem(slot, stack);
        mc().gameMode.handleCreativeModeItemAdd(stack, 36 + slot);
        return true;
    }

    /** { id, count, components } (ItemStack.CODEC の形) からアイテムを作る。失敗したらエラー文。 */
    static DataResult<ItemStack> stackFromTag(Tag tag) {
        return ItemStack.CODEC.parse(nbtOps(), tag);
    }

    /** コマンドを入れたコマンドブロックのアイテム (block_entity_data に Command)。 */
    static Optional<ItemStack> commandBlock(String command) {
        CompoundTag data = new CompoundTag();
        data.putString("id", "minecraft:command_block");
        data.putString("Command", stripSlash(command));
        CompoundTag components = new CompoundTag();
        components.put("minecraft:block_entity_data", data);
        CompoundTag item = new CompoundTag();
        item.putString("id", "minecraft:command_block");
        item.putInt("count", 1);
        item.put("components", components);
        return stackFromTag(item).result();
    }

    /** /give で同じコマンドブロックを渡すコマンド。 */
    static String commandBlockGive(String command) {
        return "give @s minecraft:command_block[block_entity_data={id:\"minecraft:command_block\",Command:"
                + StringTag.quoteAndEscape(stripSlash(command)) + "}]";
    }

    /** 名前空間 minecraft: を省いた ID (コマンドを短くする)。 */
    static String shortId(String id) {
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }
}
