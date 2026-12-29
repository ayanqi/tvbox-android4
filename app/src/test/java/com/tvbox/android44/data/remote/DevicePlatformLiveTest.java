package com.tvbox.android44.data.remote;

import com.google.gson.Gson;
import com.tvbox.android44.domain.model.PlatformLive;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.HttpUrl;

import static org.junit.Assert.*;

public class DevicePlatformLiveTest {
    private final CancelScope scope = new CancelScope();

    @Test public void directoryUsesBuiltInSitesAndNormalizesEachPlatform() throws Exception {
        List<String> calls = new ArrayList<>();
        DeviceLiveDirectory directory = new DeviceLiveDirectory((url, ref, scope) -> {
            calls.add(url);
            if (url.contains("cate/list")) return "{\"data\":{\"cate1Info\":[{\"cate1Id\":7,\"cate1Name\":\"Games\"}],"
                    + "\"cate2Info\":[{\"cate1Id\":7,\"cate2Id\":9,\"cate2Name\":\"Child\"}]}}";
            if (url.contains("bussLive")) return "{\"data\":[{\"gid\":{\"value\":\"42.0\"},\"gameFullName\":\"Chess\"}]}";
            if (url.contains("getList?")) return "{\"code\":0,\"data\":[{\"id\":2,\"name\":\"Games\",\"list\":[{\"id\":6,\"name\":\"Child\"}]}]}";
            if (url.endsWith("live.douyin.com/")) return "{\"liveCategoryData\":[{\"partition\":{\"id_str\":\"720\",\"type\":1,\"title\":\"Games\"}}]}";
            if (url.contains("/category/data")) return "{\"data\":{\"list\":[{\"id\":43,\"name\":\"Child\"}]}}";
            throw new AssertionError("Unexpected route");
        });
        List<String> names = new ArrayList<>();
        for (PlatformLive.Site site : directory.sites()) names.add(site.id);
        assertEquals(Arrays.asList("douyu", "huya", "bilibili", "douyin", "kuaishou"), names);
        assertTrue(calls.isEmpty());
        assertEquals("7", directory.categories("douyu", null, scope).get(1).id);
        assertEquals("9", directory.categories("douyu", "7", scope).get(0).id);
        assertEquals("42", directory.categories("huya", "1", scope).get(0).id);
        assertEquals("2:6", directory.categories("bilibili", "2", scope).get(0).id);
        assertEquals("720,1", directory.categories("douyin", null, scope).get(1).id);
        assertEquals("43", directory.categories("kuaishou", "4", scope).get(0).id);
    }

    @Test public void roomsKeepPagingIdentityAndLimitDouyinToFirstPublicPage() throws Exception {
        DeviceLiveDirectory directory = new DeviceLiveDirectory((url, referer, scope) -> {
            if (url.contains("weblist")) return "{\"data\":{\"pgcnt\":3,\"rl\":[{\"rid\":4,\"rn\":\"One\"},{\"rid\":4}]}}";
            if (url.contains("getLiveListByPage")) return "{\"data\":{\"totalPage\":2,\"datas\":[{\"profileRoom\":\"51\",\"nick\":\"Five\"}]}}";
            if (url.contains("getRoomList")) return "{\"data\":[{\"roomid\":17,\"title\":\"B\",\"cover\":\"//i.biliimg.com/example\"}]}";
            if (url.contains("categorynew")) return "{\"roomsData\":{\"data\":[{\"web_rid\":\"8\",\"room\":{\"title\":\"D\",\"owner\":{\"nickname\":\"A\"}}}]}}";
            if (url.contains("gameboard")) return "{\"data\":{\"hasMore\":true,\"list\":[{\"author\":{\"id\":\"ab_12\",\"name\":\"A\"}}]}}";
            throw new AssertionError("Unexpected route");
        });
        PlatformLive.RoomsPage douyu = directory.rooms("douyu", "recommended", 2, scope);
        assertEquals(2, douyu.page);
        assertEquals(1, douyu.rooms.size());
        assertTrue(douyu.hasMore);
        assertEquals("douyu|4", douyu.rooms.get(0).dedupeKey());
        assertEquals("51", directory.rooms("huya", "recommended", 1, scope).rooms.get(0).roomId);
        assertEquals("https://i.biliimg.com/example", directory.rooms("bilibili", "2:1", 1, scope).rooms.get(0).coverUrl);
        assertEquals("A", directory.rooms("douyin", "recommended", 1, scope).rooms.get(0).anchorName);
        assertFalse(directory.rooms("douyin", "recommended", 1, scope).hasMore);
        assertTrue(directory.rooms("douyin", "recommended", 2, scope).rooms.isEmpty());
        assertEquals("ab_12", directory.rooms("kuaishou", "recommended", 1, scope).rooms.get(0).roomId);
    }

    @Test public void huyaUsesPublishedQueryAndKeepsObservedHeadersSeparate() throws Exception {
        String fixtureQuery = "ws" + "Secret" + "=" + "fixture_value&wsTime=42";
        String html = "var TT_ROOM_DATA = {\"profileRoom\":42,\"isOn\":true};"
                + "var hyPlayerConfig = {stream:{\"data\":[{\"gameLiveInfo\":{\"profileRoom\":42},\"gameStreamInfoList\":["
                + "{\"sStreamName\":\"test\",\"sFlvUrl\":\"https://a.huya.com/src\",\"s" + "FlvUrlSuffix\":\"flv\","
                + "\"sFlvAntiCode\":\"" + fixtureQuery.replace("&", "&amp;") + "\"}]}]}};";
        PlatformLive.Stream direct = new DeviceLiveResolver((url, ref, scope) -> html, null).resolve("huya", "42", scope);
        assertEquals("https://a.huya.com/src/test.flv?" + fixtureQuery, direct.candidates.get(0).url);
        assertNull(direct.headers.get("Origin"));
        PlatformLive.Stream web = new DeviceLiveResolver((url, ref, scope) -> html,
                (site, id, scope) -> new DeviceLiveResolver.PublicMedia("https://b.huya.com/src/public.m3u8", "fixture-UA"))
                .resolve("huya", "42", scope);
        assertEquals(1, web.candidates.size());
        assertEquals("hls", web.candidates.get(0).protocol);
        assertEquals("fixture-UA", web.headers.get("User-Agent"));
        assertEquals("https://m.huya.com/", web.headers.get("Referer"));
    }

    @Test public void douyuMatchesTheRoomAndRejectsRestrictedAndUnrelatedCdn() throws Exception {
        String body = "{\"room\":{\"room_id\":42,\"show_status\":1}}";
        AtomicInteger opened = new AtomicInteger();
        DeviceLiveResolver resolver = new DeviceLiveResolver((url, ref, scope) -> body, (site, id, scope) -> {
            opened.incrementAndGet();
            return new DeviceLiveResolver.PublicMedia("https://pull.edgesrv.com/live/42abc.flv", "fixture");
        });
        assertEquals("flv", resolver.resolve("douyu", "42", scope).candidates.get(0).protocol);
        assertFalse(DeviceLiveResolver.validRoomMedia("douyu", "42", "https://pull.edgesrv.com/live/421abc.flv"));
        assertFalse(DeviceLiveResolver.validRoomMedia("douyu", "42", "https://edgesrv.com.bad.invalid/42abc.flv"));
        assertFalse(DeviceLiveResolver.allowedMedia("douyu", HttpUrl.parse("http://pull.edgesrv.com/live/42abc.flv")));
        assertFalse(DeviceLiveResolver.allowedMedia("douyu", HttpUrl.parse("https://user@pull.edgesrv.com/42abc.flv")));
        expectDenied(() -> resolver.resolve("douyu", "43", scope));
        expectDenied(() -> new DeviceLiveResolver((url, ref, scope) -> body.replace("\"show_status\":1",
                "\"show_status\":1,\"login_required\":true"), (site, id, scope) -> {
            opened.incrementAndGet(); return null;
        }).resolve("douyu", "42", scope));
        assertEquals(1, opened.get());
    }

    @Test public void bilibiliVerifiesCanonicalRoomAndOnlyChoosesAvc() throws Exception {
        String playback = "{\"code\":0,\"data\":{\"room_id\":100,\"live_status\":1,\"playurl_info\":{\"playurl\":{"
                + "\"g_qn_desc\":[{\"qn\":150,\"desc\":\"HD\"}],\"stream\":[{\"protocol_name\":\"http_hls\",\"format\":["
                + "{\"format_name\":\"ts\",\"codec\":[{\"codec_name\":\"hevc\",\"base_url\":\"/ignore.m3u8\"},"
                + "{\"codec_name\":\"avc\",\"current_qn\":150,\"base_url\":\"/ok?first=1\",\"url_info\":["
                + "{\"host\":\"https://cdn.bilivideo.com\",\"extra\":\"&second=2\"},"
                + "{\"host\":\"https://bilivideo.com.bad.invalid\",\"extra\":\"&other=3\"}]}]}]}]}}}}";
        DeviceLiveResolver resolver = new DeviceLiveResolver((url, ref, scope) -> {
            if (url.contains("get_info?")) return "{\"code\":0,\"data\":{\"room_id\":100,\"short_id\":7,\"live_status\":1}}";
            assertTrue(url.contains("room_id=100"));
            return playback;
        }, null);
        PlatformLive.Stream stream = resolver.resolve("bilibili", "7", scope);
        assertEquals(1, stream.candidates.size());
        assertEquals("hls", stream.candidates.get(0).protocol); // Explicit hint, no suffix.
        assertEquals("HD", stream.candidates.get(0).quality);
        assertEquals("https://cdn.bilivideo.com/ok?first=1&second=2", stream.candidates.get(0).url);
        expectDenied(() -> resolver.resolve("bilibili", "8", scope));
    }

    @Test public void douyinReadsSplitUtf8BootstrapAndKuaishouIgnoresShareAndHevcUrls() throws Exception {
        String payload = "{\"data\":{\"hd\":{\"main\":{\"hls\":\"https://test.douyincdn.com/样本.m3u8\"}}}}";
        String json = "0:{\"roomStore\":{\"roomInfo\":{\"web_rid\":\"55\",\"room\":{\"status\":2,"
                + "\"stream_url\":{\"live_core_sdk_data\":{\"pull_data\":{\"stream_data\":\"$1\"}}}}}}}\n";
        String record = "1:T" + Integer.toHexString(payload.getBytes(Charset.forName("UTF-8")).length) + "," + payload;
        Gson gson = new Gson();
        String page = "self.__pace_f.push([1," + gson.toJson(json.substring(0, 23)) + "]);self.__pace_f.push([1,"
                + gson.toJson(json.substring(23) + record) + "]);";
        assertEquals("hls", new DeviceLiveResolver((url, ref, scope) -> page, null)
                .resolve("douyin", "55", scope).candidates.get(0).protocol);
        String state = "window.__INITIAL_STATE__={\"liveroom\":{\"playList\":[{\"author\":{\"id\":\"ab_12\"},"
                + "\"isLiving\":true,\"liveStream\":{\"id\":\"1\",\"url\":\"https://live.kuaishou.com/u/ab_12\","
                + "\"ignored\":undefined,\"playUrls\":{\"h264\":{\"adaptationSet\":{\"representation\":["
                + "{\"url\":\"https://a.kwaicdn.com/test.flv\"}]}},\"h265\":{\"url\":\"https://a.kwaicdn.com/hevc.flv\"}},"
                + "\"hlsPlayUrl\":\"https://a.kwaicdn.com/test.m3u8\"}}]}};";
        PlatformLive.Stream ks = new DeviceLiveResolver((url, ref, scope) -> state, null).resolve("kuaishou", "ab_12", scope);
        assertEquals(2, ks.candidates.size());
        assertTrue(ks.candidates.get(0).url.endsWith("/test.flv"));
        assertTrue(ks.candidates.get(1).url.endsWith("/test.m3u8"));
    }

    private interface Request { void run() throws IOException; }
    private static void expectDenied(Request request) throws IOException {
        try { request.run(); fail("Expected public playback rejection"); }
        catch (DeviceLiveHttp.PublicFailure expected) { }
    }
}
