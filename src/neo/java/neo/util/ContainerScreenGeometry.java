package neo.util;

/**
 * コンテナ画面 (インベントリなど) の本体の位置と幅。AbstractContainerScreen に、Mixin (neo.mixin.MixinAbstractContainerScreenGeometry) が実装する。
 * インベントリはレシピ本を開くと画面全体が右へずれるので、画面の大きさだけからは位置が決まらない。
 * 使う側は、画面をこの型に代入 (キャスト) して読む (ScreenInternals と同じ作り)。
 */
public interface ContainerScreenGeometry {
    int neo$getLeftPos();

    int neo$getTopPos();

    int neo$getImageWidth();
}
