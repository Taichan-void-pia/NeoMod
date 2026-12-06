package neo.music;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * 音楽機能が呼ぶ外部コマンド (yt-dlp / ffmpeg) の窓口。Java 標準だけで書く。
 * どちらも jar には含めず、使う人が自分で導入して PATH に通したものを呼ぶだけ。
 * 呼ぶのは、使う人が画面で「検索」「リンクを開く」「再生」「更新」を押したときだけ (勝手に実行しない)。
 */
public final class MusicTools {
    /** 受け付けるリンクのホスト (YouTube だけ)。 */
    private static final Set<String> HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be");
    /** 動画 ID の形。ID から URL を組み立てるので、これ以外は捨てる。 */
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{6,32}");
    /**
     * yt-dlp の出力の文字コードを UTF-8 に固定するオプション。付けないと、Windows の日本語環境では cp932 で出力され、
     * 日本語が文字化けし、cp932 に無い文字 (韓国語・ロシア語・記号など) は出力の時点で欠ける (こちらでは直せない)。
     * 文字の出力だけに効くオプションで、音声の取得には影響しない。
     */
    static final List<String> UTF8 = List.of("--encoding", "utf-8");

    /** yt-dlp の出力の 1 行 = ID・タイトル・長さ・チャンネル (タブ区切り)。 */
    private static final String FORMAT = "%(id)s\t%(title)s\t%(duration_string)s\t%(channel,uploader)s";
    private static final int SEARCH_COUNT = 8;
    private static final long TIMEOUT_SECONDS = 30;

    private MusicTools() {}

    /** 候補 1 件。 */
    public record Track(String id, String title, String channel, String duration) {
        public String url() {
            return "https://www.youtube.com/watch?v=" + id;
        }
    }

    /** yt-dlp / ffmpeg が起動できなかった (入っていない・PATH に無い)。 */
    public static final class ToolMissingException extends IOException {
        public ToolMissingException(String tool, Throwable cause) {
            super(tool, cause);
        }
    }

    /** 入力が http(s) で始まるか (リンクとして扱うか、検索語として扱うかの判定)。 */
    public static boolean looksLikeUrl(String input) {
        String s = input.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("https://") || s.startsWith("http://");
    }

    /** YouTube の https リンクならそのまま返す。それ以外 (他のサイト・http・壊れた URL) は null。 */
    public static String youtubeUrl(String input) {
        try {
            URI uri = new URI(input.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || !HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                return null;
            }
            return uri.toString();
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /**
     * 検索語で YouTube を検索し、上位の候補を返す (動画本体は取得しない)。
     * 検索語は固定の接頭辞 "ytsearchN:" の後ろに付けるので、オプションとして解釈されない。
     */
    public static List<Track> search(String query) throws IOException, InterruptedException {
        return parse(run(command("--flat-playlist", "--no-warnings", "--print", FORMAT,
                "ytsearch" + SEARCH_COUNT + ":" + query)));
    }

    /** リンク 1 本の情報 (タイトルなど) を調べる。再生リストのリンクでも、その動画 1 本だけ。 */
    public static List<Track> resolve(String url) throws IOException, InterruptedException {
        return parse(run(command("--no-playlist", "--no-warnings", "--skip-download", "--print", FORMAT, "--", url)));
    }

    /** yt-dlp の自己更新 (yt-dlp -U)。最後の行 (結果の説明) を返す。 */
    public static String updateYtDlp() throws IOException, InterruptedException {
        List<String> lines = run(command("-U"));
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (!lines.get(i).isBlank()) {
                return lines.get(i).trim();
            }
        }
        return "";
    }

    /** yt-dlp を呼ぶコマンド: 実行ファイル + UTF-8 の指定 + 引数。 */
    static List<String> command(String... args) {
        List<String> command = new ArrayList<>();
        command.add(MusicToolInstaller.ytDlp());
        command.addAll(UTF8);
        command.addAll(List.of(args));
        return command;
    }

    private static List<Track> parse(List<String> lines) throws IOException {
        List<Track> tracks = new ArrayList<>();
        String last = "";
        for (String line : lines) {
            String[] p = line.split("\t", -1);
            if (p.length == 4 && ID.matcher(p[0]).matches()) {
                String title = clean(p[1]);
                tracks.add(new Track(p[0], title.isEmpty() ? p[0] : title, clean(p[3]), clean(p[2])));
            } else if (!line.isBlank()) {
                last = line.trim();
            }
        }
        if (tracks.isEmpty()) {
            throw new IOException(last);
        }
        return tracks;
    }

    private static String clean(String value) {
        String v = value.trim();
        return v.equals("NA") ? "" : v;
    }

    /** コマンドを実行し、標準出力と標準エラーを合わせた行を返す。時間がかかりすぎたら止める。 */
    private static List<String> run(List<String> command) throws IOException, InterruptedException {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new ToolMissingException(command.get(0), e);
        }
        try {
            process.getOutputStream().close();
            CompletableFuture<List<String>> output = CompletableFuture.supplyAsync(() -> {
                List<String> lines = new ArrayList<>();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lines.add(line);
                    }
                } catch (IOException ignored) {
                    // 読み取りが途中で切れても、そこまでの行で判断する
                }
                return lines;
            }, task -> {
                Thread thread = new Thread(task, "neo-music-io");
                thread.setDaemon(true);
                thread.start();
            });
            return output.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new IOException("timeout", e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        } finally {
            process.destroyForcibly();
        }
    }
}
