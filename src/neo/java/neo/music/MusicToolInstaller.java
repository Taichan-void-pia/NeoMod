package neo.music;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * 音楽の外部コマンド (yt-dlp / ffmpeg) の置き場と、自動導入。
 *
 * <p>コマンドは、先に {@code <gameDir>/neo/tools/} に導入したものを使い、無ければ PATH から探す。
 * Windows 以外では、ゲームのランチャーから起動すると PATH が短いことがあるので (Mac を Dock から起動したときなど)、
 * Homebrew・MacPorts・{@code ~/.local/bin} などの決まった場所も探す。
 * 導入は、音楽の画面の「導入」ボタンを押したときだけ行う (勝手には通信しない)。取得先は GitHub の Releases (https) に限る。
 * <ul>
 *   <li>yt-dlp: 公式の単体の実行ファイル (Windows x64・ARM64 / Linux x64・arm64 / Mac)。約 24〜40MB。以後の更新は yt-dlp 自身の {@code -U}。</li>
 *   <li>ffmpeg (LGPL / GPL の持ち運び用ビルドから ffmpeg だけを取り出す):
 *     <ul>
 *       <li>Windows x64・Linux x64・arm64: BtbN の FFmpeg-Builds の LGPL 版。同じリリースのチェックサムと照合する。</li>
 *       <li>Windows ARM64・Mac (Intel / Apple Silicon): Jellyfin の jellyfin-ffmpeg の持ち運び用ビルド。
 *           リリースにチェックサムが無いので、取得先を特定のバージョンに固定し、SHA-256 をこのクラスに埋め込んで照合する。</li>
 *     </ul>
 *     tar.xz は Java だけでは展開できないので、システムの {@code tar} を呼ぶ。</li>
 * </ul>
 * どれも、一時ファイルに取得して照合してから置き換え、大きさに上限を設ける。上に当てはまらない環境は対象外 (自分で導入して PATH に通す)。
 * このクラスは、ファイルを書いてよいクラス (P-26) に登録してある。
 */
public final class MusicToolInstaller {
    private static final String YT_DLP_BASE = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
    private static final String FFMPEG_BASE = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/";
    /** jellyfin-ffmpeg は、バージョンを固定する (チェックサムのファイルが無いので、下のハッシュで照合する)。 */
    private static final String JELLYFIN_BASE = "https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v8.1.3-2/";
    private static final String JELLYFIN_WIN_ARM64_SHA256 = "e1e0373cb989440590ce2d124f40988e3165ed338971ae14a97476cd61284785";
    private static final String JELLYFIN_MAC_ARM64_SHA256 = "d898cc819e7c4e9219d6410ddbdaada0838f14bec6ff89e283639915394cb43f";
    private static final String JELLYFIN_MAC_X64_SHA256 = "d394180f1155f84857544a48a99869f5741ccc50c5a1f73d2797429a2b326448";

    private static final long MAX_YT_DLP_BYTES = 200L * 1024 * 1024;
    private static final long MAX_FFMPEG_ARCHIVE_BYTES = 600L * 1024 * 1024;
    private static final long MAX_FFMPEG_EXE_BYTES = 800L * 1024 * 1024;
    private static final long MAX_TEXT_BYTES = 1024 * 1024;

    /** Windows 以外で、PATH のほかに探す場所 (Mac の Homebrew / MacPorts、Linux の個人用・Snap など)。 */
    private static final List<String> EXTRA_DIRS = List.of("/opt/homebrew/bin", "/usr/local/bin", "/opt/local/bin", "/snap/bin");

    /** 導入の要否の判定 (PATH の走査) を毎フレーム繰り返さないための記憶。画面を開いたとき・導入のあとに作り直す。 */
    private static volatile Boolean missing;

    private MusicToolInstaller() {}

    /**
     * ffmpeg の配布物: 取得先の URL、ファイル名、zip か tar.xz か、中の ffmpeg の場所 (末尾の部分)、
     * 照合する SHA-256 (null なら、BtbN のリリースのチェックサムの文書から探す)。
     */
    private record FfmpegAsset(String url, String file, boolean zip, String member, String sha256) {}

    // ---- 環境の判定 ----

    private static String os() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    }

    private static boolean windows() {
        return os().contains("win");
    }

    private static boolean mac() {
        return os().contains("mac");
    }

    private static boolean linux() {
        return os().contains("linux") && !android();
    }

    /** パソコン用の実行ファイルを動かせない環境は、自動導入の対象外にする。 */
    private static boolean android() {
        return System.getenv("ANDROID_ROOT") != null || System.getenv("ANDROID_DATA") != null;
    }

    private static boolean x64() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return arch.equals("amd64") || arch.equals("x86_64");
    }

    private static boolean arm64() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return arch.equals("aarch64") || arch.equals("arm64");
    }

    /** この環境で取得する yt-dlp の配布物の名前。無ければ null (自動導入の対象外)。 */
    private static String ytDlpAsset() {
        if (windows() && x64()) {
            return "yt-dlp.exe";
        }
        if (windows() && arm64()) {
            return "yt-dlp_arm64.exe";
        }
        if (linux() && x64()) {
            return "yt-dlp_linux";
        }
        if (linux() && arm64()) {
            return "yt-dlp_linux_aarch64";
        }
        if (mac()) {
            return "yt-dlp_macos";
        }
        return null;
    }

    /** この環境で取得する ffmpeg の配布物。無ければ null (対象外の環境。自分で導入してもらう)。 */
    private static FfmpegAsset ffmpegAsset() {
        if (windows() && x64()) {
            return btbn("ffmpeg-master-latest-win64-lgpl.zip", true, "bin/ffmpeg.exe");
        }
        if (windows() && arm64()) {
            String file = "jellyfin-ffmpeg_8.1.3-2_portable_winarm64-clang-gpl.zip";
            return new FfmpegAsset(JELLYFIN_BASE + file, file, true, "ffmpeg.exe", JELLYFIN_WIN_ARM64_SHA256);
        }
        if (linux() && x64()) {
            return btbn("ffmpeg-master-latest-linux64-lgpl.tar.xz", false, "bin/ffmpeg");
        }
        if (linux() && arm64()) {
            return btbn("ffmpeg-master-latest-linuxarm64-lgpl.tar.xz", false, "bin/ffmpeg");
        }
        if (mac() && arm64()) {
            String file = "jellyfin-ffmpeg_8.1.3-2_portable_macarm64-gpl.tar.xz";
            return new FfmpegAsset(JELLYFIN_BASE + file, file, false, "ffmpeg", JELLYFIN_MAC_ARM64_SHA256);
        }
        if (mac() && x64()) {
            String file = "jellyfin-ffmpeg_8.1.3-2_portable_mac64-gpl.tar.xz";
            return new FfmpegAsset(JELLYFIN_BASE + file, file, false, "ffmpeg", JELLYFIN_MAC_X64_SHA256);
        }
        return null;
    }

    private static FfmpegAsset btbn(String file, boolean zip, String member) {
        return new FfmpegAsset(FFMPEG_BASE + file, file, zip, member, null);
    }

    /** 自動導入に対応する環境か (yt-dlp だけでも取得できれば true。ffmpeg が対象外の環境では、導入後に案内を出す)。 */
    public static boolean supported() {
        return ytDlpAsset() != null;
    }

    // ---- 置き場と探索 ----

    /** 導入先のフォルダ: {@code <gameDir>/neo/tools}。 */
    public static Path dir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("neo").resolve("tools");
    }

    /** 実行するときの yt-dlp: 見つかったファイルの絶対パス、無ければ名前のまま (起動に失敗して「見つからない」と画面に出る)。 */
    public static String ytDlp() {
        return command("yt-dlp");
    }

    /** 実行するときの ffmpeg (上と同じ)。 */
    public static String ffmpeg() {
        return command("ffmpeg");
    }

    /** yt-dlp か ffmpeg の、どちらかが見つからないか。結果は {@link #refresh()} まで覚えておく。 */
    public static boolean missing() {
        Boolean cached = missing;
        if (cached == null) {
            cached = find("yt-dlp") == null || find("ffmpeg") == null;
            missing = cached;
        }
        return cached;
    }

    /** 見つかる / 見つからないの記憶を捨てる (導入したあと、画面を開いたときに呼ぶ)。 */
    public static void refresh() {
        missing = null;
    }

    private static String command(String name) {
        Path found = find(name);
        return found != null ? found.toString() : name;
    }

    private static String fileName(String name) {
        return windows() ? name + ".exe" : name;
    }

    /** 導入済みのもの → PATH → (Windows 以外は) 決まった場所、の順に探す。プロセスは起動しない。 */
    private static Path find(String name) {
        String file = fileName(name);
        List<String> dirs = new ArrayList<>();
        try {
            dirs.add(dir().toString());
        } catch (RuntimeException e) {
            // ゲームの起動前など。PATH だけで探す
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String entry : path.split(File.pathSeparator)) {
                dirs.add(entry.replace("\"", "").trim());
            }
        }
        if (!windows()) {
            dirs.addAll(EXTRA_DIRS);
            dirs.add(System.getProperty("user.home", "") + "/.local/bin");
        }
        for (String dir : dirs) {
            if (dir.isEmpty()) {
                continue;
            }
            try {
                Path candidate = Path.of(dir).resolve(file);
                if (Files.isRegularFile(candidate) && (windows() || Files.isExecutable(candidate))) {
                    return candidate;
                }
            } catch (InvalidPathException ignored) {
                // 壊れた PATH の項目は読み飛ばす
            }
        }
        return null;
    }

    // ---- 導入 ----

    /**
     * 見つからないほうを導入する。時間がかかるので、ゲームのスレッドでは呼ばない。
     * 経過は status に、そのつど画面に出す文で渡す (呼び出し側がゲームのスレッドへ移す)。
     * 終わったときに画面へ出す文を返す (ffmpeg を自動で入れられない環境では、自分で入れるよう案内する文)。
     */
    public static Component install(Consumer<Component> status) throws IOException, InterruptedException {
        String ytAsset = ytDlpAsset();
        if (ytAsset == null) {
            throw new IOException("unsupported");
        }
        Path dir = dir();
        Files.createDirectories(dir);
        deleteLeftovers(dir);
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL) // GitHub の Releases は別のホストへ転送する
                .connectTimeout(Duration.ofSeconds(15))
                .build();

        if (find("yt-dlp") == null) {
            String hash = hashOf(fetchText(client, YT_DLP_BASE + "SHA2-256SUMS"), ytAsset);
            Path part = Files.createTempFile(dir, "yt-dlp-", ".part");
            try {
                download(client, YT_DLP_BASE + ytAsset, part, hash, MAX_YT_DLP_BYTES, progress(status, "yt-dlp"));
                makeExecutable(part);
                Files.move(part, dir.resolve(fileName("yt-dlp")), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(part);
            }
        }

        if (find("ffmpeg") == null) {
            FfmpegAsset asset = ffmpegAsset();
            if (asset == null) {
                return Component.translatable("neo.music.install.ffmpeg_manual");
            }
            String hash = asset.sha256() != null ? asset.sha256() : hashOf(fetchText(client, FFMPEG_BASE + "checksums.sha256"), asset.file());
            Path archive = Files.createTempFile(dir, "ffmpeg-", ".part");
            Path exe = Files.createTempFile(dir, "ffmpeg-exe-", ".part");
            try {
                download(client, asset.url(), archive, hash, MAX_FFMPEG_ARCHIVE_BYTES, progress(status, "ffmpeg"));
                status.accept(Component.translatable("neo.music.install.extract"));
                if (asset.zip()) {
                    extractFromZip(archive, exe, asset.member());
                } else {
                    extractFromTarXz(archive, exe, asset.member());
                }
                makeExecutable(exe);
                Files.move(exe, dir.resolve(fileName("ffmpeg")), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(archive);
                Files.deleteIfExists(exe);
            }
        }
        return Component.translatable("neo.music.install.done");
    }

    /** Windows 以外では、取得したファイルに実行の権限を付ける。 */
    private static void makeExecutable(Path file) throws IOException {
        if (windows()) {
            return;
        }
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException e) {
            if (!file.toFile().setExecutable(true)) {
                throw new IOException("cannot make executable", e);
            }
        }
    }

    /** 前回の途中で残った一時ファイル (*.part) と展開用のフォルダを消す。 */
    private static void deleteLeftovers(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> {
                String n = f.getFileName().toString();
                return n.endsWith(".part") || n.startsWith("ffmpeg-x-");
            }).toList()) {
                deleteRecursively(file);
            }
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    /** 進み具合の表示。割合が変わったときだけ文を出す (毎バイトは出さない)。 */
    private static ProgressSink progress(Consumer<Component> status, String label) {
        int[] last = {-1};
        return (done, total) -> {
            int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
            if (percent != last[0]) {
                last[0] = percent;
                status.accept(Component.translatable("neo.music.install.progress", label, percent));
            }
        };
    }

    private interface ProgressSink {
        void accept(long done, long total);
    }

    private static String fetchText(HttpClient client, String url) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = client.send(request(url, Duration.ofSeconds(30)), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            byte[] bytes = body.readNBytes((int) MAX_TEXT_BYTES + 1);
            if (bytes.length > MAX_TEXT_BYTES) {
                throw new IOException("too large");
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /** 「ハッシュ  ファイル名」の行から、そのファイルのハッシュを探す。無ければ、検証できないので失敗にする。 */
    private static String hashOf(String sums, String fileName) throws IOException {
        for (String line : sums.split("\\R")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length == 2 && parts[1].replace("*", "").equals(fileName) && parts[0].matches("[0-9a-fA-F]{64}")) {
                return parts[0];
            }
        }
        throw new IOException("checksum not found: " + fileName);
    }

    private static HttpRequest request(String url, Duration timeout) throws IOException {
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IOException("not https: " + url);
        }
        return HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "NeoMods").GET().build();
    }

    private static void download(HttpClient client, String url, Path dest, String sha256, long maxBytes, ProgressSink progress)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> response = client.send(request(url, Duration.ofMinutes(30)), HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            long declared = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (declared > maxBytes) {
                throw new IOException("too large: " + declared);
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (DigestInputStream in = new DigestInputStream(body, digest); OutputStream out = Files.newOutputStream(dest)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException();
                    }
                    count += n;
                    if (count > maxBytes) {
                        throw new IOException("too large");
                    }
                    out.write(buffer, 0, n);
                    progress.accept(count, declared);
                }
            }
            if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(sha256)) {
                throw new IOException("SHA-256 mismatch");
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** アーカイブの中の項目名が、探している場所 (例: bin/ffmpeg, ffmpeg) か。前にフォルダ名が付いていてもよい。 */
    private static boolean isMember(String entryName, String member) {
        String name = entryName.replace('\\', '/').trim();
        return name.equals(member) || name.equals("./" + member) || name.endsWith("/" + member);
    }

    /** zip の中の ffmpeg だけを取り出す (ほかの項目は展開しない。zip の外へ書く心配もない)。 */
    private static void extractFromZip(Path zip, Path target, String memberSuffix) throws IOException {
        try (ZipFile file = new ZipFile(zip.toFile())) {
            ZipEntry found = null;
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && isMember(entry.getName(), memberSuffix)) {
                    found = entry;
                    break;
                }
            }
            if (found == null) {
                throw new IOException("ffmpeg not found in zip");
            }
            long count = 0;
            try (InputStream in = file.getInputStream(found); OutputStream out = Files.newOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    count += n;
                    if (count > MAX_FFMPEG_EXE_BYTES) {
                        throw new IOException("too large");
                    }
                    out.write(buffer, 0, n);
                }
            }
        }
    }

    /**
     * tar.xz の中の ffmpeg だけを取り出す。Java だけでは xz を展開できないので、システムの tar を呼ぶ
     * (Linux の tar も Mac の tar も -J で xz を扱える)。まず一覧から ffmpeg の場所を決め、その 1 項目だけを展開する。
     */
    private static void extractFromTarXz(Path archive, Path target, String memberSuffix) throws IOException, InterruptedException {
        String member = null;
        for (String line : runTar(List.of("tar", "-tJf", archive.toString()))) {
            if (isMember(line, memberSuffix)) {
                member = line.trim();
                break;
            }
        }
        if (member == null || member.startsWith("/") || member.contains("..")) {
            throw new IOException("ffmpeg not found in archive");
        }
        Path work = Files.createTempDirectory(dir(), "ffmpeg-x-");
        try {
            runTar(List.of("tar", "-xJf", archive.toString(), "-C", work.toString(), member));
            Path extracted = work.resolve(member).normalize();
            if (!extracted.startsWith(work) || !Files.isRegularFile(extracted)) {
                throw new IOException("ffmpeg not extracted");
            }
            if (Files.size(extracted) > MAX_FFMPEG_EXE_BYTES) {
                throw new IOException("too large");
            }
            Files.move(extracted, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            deleteRecursively(work);
        }
    }

    private static List<String> runTar(List<String> command) throws IOException, InterruptedException {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
        } catch (IOException e) {
            throw new IOException("tar not found", e);
        }
        try {
            process.getOutputStream().close();
            List<String> lines = new ArrayList<>();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lines.add(line);
                }
            }
            if (!process.waitFor(5, TimeUnit.MINUTES) || process.exitValue() != 0) {
                throw new IOException("tar failed: " + (lines.isEmpty() ? "" : lines.get(lines.size() - 1)));
            }
            return lines;
        } finally {
            process.destroyForcibly();
        }
    }
}
