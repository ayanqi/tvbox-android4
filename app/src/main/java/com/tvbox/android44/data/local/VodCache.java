package com.tvbox.android44.data.local;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.offline.Downloader;
import com.google.android.exoplayer2.offline.ProgressiveDownloader;
import com.google.android.exoplayer2.source.hls.offline.HlsDownloader;
import com.google.android.exoplayer2.source.hls.playlist.HlsMediaPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsMultivariantPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylist;
import com.google.android.exoplayer2.source.hls.playlist.HlsPlaylistParser;
import com.google.android.exoplayer2.upstream.DataSink;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.ParsingLoadable;
import com.google.android.exoplayer2.upstream.cache.CacheDataSink;
import com.google.android.exoplayer2.upstream.cache.CacheDataSource;
import com.google.android.exoplayer2.upstream.cache.CacheSpan;
import com.google.android.exoplayer2.upstream.cache.LeastRecentlyUsedCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.NoOpCacheEvictor;
import com.google.android.exoplayer2.upstream.cache.SimpleCache;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.feature.cache.VodCacheService;
import com.tvbox.android44.feature.player.OkHttpDataSource;

import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** User-selected downloads have a separate, non-evicting cache from ordinary playback. */
@SuppressWarnings("deprecation")
public final class VodCache {
    public static final long MIB = 1024L * 1024L;
    public static final long[] LIMITS = {512 * MIB, 1024 * MIB, 2048 * MIB, 5120 * MIB};
    private static final long ROLLING_LIMIT = 32 * MIB;
    private static final long FREE_RESERVE = 32 * MIB;
    public enum State { QUEUED, DOWNLOADING, PAUSED, COMPLETE, FAILED, REMOVING }

    public static final class Task {
        public String id;
        public WatchHistoryItem media;
        public State state;
        public long bytes;
        public long total = -1;
        public int percent = -1;
        public boolean hls;
        public String message;

        public Task() {}

        Task(Task other) {
            id = other.id; media = new WatchHistoryItem(other.media); state = other.state;
            bytes = other.bytes; total = other.total; percent = other.percent;
            hls = other.hls; message = other.message;
        }
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final Gson gson = new Gson();
    private final Map<String, Task> tasks = new LinkedHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Runnable> listeners = new ArrayList<>();
    private final File root;
    private SimpleCache downloads;
    private SimpleCache rolling;
    private volatile long limit;
    private volatile boolean wifiOnly;
    private volatile String activeId;
    private volatile Downloader activeDownloader;
    private volatile boolean pumpScheduled;

    public VodCache(Context context) {
        this.context = context.getApplicationContext();
        prefs = this.context.getSharedPreferences("vod_cache", Context.MODE_PRIVATE);
        limit = prefs.getLong("limit", LIMITS[1]);
        wifiOnly = prefs.getBoolean("wifi_only", false);

        // App-private files remain available on API 16 without a storage permission prompt.
        root = new File(this.context.getFilesDir(), "vod");
        try {
            List<Task> saved = gson.fromJson(prefs.getString("tasks", "[]"),
                    new TypeToken<List<Task>>() {}.getType());
            if (saved != null) for (Task task : saved) {
                if (task == null || task.media == null || task.id == null || task.state == null) continue;
                if (task.state == State.QUEUED || task.state == State.DOWNLOADING) {
                    task.state = State.PAUSED;
                    task.message = "上次下载已中断";
                }
                tasks.put(task.id, task);
            }
        } catch (RuntimeException ignored) {
            // An unreadable metadata record cannot be used as an offline playback entry.
        }
        worker.execute(this::reconcile);
    }

    public static String id(WatchHistoryItem item) {
        // The media address identifies the actual line even when the provider reorders episodes.
        String key = item.apiLineId + "\n" + item.movieId + "\n" + item.lineId + "\n" + item.episodeUrl;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 15, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean supportedAddress(String url) {
        return url != null && okhttp3.HttpUrl.parse(url) != null;
    }

    public synchronized Task find(WatchHistoryItem item) {
        Task task = tasks.get(id(item));
        return task == null ? null : new Task(task);
    }

    public synchronized List<Task> snapshot() {
        List<Task> result = new ArrayList<>();
        for (Task task : tasks.values()) result.add(new Task(task));
        return result;
    }

    public long limit() { return limit; }
    public boolean wifiOnly() { return wifiOnly; }
    public synchronized long usedBytes() {
        long used = rolling == null ? 0 : rolling.getCacheSpace();
        for (Task task : tasks.values()) used += Math.max(0, task.bytes);
        return used;
    }

    public void setLimit(long bytes) {
        limit = bytes;
        prefs.edit().putLong("limit", bytes).apply();
        changed();
    }

    public void setWifiOnly(boolean value) {
        wifiOnly = value;
        prefs.edit().putBoolean("wifi_only", value).apply();
        changed();
    }

    public synchronized void addListener(Runnable listener) { listeners.add(listener); }
    public synchronized void removeListener(Runnable listener) { listeners.remove(listener); }

    private void changed() {
        main.post(() -> {
            List<Runnable> copy;
            synchronized (VodCache.this) { copy = new ArrayList<>(listeners); }
            for (Runnable listener : copy) listener.run();
        });
    }

    private synchronized void persist() {
        prefs.edit().putString("tasks", gson.toJson(new ArrayList<>(tasks.values()))).apply();
    }

    public void enqueue(List<WatchHistoryItem> items) {
        synchronized (this) {
            for (WatchHistoryItem item : items) {
                if (!supportedAddress(item.episodeUrl)) continue;
                String id = id(item);
                if (tasks.containsKey(id)) continue;
                Task task = new Task();
                task.id = id;
                task.media = new WatchHistoryItem(item);
                task.state = State.QUEUED;
                tasks.put(id, task);
            }
            persist();
        }
        changed();
        startService();
    }

    public void resume(String id) {
        synchronized (this) {
            Task task = tasks.get(id);
            if (task == null || (task.state != State.PAUSED && task.state != State.FAILED)) return;
            task.state = State.QUEUED;
            task.message = null;
            persist();
        }
        changed();
        startService();
    }

    public void pause(String id) {
        synchronized (this) {
            Task task = tasks.get(id);
            if (task == null || (task.state != State.DOWNLOADING && task.state != State.QUEUED)) return;
            task.state = State.PAUSED;
            task.message = null;
            persist();
        }
        cancelActive(id);
        changed();
    }

    public void remove(String id) {
        synchronized (this) {
            Task task = tasks.get(id);
            if (task == null || task.state == State.REMOVING) return;
            task.state = State.REMOVING;
            persist();
        }
        cancelActive(id);
        changed();
        worker.execute(() -> removeOnWorker(id));
    }

    private void cancelActive(String id) {
        Downloader downloader = activeDownloader;
        if (id.equals(activeId) && downloader != null) downloader.cancel();
    }

    public synchronized boolean isActive() {
        if (activeId != null) return true;
        for (Task task : tasks.values()) if (task.state == State.QUEUED) return true;
        return false;
    }

    private void startService() {
        if (!isActive()) return;
        try {
            if (context.startService(new Intent(context, VodCacheService.class)) == null) serviceUnavailable();
        } catch (RuntimeException error) {
            serviceUnavailable();
        }
    }

    public synchronized void serviceUnavailable() {
        for (Task task : tasks.values()) {
            if (task.state == State.QUEUED || task.state == State.DOWNLOADING) {
                task.state = State.PAUSED;
                task.message = "后台下载服务无法启动";
            }
        }
        if (activeId != null) cancelActive(activeId);
        persist();
        changed();
    }

    public synchronized void startTransfer() {
        if (pumpScheduled) return;
        pumpScheduled = true;
        worker.execute(this::pump);
    }

    private void pump() {
        try {
            while (true) {
                Task task = null;
                String removing = null;
                synchronized (this) {
                    for (Task candidate : tasks.values()) if (candidate.state == State.REMOVING) {
                        removing = candidate.id;
                        break;
                    }
                    if (removing == null) {
                        for (Task candidate : tasks.values()) if (candidate.state == State.QUEUED) {
                            task = candidate;
                            task.state = State.DOWNLOADING;
                            activeId = task.id;
                            persist();
                            break;
                        }
                    }
                }
                if (removing != null) {
                    removeOnWorker(removing);
                    continue;
                }
                if (task == null) return;
                changed();
                runDownload(task);
            }
        } finally {
            synchronized (this) {
                pumpScheduled = false;
                if (isActive()) startTransfer();
            }
            changed();
        }
    }

    private synchronized SimpleCache downloadCache() throws IOException {
        if (downloads == null) downloads = new SimpleCache(new File(root, "downloads"), new NoOpCacheEvictor());
        downloads.checkInitialization();
        return downloads;
    }

    private synchronized SimpleCache rollingCache() throws IOException {
        if (rolling == null) rolling = new SimpleCache(new File(root, "playback"),
                new LeastRecentlyUsedCacheEvictor(ROLLING_LIMIT));
        rolling.checkInitialization();
        return rolling;
    }

    private static CacheDataSource.Factory factory(SimpleCache cache, String id, DataSource.Factory upstream) {
        return new CacheDataSource.Factory().setCache(cache)
                .setCacheKeyFactory(spec -> id + ":" + (spec.key == null ? spec.uri.toString() : spec.key))
                .setUpstreamDataSourceFactory(upstream);
    }

    private DataSource.Factory network() {
        return new OkHttpDataSource.Factory(HttpClients.client(), HttpClients.DEFAULT_UA);
    }

    /** Created on ExoPlayer's loading thread. Completed tasks never request an upstream URI. */
    public DataSource.Factory playbackFactory(WatchHistoryItem media, DataSource.Factory upstream, boolean manifest) {
        final String id = id(media);
        return () -> {
            Task task = find(media);
            try {
                if (task != null && task.state != State.REMOVING) {
                    return factory(downloadCache(), id, task.state == State.COMPLETE ? null : upstream)
                            .setCacheWriteDataSinkFactory(null).createDataSource();
                }
                if (manifest || root.getUsableSpace() < FREE_RESERVE + ROLLING_LIMIT) return upstream.createDataSource();
                SimpleCache cache = rollingCache();
                return factory(cache, id, upstream).setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                        .createDataSource();
            } catch (IOException | RuntimeException error) {
                if (task != null && task.state == State.COMPLETE) {
                    // A completed job should fail locally if the storage is unavailable.
                    return new com.google.android.exoplayer2.upstream.BaseDataSource(false) {
                        @Override public long open(DataSpec spec) throws IOException {
                            throw new IOException("Offline cache unavailable");
                        }
                        @Override public int read(byte[] bytes, int offset, int length) { return C.RESULT_END_OF_INPUT; }
                        @Override public Uri getUri() { return null; }
                        @Override public void close() {}
                    };
                }
                return upstream.createDataSource();
            }
        };
    }

    private void runDownload(Task task) {
        String error = null;
        boolean complete = false;
        try {
            SimpleCache cache = downloadCache();
            checkAllowed(task.id);
            // All writes to the retained cache are serialized. Reserve room for temporary playback and the OS.
            long initialSize = cache.getCacheSpace();
            long budget = Math.min(limit - ROLLING_LIMIT - initialSize,
                    root.getUsableSpace() - FREE_RESERVE);
            if (budget <= 0) throw new IOException("缓存空间不足，请删除缓存或提高上限");
            final long[] remaining = {budget};
            DataSink.Factory sinkFactory = () -> {
                DataSink sink = new CacheDataSink.Factory().setCache(cache).createDataSink();
                return new DataSink() {
                    @Override public void open(DataSpec spec) throws IOException { sink.open(spec); }
                    @Override public void write(byte[] buffer, int offset, int length) throws IOException {
                        checkAllowed(task.id);
                        if (remaining[0] < length || root.getUsableSpace() < FREE_RESERVE + length)
                            throw new IOException("缓存空间不足，请删除缓存或提高上限");
                        if (initialSize + budget - remaining[0] + length > limit - ROLLING_LIMIT)
                            throw new IOException("已达到缓存空间上限");
                        sink.write(buffer, offset, length);
                        remaining[0] -= length;
                    }
                    @Override public void close() throws IOException { sink.close(); }
                };
            };
            CacheDataSource.Factory data = factory(cache, task.id, network()).setCacheWriteDataSinkFactory(sinkFactory);
            boolean hls = detectType(task, data);
            if (hls) validatePlaylist(task, data);
            synchronized (this) { task.hls = hls; persist(); }
            checkAllowed(task.id);
            MediaItem media = MediaItem.fromUri(task.media.episodeUrl);
            Downloader downloader = hls ? new HlsDownloader(media, data, Runnable::run)
                    : new ProgressiveDownloader(media, data, Runnable::run);
            activeDownloader = downloader;
            checkAllowed(task.id);
            final long[] lastUpdate = {0};
            downloader.download((total, bytes, percent) -> {
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastUpdate[0] < 750 && percent < 100) return;
                lastUpdate[0] = now;
                synchronized (VodCache.this) {
                    task.total = total;
                    task.bytes = Math.max(0, bytes);
                    task.percent = percent < 0 ? -1 : Math.min(100, Math.round(percent));
                    persist();
                }
                changed();
            });
            complete = true;
        } catch (Exception failure) {
            // Do not expose signed addresses or query parameters from HTTP exception messages.
            error = "下载失败，请检查网络或资源后重试";
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause.getMessage() != null && cause.getMessage().matches("^[\\u4e00-\\u9fff，、 ]+$")) {
                    error = cause.getMessage();
                    break;
                }
                if (cause.getCause() == cause) break;
            }
        } finally {
            activeDownloader = null;
            long bytes = taskBytes(task.id);
            synchronized (this) {
                task.bytes = bytes;
                if (task.state == State.DOWNLOADING) {
                    task.state = complete ? State.COMPLETE : error != null && (error.contains("空间") || error.contains("网络后重试"))
                            ? State.PAUSED : State.FAILED;
                    task.message = complete ? null : error;
                    if (complete) { task.percent = 100; task.total = bytes; }
                }
                activeId = null;
                persist();
            }
            changed();
        }
    }

    private void checkAllowed(String id) throws IOException {
        synchronized (this) {
            Task task = tasks.get(id);
            if (task == null || task.state != State.DOWNLOADING) throw new IOException("下载已暂停");
        }
        if (wifiOnly) {
            ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo network = manager == null ? null : manager.getActiveNetworkInfo();
            if (network == null || !network.isConnected() || (network.getType() != ConnectivityManager.TYPE_WIFI
                    && network.getType() != ConnectivityManager.TYPE_ETHERNET))
                throw new IOException("请连接无线或有线网络后重试");
        }
    }

    private boolean detectType(Task task, CacheDataSource.Factory data) throws IOException {
        DataSource source = data.createDataSource();
        byte[] probe = new byte[512];
        int count = 0;
        try {
            source.open(new DataSpec.Builder().setUri(task.media.episodeUrl).build());
            while (count < probe.length) {
                int read = source.read(probe, count, probe.length - count);
                if (read == C.RESULT_END_OF_INPUT) break;
                count += read;
            }
        } finally { source.close(); }
        if (count >= 7 && new String(probe, 0, Math.min(count, 32), "UTF-8").contains("#EXTM3U")) return true;
        if (count >= 8 && probe[4] == 'f' && probe[5] == 't' && probe[6] == 'y' && probe[7] == 'p') return false;
        if (count > 376 && probe[0] == 0x47 && probe[188] == 0x47 && probe[376] == 0x47) return false;
        throw new IOException("当前地址不是受支持的视频资源");
    }

    private void validatePlaylist(Task task, CacheDataSource.Factory data) throws IOException {
        HlsPlaylist playlist = ParsingLoadable.load(data.createDataSource(), new HlsPlaylistParser(),
                Uri.parse(task.media.episodeUrl), C.DATA_TYPE_MANIFEST);
        if (playlist instanceof HlsMultivariantPlaylist) {
            HlsMultivariantPlaylist master = (HlsMultivariantPlaylist) playlist;
            if (!master.sessionKeyDrmInitData.isEmpty()) throw new IOException("暂不支持数字版权保护资源");
            for (Uri uri : master.mediaPlaylistUrls) {
                checkAllowed(task.id);
                validateMediaPlaylist(ParsingLoadable.load(data.createDataSource(),
                        new HlsPlaylistParser(master, null), uri, C.DATA_TYPE_MANIFEST));
            }
        } else validateMediaPlaylist(playlist);
    }

    private static void validateMediaPlaylist(HlsPlaylist playlist) throws IOException {
        if (!(playlist instanceof HlsMediaPlaylist)) throw new IOException("视频清单无效");
        HlsMediaPlaylist media = (HlsMediaPlaylist) playlist;
        if (!media.hasEndTag) throw new IOException("暂不支持直播缓存");
        if (media.protectionSchemes != null) throw new IOException("暂不支持数字版权保护资源");
        if (media.segments.isEmpty()) throw new IOException("视频清单没有可缓存分片");
    }

    private long taskBytes(String id) {
        try {
            SimpleCache cache = downloadCache();
            long bytes = 0;
            for (String key : cache.getKeys()) if (key.startsWith(id + ":"))
                for (CacheSpan span : cache.getCachedSpans(key)) bytes += span.length;
            return bytes;
        } catch (IOException | RuntimeException e) { return 0; }
    }

    private void removeOnWorker(String id) {
        synchronized (this) {
            Task task = tasks.get(id);
            if (task == null || task.state != State.REMOVING) return;
        }
        try {
            SimpleCache cache = downloadCache();
            for (String key : cache.getKeys()) if (key.startsWith(id + ":")) cache.removeResource(key);
            synchronized (this) { tasks.remove(id); persist(); }
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                Task task = tasks.get(id);
                if (task != null) { task.state = State.FAILED; task.message = "删除失败"; persist(); }
            }
        }
        changed();
    }

    private void reconcile() {
        try {
            SimpleCache cache = downloadCache();
            for (Task task : snapshot()) {
                if (task.state == State.REMOVING) { removeOnWorker(task.id); continue; }
                long bytes = taskBytes(task.id);
                synchronized (this) {
                    Task stored = tasks.get(task.id);
                    if (stored == null) continue;
                    if (stored.state == State.COMPLETE && bytes != stored.bytes) {
                        stored.state = State.FAILED;
                        stored.message = "缓存文件缺失，请重新下载";
                    }
                    stored.bytes = bytes;
                }
            }
            for (String key : cache.getKeys()) {
                int separator = key.indexOf(':');
                synchronized (this) {
                    if (separator < 0 || !tasks.containsKey(key.substring(0, separator))) cache.removeResource(key);
                }
            }
            rollingCache();
            persist();
            changed();
        } catch (IOException | RuntimeException ignored) {
            // Storage problems are reported when an explicit task is started.
        }
    }

    // Release index locks when an isolated repository test finishes.
    void close() {
        worker.shutdownNow();
        synchronized (this) {
            if (downloads != null) downloads.release();
            if (rolling != null) rolling.release();
        }
    }
}
