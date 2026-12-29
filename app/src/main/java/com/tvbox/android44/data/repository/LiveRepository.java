package com.tvbox.android44.data.repository;

import androidx.core.util.AtomicFile;

import com.tvbox.android44.BuildConfig;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.ErrorKind;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.IptvClient;
import com.tvbox.android44.domain.model.LiveChannelGroup;
import com.tvbox.android44.domain.parser.IptvTextParser;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;

/** The default feed keeps its session cache; a custom subscription also has a last-good disk copy. */
public class LiveRepository {

    public interface Callback {
        void onResult(Result<List<LiveChannelGroup>> result, boolean refreshing);
    }

    private static final long SESSION_CACHE_TTL_MS = 10 * 60 * 1000L;
    private static final long DEFAULT_REQUEST_TIMEOUT_MS = 12_000L;
    private static final long CUSTOM_REFRESH_MS = 6 * 60 * 60 * 1000L;
    private static final long RETRY_MS = 10 * 60 * 1000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final ExecutorService executor;
    private final IptvClient client;
    private final SettingsRepository settings;
    private final AtomicFile customFile;
    private final Clock clock;
    private final Object loadLock = new Object();
    private Cached defaultCache;
    private volatile Cached customCache;
    private volatile Retry retry;

    interface Clock { long now(); }

    private static final class Retry {
        final String url;
        final long at;

        Retry(String url, long at) {
            this.url = url;
            this.at = at;
        }
    }

    private static final class Cached {
        final String url;
        final List<LiveChannelGroup> groups;
        final long at;

        Cached(String url, List<LiveChannelGroup> groups, long at) {
            this.url = url;
            this.groups = groups;
            this.at = at;
        }
    }

    public LiveRepository(ExecutorService executor, SettingsRepository settings, File cacheFile) {
        this(executor, settings, cacheFile, System::currentTimeMillis);
    }

    LiveRepository(ExecutorService executor, SettingsRepository settings, File cacheFile, Clock clock) {
        this(executor, settings, cacheFile, clock, new IptvClient());
    }

    LiveRepository(ExecutorService executor, SettingsRepository settings, File cacheFile, Clock clock, IptvClient client) {
        this.executor = executor;
        this.settings = settings;
        this.customFile = new AtomicFile(cacheFile);
        this.clock = clock;
        this.client = client;
    }

    public CancelScope load(boolean forceRefresh, Callback callback) {
        final String url = settings.iptvUrl();
        final boolean custom = !BuildConfig.IPTV_SOURCE_URL.equals(url);
        final CancelScope scope = new CancelScope();
        executor.execute(() -> {
            synchronized (loadLock) {
                if (!obsolete(url, scope)) {
                    load(url, custom, forceRefresh, (result, refreshing) -> {
                        if (!obsolete(url, scope)) callback.onResult(result, refreshing);
                    }, scope);
                }
            }
        });
        return scope;
    }

    public long nextCustomRefreshDelay(String url) {
        long now = clock.now();
        Retry attempt = retry;
        if (attempt != null && attempt.url.equals(url)) {
            long remaining = remaining(now, attempt.at, RETRY_MS);
            if (remaining > 0) return remaining;
        }
        Cached saved = customCache;
        return saved != null && saved.url.equals(url) ? remaining(now, saved.at, CUSTOM_REFRESH_MS) : 0;
    }

    private void load(String url, boolean custom, boolean force, Callback callback, CancelScope scope) {
        Cached cached = custom ? customCache : defaultCache;
        if (cached != null && !cached.url.equals(url)) cached = null;
        if (custom && cached == null) customCache = cached = readCustom(url);
        long delay = custom ? nextCustomRefreshDelay(url)
                : cached == null ? 0 : remaining(clock.now(), cached.at, SESSION_CACHE_TTL_MS);
        if (!force && cached != null && delay > 0) {
            deliver(callback, scope, new Result.Success<>(cached.groups, "iptv", true), false);
            return;
        }
        if (!force && custom && cached == null && delay > 0) {
            deliver(callback, scope, new Result.Failure<>(ErrorKind.PARSE, null, null), false);
            return;
        }
        if (custom && cached != null) deliver(callback, scope, new Result.Success<>(cached.groups, "iptv", true), true);
        String fallback = BuildConfig.IPTV_FALLBACK_URL;
        String[] candidates = custom || url.equals(fallback) ? new String[]{url} : new String[]{url, fallback};
        ErrorKind kind = ErrorKind.PARSE;
        Throwable error = null;
        for (String candidate : candidates) {
            if (obsolete(url, scope)) return;
            try {
                String text = custom ? client.getText(candidate, scope)
                        : client.getText(candidate, scope, DEFAULT_REQUEST_TIMEOUT_MS);
                List<LiveChannelGroup> groups = parseChannels(text);
                if (obsolete(url, scope)) return;
                if (groups.isEmpty()) {
                    kind = ErrorKind.PARSE;
                    error = null;
                    continue;
                }
                // Primary and fallback are mirrors of one built-in feed, not separate subscriptions.
                Cached fresh = new Cached(url, groups, clock.now());
                if (custom) {
                    retry = null;
                    customCache = fresh;
                    writeCustom(fresh, text);
                } else {
                    defaultCache = fresh;
                }
                deliver(callback, scope, new Result.Success<>(groups, "iptv", false), false);
                return;
            } catch (IOException | RuntimeException e) {
                kind = ErrorKind.fromException(e);
                error = e;
            }
        }
        if (!obsolete(url, scope)) failed(url, custom, callback, scope, kind, error);
    }

    private boolean obsolete(String url, CancelScope scope) {
        return scope.isCancelled() || !url.equals(settings.iptvUrl());
    }

    private void failed(String url, boolean custom, Callback callback, CancelScope scope, ErrorKind kind, Throwable error) {
        if (custom) retry = new Retry(url, clock.now());
        deliver(callback, scope, new Result.Failure<>(kind, kind.userMessage(), error), false);
    }

    private static long remaining(long now, long at, long interval) {
        long age = now - at;
        return age < 0 || age >= interval ? 0 : interval - age;
    }

    private static List<LiveChannelGroup> parseChannels(String text) {
        List<LiveChannelGroup> groups = IptvTextParser.parse(text);
        for (Iterator<LiveChannelGroup> it = groups.iterator(); it.hasNext(); ) {
            if (it.next().channels.isEmpty()) it.remove();
        }
        return groups;
    }

    private Cached readCustom(String url) {
        try (DataInputStream in = new DataInputStream(customFile.openRead())) {
            if (!url.equals(in.readUTF())) return null;
            long at = in.readLong();
            int size = in.readInt();
            if (size <= 0 || size > IptvClient.MAX_LIST_BYTES) return null;
            byte[] bytes = new byte[size];
            in.readFully(bytes);
            List<LiveChannelGroup> groups = parseChannels(new String(bytes, UTF8));
            return groups.isEmpty() ? null : new Cached(url, groups, at);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private void writeCustom(Cached cached, String text) {
        FileOutputStream stream = null;
        try {
            byte[] bytes = text.getBytes(UTF8);
            if (bytes.length > IptvClient.MAX_LIST_BYTES) return;
            stream = customFile.startWrite();
            DataOutputStream out = new DataOutputStream(stream);
            out.writeUTF(cached.url);
            out.writeLong(cached.at);
            out.writeInt(bytes.length);
            out.write(bytes);
            out.flush();
            customFile.finishWrite(stream);
        } catch (IOException | RuntimeException ignored) {
            if (stream != null) customFile.failWrite(stream);
        }
    }

    private static void deliver(Callback callback, CancelScope scope,
                                Result<List<LiveChannelGroup>> result, boolean refreshing) {
        TvBoxApp.get().executors().main(() -> {
            if (!scope.isCancelled()) {
                callback.onResult(result, refreshing);
            }
        });
    }
}
