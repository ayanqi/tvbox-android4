package com.tvbox.android44.data.remote;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.RequiresApi;

import java.io.ByteArrayInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;

/** A bounded, off-screen public room probe, not a browser or playback engine. */
public final class DeviceLivePublicPlayer implements DeviceLiveResolver.PublicPlayer {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    public DeviceLivePublicPlayer(Context context) { this.context = context.getApplicationContext(); }

    @Override public DeviceLiveResolver.PublicMedia lookup(String site, String id, CancelScope scope) {
        String origin = DeviceLiveResolver.playerOrigin(site);
        // Do not run remote JS on pre-Lollipop system WebViews.
        if (Build.VERSION.SDK_INT < 21 || origin == null || !DeviceLiveDirectory.roomId(site, id)
                || scope.isCancelled() || Looper.myLooper() == Looper.getMainLooper()) return null;
        return Api21.lookup(context, main, site, id, origin, scope);
    }

    @RequiresApi(21)
    private static final class Api21 extends WebViewClient {
        private final String site, id, origin;
        private final CancelScope scope;
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile DeviceLiveResolver.PublicMedia result;
        private volatile boolean closed;
        private WebView view;
        private String agent;

        private Api21(String site, String id, String origin, CancelScope scope) {
            this.site = site;
            this.id = id;
            this.origin = origin;
            this.scope = scope;
        }

        static DeviceLiveResolver.PublicMedia lookup(Context context, Handler main, String site, String id,
                                                    String origin, CancelScope scope) {
            Api21 probe = new Api21(site, id, origin, scope);
            main.post(() -> probe.open(context));
            try {
                long end = SystemClock.elapsedRealtime() + 12_000L;
                while (!scope.isCancelled() && SystemClock.elapsedRealtime() < end) {
                    if (probe.done.await(100, TimeUnit.MILLISECONDS)) return scope.isCancelled() ? null : probe.result;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                probe.closed = true;
                main.post(probe::dispose);
            }
            return null;
        }

        @SuppressLint("SetJavaScriptEnabled")
        private void open(Context context) {
            if (closed || scope.isCancelled()) return;
            try {
                view = new WebView(context);
                view.removeJavascriptInterface("searchBoxJavaBridge_");
                view.removeJavascriptInterface("accessibility");
                view.removeJavascriptInterface("accessibilityTraversal");
                android.webkit.WebSettings settings = view.getSettings();
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setAllowFileAccessFromFileURLs(false);
                settings.setAllowUniversalAccessFromFileURLs(false);
                settings.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                settings.setMediaPlaybackRequiresUserGesture(false);
                CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
                if ("douyu".equals(site)) settings.setUserAgentString(DeviceLiveHttp.AGENT);
                agent = settings.getUserAgentString();
                view.setWebViewClient(Build.VERSION.SDK_INT >= 26 ? new Api26(this) : this);
                view.layout(0, 0, 1280, 720);
                view.loadUrl(origin + "/" + id);
            } catch (RuntimeException | LinkageError unavailable) {
                done.countDown();
            }
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, String value) {
            return !allowNavigation(value);
        }

        private boolean allowNavigation(String value) {
            HttpUrl url = DeviceLiveHttp.secureUrl(value);
            return !closed && !scope.isCancelled() && "douyu".equals(site) && url != null
                    && "www.douyu.com".equals(url.host()) && url.encodedPath().matches("/[A-Za-z0-9_-]{1,80}");
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String value = request.getUrl().toString();
            HttpUrl url = DeviceLiveHttp.secureUrl(value);
            if (url == null || closed || scope.isCancelled() || done.getCount() == 0) return blocked();
            String path = url.encodedPath().toLowerCase(java.util.Locale.ROOT);
            if (path.endsWith(".flv") || path.endsWith(".m3u8")) {
                if ("GET".equals(request.getMethod()) && !request.isForMainFrame()
                        && DeviceLiveResolver.validRoomMedia(site, id, value)) capture(value);
                return blocked();
            }
            if (request.isForMainFrame()) return value.equals(origin + "/" + id) || allowNavigation(value) ? null : blocked();
            return assetHost(site, url.host()) ? null : blocked();
        }

        private synchronized void capture(String value) {
            if (closed || scope.isCancelled() || done.getCount() == 0) return;
            result = new DeviceLiveResolver.PublicMedia(value, agent);
            done.countDown();
        }

        private void dispose() {
            WebView current = view;
            view = null;
            if (current == null) return;
            current.stopLoading();
            current.destroy();
        }

        private static boolean assetHost(String site, String host) {
            String[] domains = "huya".equals(site) ? new String[]{"huya.com", "huyacdn.com", "msstatic.com", "dwstatic.com"}
                    : new String[]{"douyu.com", "douyucdn.cn", "douyucdn.com"};
            for (String domain : domains) if (DeviceLiveHttp.domain(host, domain)) return true;
            return false;
        }

        private static WebResourceResponse blocked() {
            return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
        }
    }

    @RequiresApi(26)
    private static final class Api26 extends WebViewClient {
        private final Api21 probe;

        Api26(Api21 probe) { this.probe = probe; }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return !request.isForMainFrame() || !request.isRedirect()
                    || !probe.allowNavigation(request.getUrl().toString());
        }

        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return probe.shouldInterceptRequest(view, request);
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            probe.view = null;
            view.destroy();
            probe.done.countDown();
            return true;
        }
    }
}
