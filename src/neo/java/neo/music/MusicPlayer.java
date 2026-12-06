package neo.music;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import neo.menu.config.ModManagerConfig;
import neo.music.MusicTools.Track;
import net.minecraft.network.chat.Component;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;

/**
 * 音楽の再生。外部コマンドの yt-dlp (音声を標準出力へ) → ffmpeg (生の PCM に変換) をつなぎ、
 * 出てくる PCM を、ゲームが開いている OpenAL の文脈に自前の音源 (ソース) を足して流す。
 * 位置なし (相対・減衰なし) で鳴らすので、プレイヤーがどこにいても同じ音量で聞こえる。
 * 再生は専用の別スレッドで行い、ゲームの描画・tick は止めない。ゲームの終了時には外部プロセスも止める。
 * 設定 music が OFF のときは、画面を開かせないので何も起きない (ここは呼ばれない)。
 */
public final class MusicPlayer {
    public enum State { IDLE, LOADING, PLAYING, ERROR }

    private static final int SAMPLE_RATE = 44100;
    /** 1 バッファ = 0.25 秒ぶん (16bit ステレオ = 1 フレーム 4 バイト)。 */
    private static final int CHUNK_BYTES = SAMPLE_RATE / 4 * 4;
    private static final int BUFFER_COUNT = 4;

    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static volatile State state = State.IDLE;
    private static volatile Track current;
    private static volatile Component message = Component.empty();
    private static volatile float volume = 0.3F;
    private static volatile boolean paused;
    private static volatile boolean autoNext = true;
    private static volatile List<Track> queue = List.of();
    private static volatile int queueIndex = -1;
    private static volatile List<Process> processes = List.of();
    private static boolean hookInstalled;

    private MusicPlayer() {}

    public static State state() {
        return state;
    }

    public static Track current() {
        return current;
    }

    /** 失敗したときの説明 (state が ERROR のとき)。 */
    public static Component message() {
        return message;
    }

    public static boolean isPaused() {
        return paused;
    }

    /** 曲が終わったとき、一覧の次の曲を続けて流すか。 */
    public static boolean autoNext() {
        return autoNext;
    }

    public static void setAutoNext(boolean value) {
        autoNext = value;
    }

    /** 一時停止 / 再開。再生中でなければ何もしない。 */
    public static void togglePause() {
        if (state == State.PLAYING) {
            paused = !paused;
        }
    }

    /** 音量 (0〜100 の設定値)。再生中でも次のバッファの切り替えまでに反映される。 */
    public static void setVolume(int percent) {
        volume = Math.max(0, Math.min(100, percent)) / 100.0F;
    }

    /** 1 曲だけ再生する。 */
    public static void play(Track track) {
        play(List.of(track), 0);
    }

    /**
     * 一覧の index 番目から再生を始める (いま鳴っているものは止める)。ゲームのスレッドから呼ぶ。
     * 連続再生が ON なら、曲が最後まで鳴り終えたあと、一覧の次の曲へ進む。
     */
    public static synchronized void play(List<Track> tracks, int index) {
        stop();
        Track track = tracks.get(index);
        queue = List.copyOf(tracks);
        queueIndex = index;
        setVolume(ModManagerConfig.MUSIC_VOLUME.getValue());
        installHook();
        current = track;
        state = State.LOADING;
        message = Component.empty();
        int generation = GENERATION.get();
        Thread thread = new Thread(() -> run(track, generation), "neo-music");
        thread.setDaemon(true);
        thread.start();
    }

    /** 止める。再生していなければ何もしない。 */
    public static synchronized void stop() {
        GENERATION.incrementAndGet();
        destroy(processes);
        processes = List.of();
        current = null;
        paused = false;
        queue = List.of();
        queueIndex = -1;
        state = State.IDLE;
        message = Component.empty();
    }

    /** 曲が鳴り終えたときに呼ぶ。連続再生が ON で、一覧に次の曲があれば続ける (その間に止められていたら何もしない)。 */
    private static synchronized void playNext(int generation) {
        if (!isCurrent(generation) || !autoNext) {
            return;
        }
        List<Track> list = queue;
        int next = queueIndex + 1;
        if (next < list.size()) {
            play(list, next);
        }
    }

    private static void installHook() {
        if (!hookInstalled) {
            hookInstalled = true;
            // ゲームを閉じたときに、yt-dlp / ffmpeg が残らないようにする
            Runtime.getRuntime().addShutdownHook(new Thread(() -> destroy(processes), "neo-music-exit"));
        }
    }

    private static void destroy(List<Process> list) {
        for (Process process : list) {
            process.destroyForcibly();
        }
    }

    private static boolean isCurrent(int generation) {
        return GENERATION.get() == generation;
    }

    private static void run(Track track, int generation) {
        List<Process> pipeline = List.of();
        int source = 0;
        int[] buffers = null;
        Component failure = null;
        boolean finished = false;
        try {
            long context = ALC10.alcGetCurrentContext();
            if (context == 0L) {
                throw new MusicException(Component.translatable("neo.music.error.audio"));
            }

            // 失敗したときに画面へ出す、yt-dlp のエラーの 1 行が化けないよう、文字コードを UTF-8 に固定する (音声には影響しない)
            List<String> ytCommand = MusicTools.command("-f", "bestaudio[ext=webm]/bestaudio",
                    "--no-playlist", "--no-warnings", "-q", "-o", "-", "--", track.url());
            ProcessBuilder yt = new ProcessBuilder(ytCommand);
            ProcessBuilder ffmpeg = new ProcessBuilder(MusicToolInstaller.ffmpeg(), "-nostdin", "-loglevel", "quiet",
                    "-i", "pipe:0", "-vn", "-f", "s16le", "-ar", String.valueOf(SAMPLE_RATE), "-ac", "2", "pipe:1")
                    .redirectError(ProcessBuilder.Redirect.DISCARD);
            try {
                pipeline = ProcessBuilder.startPipeline(List.of(yt, ffmpeg));
            } catch (IOException e) {
                throw new MusicException(Component.translatable("neo.music.error.missing"));
            }
            synchronized (MusicPlayer.class) {
                if (!isCurrent(generation)) {
                    destroy(pipeline);
                    return;
                }
                processes = pipeline;
            }

            // yt-dlp のエラー出力は、音が出なかったときの説明に使うため、最後の 1 行だけ覚えておく
            String[] lastError = {""};
            Process ytProcess = pipeline.get(0);
            Thread drain = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(ytProcess.getErrorStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) {
                            lastError[0] = line.trim();
                        }
                    }
                } catch (IOException ignored) {
                    // 止めたときに切れるのは正常
                }
            }, "neo-music-err");
            drain.setDaemon(true);
            drain.start();

            source = AL10.alGenSources();
            buffers = new int[BUFFER_COUNT];
            AL10.alGenBuffers(buffers);
            AL10.alSourcei(source, AL10.AL_SOURCE_RELATIVE, AL10.AL_TRUE);
            AL10.alSource3f(source, AL10.AL_POSITION, 0.0F, 0.0F, 0.0F);
            AL10.alSourcef(source, AL10.AL_ROLLOFF_FACTOR, 0.0F);
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                throw new MusicException(Component.translatable("neo.music.error.audio"));
            }

            ArrayDeque<Integer> free = new ArrayDeque<>();
            for (int buffer : buffers) {
                free.add(buffer);
            }
            InputStream in = pipeline.get(pipeline.size() - 1).getInputStream();
            byte[] chunk = new byte[CHUNK_BYTES];
            ByteBuffer direct = BufferUtils.createByteBuffer(CHUNK_BYTES);
            boolean eof = false;
            boolean queuedAny = false;
            boolean pausedApplied = false;

            while (isCurrent(generation)) {
                // ゲーム側が音の仕組みを作り直した (F3+S やデバイス変更) と、自前の音源は使えなくなる
                if (ALC10.alcGetCurrentContext() != context) {
                    throw new MusicException(Component.translatable("neo.music.error.reset"));
                }
                if (paused) {
                    if (!pausedApplied) {
                        AL10.alSourcePause(source);
                        pausedApplied = true;
                    }
                    Thread.sleep(50);
                    continue;
                }
                if (pausedApplied) {
                    AL10.alSourcePlay(source);
                    pausedApplied = false;
                }
                int processed = AL10.alGetSourcei(source, AL10.AL_BUFFERS_PROCESSED);
                while (processed-- > 0) {
                    free.add(AL10.alSourceUnqueueBuffers(source));
                }
                AL10.alSourcef(source, AL10.AL_GAIN, volume);

                if (!eof && !free.isEmpty()) {
                    int n = in.readNBytes(chunk, 0, chunk.length);
                    n -= n % 4;
                    if (n <= 0) {
                        eof = true;
                    } else {
                        direct.clear();
                        direct.put(chunk, 0, n).flip();
                        int buffer = free.poll();
                        AL10.alBufferData(buffer, AL10.AL_FORMAT_STEREO16, direct, SAMPLE_RATE);
                        AL10.alSourceQueueBuffers(source, buffer);
                        queuedAny = true;
                        if (n < chunk.length) {
                            eof = true;
                        }
                        if (state == State.LOADING && isCurrent(generation)) {
                            state = State.PLAYING;
                        }
                    }
                }

                int queued = AL10.alGetSourcei(source, AL10.AL_BUFFERS_QUEUED);
                if (queued > 0 && AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) != AL10.AL_PLAYING) {
                    AL10.alSourcePlay(source); // 最初の開始と、読み込みが追いつかず止まったときの再開
                }
                if (eof) {
                    if (!queuedAny) {
                        String detail = lastError[0];
                        String lower = detail.toLowerCase(Locale.ROOT);
                        throw new MusicException(detail.isEmpty()
                                ? Component.translatable("neo.music.error.nodata")
                                : lower.contains("javascript runtime") || lower.contains("deno")
                                ? Component.translatable("neo.music.error.jsruntime")
                                : Component.translatable("neo.music.error.failed", detail));
                    }
                    if (queued == 0) {
                        finished = true; // 最後まで鳴らし終えた
                        break;
                    }
                    Thread.sleep(50);
                } else if (free.isEmpty()) {
                    Thread.sleep(20); // バッファが空くのを待つ
                }
            }
        } catch (MusicException e) {
            failure = e.text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            failure = Component.translatable("neo.music.error.failed", String.valueOf(e.getMessage()));
        } finally {
            release(source, buffers);
            destroy(pipeline);
            synchronized (MusicPlayer.class) {
                if (isCurrent(generation)) {
                    processes = List.of();
                    if (failure != null) {
                        state = State.ERROR;
                        message = failure;
                    } else {
                        state = State.IDLE;
                        current = null;
                    }
                }
            }
        }
        if (finished && failure == null) {
            playNext(generation);
        }
    }

    /** 音源とバッファを片付ける (ゲーム側の音の仕組みが作り直されていても、ここでは落とさない)。 */
    private static void release(int source, int[] buffers) {
        try {
            if (source != 0) {
                AL10.alSourceStop(source);
                AL10.alSourcei(source, AL10.AL_BUFFER, 0);
                AL10.alDeleteSources(source);
            }
            if (buffers != null) {
                AL10.alDeleteBuffers(buffers);
            }
        } catch (RuntimeException ignored) {
            // 音の文脈がすでに無いとき
        }
    }

    /** 画面に出す説明つきの失敗。 */
    private static final class MusicException extends Exception {
        private final transient Component text;

        MusicException(Component text) {
            super(text.getString());
            this.text = text;
        }
    }
}
