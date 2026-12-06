package neo.music;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import neo.menu.config.ModManagerConfig;
import neo.music.MusicTools.Track;

/**
 * 音楽の再生リスト (1 本)。ワールドとは関係のない、この人の設定として、バニラの options.txt の
 * {@code neo_music_playlist} 行に置く (サウンドブラウザのお気に入りと同じ。P-22)。
 *
 * <p>設定の集合は並びを持たず「,」区切りで書かれるので、1 曲を
 * {@code 並び順(4桁)~動画ID~曲名(base64url)~チャンネル(base64url)~長さ} という「,」を含まない 1 要素にして、
 * 並び順で並べ直す。曲名・チャンネルは base64url にするので、どんな文字が入っていても壊れない。
 * 要素の形が合わないものは読み飛ばす (options.txt を手で直されても落ちない)。上限は {@link #MAX} 曲。
 */
public final class MusicPlaylist {
    public static final int MAX = 100;

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{6,32}");

    /** 読み込み済みの一覧。設定の集合が入れ替わったら (options.txt の再読み込みなど) 作り直す。 */
    private static Set<String> source;
    private static int sourceSize = -1;
    private static List<Track> tracks = List.of();

    private MusicPlaylist() {}

    public static List<Track> tracks() {
        Set<String> raw = ModManagerConfig.MUSIC_PLAYLIST.getValue();
        if (raw != source || raw.size() != sourceSize) {
            tracks = decode(raw);
            source = raw;
            sourceSize = raw.size();
        }
        return tracks;
    }

    public static boolean contains(String id) {
        for (Track track : tracks()) {
            if (track.id().equals(id)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isFull() {
        return tracks().size() >= MAX;
    }

    /**
     * 入っていれば外し、無ければ末尾に足す。満杯で足せないときだけ false (何も変えない)。
     * 設定への反映だけを行う。options.txt への保存は、呼び出し側が Options#save で行う。
     */
    public static boolean toggle(Track track) {
        List<Track> list = new ArrayList<>(tracks());
        boolean removed = list.removeIf(t -> t.id().equals(track.id()));
        if (!removed) {
            if (list.size() >= MAX) {
                return false;
            }
            list.add(track);
        }
        store(list);
        return true;
    }

    private static void store(List<Track> list) {
        Set<String> encoded = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            encoded.add(encode(i, list.get(i)));
        }
        ModManagerConfig.MUSIC_PLAYLIST.setValue(encoded);
        source = null; // 次の tracks() で読み直す
    }

    private static String encode(int index, Track track) {
        return String.format(Locale.ROOT, "%04d~%s~%s~%s~%s", index, track.id(), b64(track.title()), b64(track.channel()),
                track.duration().replaceAll("[,~\\s]", ""));
    }

    private static List<Track> decode(Set<String> raw) {
        TreeMap<String, Track> ordered = new TreeMap<>();
        for (String entry : raw) {
            String[] p = entry.split("~", -1);
            if (p.length != 5 || !p[0].matches("\\d{4}") || !ID.matcher(p[1]).matches()) {
                continue;
            }
            try {
                ordered.put(p[0] + p[1], new Track(p[1], unb64(p[2]), unb64(p[3]), p[4]));
            } catch (IllegalArgumentException ignored) {
                // 壊れた要素は読み飛ばす
            }
        }
        return List.copyOf(ordered.values());
    }

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String text) {
        return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
    }
}
