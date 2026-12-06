package neo.menu.config;

/**
 * 音楽の曲名 (HUD) を出す位置。OFF なら出さない。
 * 設定 (ModManagerConfig) が参照するので、パッケージの循環を避けるため neo.menu.config に置く。
 */
public enum MusicHudPosition {
    OFF,
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}
