package neo.mixin;

import neo.music.MusicHud;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 音楽: HUD の描画の末尾に、再生中の曲名を足す (本体は neo.music.MusicHud。音楽が OFF のときは何もしない)。
 */
@Mixin(Hud.class)
public abstract class MixinHudMusic {
    @Inject(
        method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V",
        at = @At("TAIL"),
        require = 1
    )
    private void neo$musicHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        MusicHud.render(graphics);
    }
}
