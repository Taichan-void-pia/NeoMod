package neo.mixin;

import neo.util.ContainerScreenGeometry;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * コンテナ画面の本体の位置と幅 (leftPos・topPos・imageWidth) を読めるようにする (neo.music.MusicTab が、インベントリの右側面にタブを置くのに使う)。
 */
@Mixin(AbstractContainerScreen.class)
public abstract class MixinAbstractContainerScreenGeometry implements ContainerScreenGeometry {
    @Shadow protected int leftPos;
    @Shadow protected int topPos;
    @Shadow protected int imageWidth;

    @Unique @Override public int neo$getLeftPos() { return this.leftPos; }

    @Unique @Override public int neo$getTopPos() { return this.topPos; }

    @Unique @Override public int neo$getImageWidth() { return this.imageWidth; }
}
