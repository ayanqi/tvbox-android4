package com.tvbox.android44.data.remote;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Anonymous platform requests using the same TLS compatibility as the rest of the app. */
public final class DeviceLiveHttp {
    static final String AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final long LIMIT = 4L * 1024 * 1024;
    private final OkHttpClient client;

    public DeviceLiveHttp() {
        client = HttpClients.client().newBuilder().cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(7, TimeUnit.SECONDS).callTimeout(11, TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build();
    }

    public String get(String value, String referer, CancelScope scope) throws IOException {
        HttpUrl url = secureUrl(value);
        if (url == null || !Arrays.asList("live.douyin.com", "live.kuaishou.com", "www.huya.com",
                "live.cdn.huya.com", "api.live.bilibili.com", "www.douyu.com", "m.douyu.com").contains(url.host())) {
            throw new PublicFailure("不支持的平台地址");
        }
        if (scope.isCancelled()) throw new IOException("cancelled");
        Call call = client.newCall(new Request.Builder().url(url).header("User-Agent", AGENT)
                .header("Referer", referer).build());
        scope.register(call);
        try (Response response = call.execute()) {
            if (response.code() == 401 || response.code() == 403 || response.code() == 412) throw restricted();
            if (response.code() == 429) throw new PublicFailure("平台请求过于频繁，请稍后重试");
            if (!response.isSuccessful() || response.body() == null) {
                throw new PublicFailure("平台请求失败（HTTP " + response.code() + "）");
            }
            okio.BufferedSource data = response.body().source();
            if (data.request(LIMIT + 1)) throw new PublicFailure("平台响应过大");
            return data.readUtf8();
        } finally {
            scope.unregister(call);
        }
    }

    static HttpUrl secureUrl(String value) {
        if (value == null || value.length() > 8192) return null;
        HttpUrl url = HttpUrl.parse(value);
        return url != null && url.isHttps() && url.port() == 443 && url.fragment() == null
                && url.encodedUsername().isEmpty() && url.encodedPassword().isEmpty() ? url : null;
    }

    static boolean domain(String host, String base) {
        return host.equals(base) || host.endsWith("." + base);
    }

    static PublicFailure restricted() { return new PublicFailure("平台要求登录、验证或额外权限"); }
    static PublicFailure unavailable() { return new PublicFailure("平台未返回可用的公开数据"); }
    static PublicFailure offline() { return new PublicFailure("该房间当前未开播"); }

    /** Messages are owned by the app; never display upstream response or URL text. */
    public static final class PublicFailure extends IOException {
        PublicFailure(String message) { super(message); }
    }
}
