package com.tvbox.android44.data.repository;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

import com.tvbox.android44.common.ErrorKind;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.DeviceLiveDirectory;
import com.tvbox.android44.data.remote.DeviceLiveHttp;
import com.tvbox.android44.data.remote.DeviceLivePublicPlayer;
import com.tvbox.android44.data.remote.DeviceLiveResolver;
import com.tvbox.android44.domain.model.PlatformLive;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;

/** In-memory directory cache only. CDN URLs are resolved anew on each play or refresh. */
public class PlatformLiveRepository {
    public interface Callback<T> { void onResult(Result<T> result); }

    private static final long CATALOG_TTL_MS = 180_000L;
    private final ExecutorService executor;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DeviceLiveDirectory directory;
    private final DeviceLiveResolver resolver;
    private final LruCache<String, Cached> catalog = new LruCache<>(36);

    public PlatformLiveRepository(ExecutorService executor, Context context) {
        DeviceLiveHttp http = new DeviceLiveHttp();
        this.executor = executor;
        directory = new DeviceLiveDirectory(http::get);
        resolver = new DeviceLiveResolver(http::get, new DeviceLivePublicPlayer(context));
    }

    public PlatformLiveRepository(ExecutorService executor, DeviceLiveDirectory directory, DeviceLiveResolver resolver) {
        this.executor = executor;
        this.directory = directory;
        this.resolver = resolver;
    }

    public void sites(Callback<List<PlatformLive.Site>> cb) {
        main.post(() -> cb.onResult(new Result.Success<>(directory.sites())));
    }

    public CancelScope categories(String site, String parent, Callback<List<PlatformLive.Category>> cb) {
        return run("cats|" + site + "|" + parent, scope -> directory.categories(site, parent, scope), cb);
    }

    public CancelScope rooms(String site, String category, int page, Callback<PlatformLive.RoomsPage> cb) {
        return run("rooms|" + site + "|" + category + "|" + page, scope -> directory.rooms(site, category, page, scope), cb);
    }

    public CancelScope resolve(String site, String room, Callback<PlatformLive.Stream> cb) {
        return run(null, scope -> resolver.resolve(site, room, scope), cb);
    }

    private interface Worker<T> { T get(CancelScope scope) throws IOException; }

    private static final class Cached {
        final Object data;
        final long at = SystemClock.elapsedRealtime();
        Cached(Object data) { this.data = data; }
    }

    @SuppressWarnings("unchecked")
    private <T> CancelScope run(String key, Worker<T> work, Callback<T> cb) {
        CancelScope scope = new CancelScope();
        Cached saved = key == null ? null : catalog.get(key);
        if (saved != null && SystemClock.elapsedRealtime() - saved.at < CATALOG_TTL_MS) {
            deliver(scope, cb, new Result.Success<>((T) saved.data, "device", true));
            return scope;
        }
        executor.submit(() -> {
            if (scope.isCancelled()) return;
            try {
                T data = work.get(scope);
                if (scope.isCancelled()) return;
                if (key != null) catalog.put(key, new Cached(data));
                deliver(scope, cb, new Result.Success<>(data));
            } catch (Exception e) {
                if (scope.isCancelled()) return;
                ErrorKind kind = ErrorKind.fromException(e);
                String message = e instanceof DeviceLiveHttp.PublicFailure ? e.getMessage() : kind.userMessage();
                deliver(scope, cb, new Result.Failure<>(kind, message, null));
            }
        });
        return scope;
    }

    private <T> void deliver(CancelScope scope, Callback<T> cb, Result<T> result) {
        main.post(() -> { if (!scope.isCancelled()) cb.onResult(result); });
    }
}
