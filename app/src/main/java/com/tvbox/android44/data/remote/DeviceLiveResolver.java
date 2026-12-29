package com.tvbox.android44.data.remote;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tvbox.android44.domain.model.PlatformLive;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

import okhttp3.HttpUrl;

import static com.tvbox.android44.data.remote.DeviceLiveDirectory.*;
import static com.tvbox.android44.data.remote.DeviceLiveJson.*;

/** Uses only URLs issued to anonymous public viewers by each platform. */
public final class DeviceLiveResolver {
    public interface PublicPlayer {
        PublicMedia lookup(String site, String id, CancelScope scope);
    }

    public static final class PublicMedia {
        final String url;
        final String agent;
        public PublicMedia(String url, String agent) { this.url = url; this.agent = agent; }
    }

    private final DeviceLiveDirectory.Fetch fetch;
    private final PublicPlayer publicPlayer;

    public DeviceLiveResolver(DeviceLiveDirectory.Fetch fetch, PublicPlayer publicPlayer) {
        this.fetch = fetch;
        this.publicPlayer = publicPlayer;
    }

    public PlatformLive.Stream resolve(String site, String id, CancelScope scope) throws IOException {
        if (!known(site) || !roomId(site, id)) throw DeviceLiveHttp.unavailable();
        String origin;
        switch (site) {
            case "douyu": origin = DOUYU; break;
            case "huya": origin = HUYA; break;
            case "bilibili": origin = BILI_ROOM; break;
            case "douyin": origin = DOUYIN; break;
            default: origin = KUAISHOU + "u/";
        }
        String referer = origin + id;
        PlatformLive.Stream stream = new PlatformLive.Stream(true);
        stream.headers.put("User-Agent", DeviceLiveHttp.AGENT);
        stream.headers.put("Referer", referer);
        switch (site) {
            case "douyu": douyu(fetch.get(DOUYU + "betard/" + id, referer, scope), id, stream); break;
            case "huya": huya(fetch.get(referer, referer, scope), id, stream); break;
            case "douyin": douyin(fetch.get(referer, referer, scope), id, stream); break;
            case "kuaishou": kuaishou(fetch.get(referer, referer, scope), id, stream); break;
            case "bilibili": bilibili(id, referer, scope, stream); break;
            default: throw DeviceLiveHttp.unavailable();
        }
        if (publicPlayer != null && !scope.isCancelled()
                && ("huya".equals(site) || ("douyu".equals(site) && stream.candidates.isEmpty()))) {
            PublicMedia media = publicPlayer.lookup(site, id, scope);
            if (media != null && validRoomMedia(site, id, media.url)) {
                PlatformLive.Stream observed = new PlatformLive.Stream(true);
                add(observed, site, media.url, "", "", "", true);
                observed.headers.put("User-Agent", media.agent);
                String playerOrigin = playerOrigin(site);
                observed.headers.put("Origin", playerOrigin);
                observed.headers.put("Referer", playerOrigin + "/");
                return observed;
            }
        }
        if (stream.candidates.isEmpty()) throw DeviceLiveHttp.unavailable();
        return stream;
    }

    private static void huya(String page, String id, PlatformLive.Stream stream) throws IOException {
        JsonObject room = first(page, "\\bvar\\s+TT_ROOM_DATA\\s*=\\s*", false);
        check(room);
        if (!id.equals(text(room, "profileRoom"))) throw DeviceLiveHttp.unavailable();
        if (!on(room, "isOn") || on(room, "isReplay")) throw DeviceLiveHttp.offline();
        int at = page.indexOf("hyPlayerConfig");
        if (at < 0) return;
        JsonObject config = first(page.substring(at), "(?:^|[,{])\\s*\"?stream\"?\\s*:\\s*", false);
        check(config);
        for (JsonObject entry : rows(config, "data")) {
            JsonObject info = obj(entry, "gameLiveInfo");
            check(entry, info);
            if (!id.equals(text(info, "profileRoom"))) continue;
            for (String kind : new String[]{"Flv", "Hls"}) for (JsonObject row : rows(entry, "gameStreamInfoList")) {
                if (restricted(row)) continue;
                String name = text(row, "sStreamName");
                if (!name.matches("[A-Za-z0-9_-]{1,128}")) continue;
                HttpUrl base = DeviceLiveHttp.secureUrl(text(row, "s" + kind + "Url"));
                String query = text(row, "s" + kind + "AntiCode").replace("&amp;", "&").replaceFirst("^\\?", "");
                String suffix = "Flv".equals(kind) ? "flv" : "m3u8";
                if (base == null || base.encodedQuery() != null || query.isEmpty()
                        || !suffix.equals(text(row, "s" + kind + "UrlSuffix"))) continue;
                // Preserve the authorization already present in the published page.
                HttpUrl url = base.newBuilder().addPathSegment(name + "." + suffix).encodedQuery(query).build();
                if (url.queryParameter("wsSecret") == null || url.queryParameter("wsTime") == null) continue;
                add(stream, "huya", url.toString(), "", text(row, "sCdnType"), "", false);
            }
        }
    }

    private static void douyu(String body, String id, PlatformLive.Stream stream) throws IOException {
        JsonObject root = api(body);
        JsonObject room = obj(root, "room");
        JsonObject args = obj(root, "room_args");
        check(root, room, args, obj(room, "room_biz_all"));
        if (!id.equals(text(room, "room_id"))) throw DeviceLiveHttp.unavailable();
        if (!on(room, "show_status") || on(room, "videoLoop")) throw DeviceLiveHttp.offline();
        java.util.List<JsonObject> pool = new java.util.ArrayList<>();
        pool.add(room);
        if (args != null) pool.add(args);
        pool.addAll(rows(room, "multirates"));
        for (int i = 0; i < Math.min(34, pool.size()); i++) {
            JsonObject row = pool.get(i);
            String rowId = text(row, "room_id");
            if (restricted(row) || (!rowId.isEmpty() && !rowId.equals(id))) continue;
            add(stream, "douyu", text(row, "live_url"), "flv", "", "", false);
            add(stream, "douyu", text(row, "hls_url", "m3u8_url"), "hls", "", "", false);
            HttpUrl base = DeviceLiveHttp.secureUrl(text(row, "rtmp_url"));
            String path = text(row, "rtmp_live");
            if (base != null && base.encodedQuery() == null && path.matches("[A-Za-z0-9_.-]+\\.flv(?:\\?[^ #]+)?")) {
                add(stream, "douyu", base.toString().replaceFirst("/+$", "") + "/" + path, "flv", "", "", false);
            }
        }
    }

    private void bilibili(String id, String referer, CancelScope scope, PlatformLive.Stream stream) throws IOException {
        JsonObject room = obj(api(fetch.get(BILI + "room/v1/Room/get_info?room_id=" + id, referer, scope)), "data");
        check(room);
        String canonical = text(room, "room_id");
        if (!roomId("bilibili", canonical) || (!canonical.equals(id) && !id.equals(text(room, "short_id")))) {
            throw DeviceLiveHttp.unavailable();
        }
        if (!on(room, "live_status")) throw DeviceLiveHttp.offline();
        JsonObject data = obj(api(fetch.get(BILI + "xlive/web-room/v2/index/getRoomPlayInfo?room_id=" + canonical
                + "&protocol=0,1&format=0,1,2&codec=0&platform=web&qn=150", referer, scope)), "data");
        JsonObject info = obj(data, "playurl_info");
        JsonObject play = obj(info, "playurl");
        check(data, info, play);
        String received = text(data, "room_id");
        if (!received.isEmpty() && !received.equals(canonical)) throw DeviceLiveHttp.unavailable();
        if (data != null && data.has("live_status") && !on(data, "live_status")) throw DeviceLiveHttp.offline();
        for (JsonObject protocol : rows(play, "stream")) {
            if (restricted(protocol)) continue;
            String name = text(protocol, "protocol_name");
            String hint = "http_stream".equals(name) ? "flv" : "http_hls".equals(name) ? "hls" : "";
            if (hint.isEmpty()) continue;
            for (JsonObject format : rows(protocol, "format")) {
                if (restricted(format) || !Arrays.asList("flv", "ts", "fmp4").contains(text(format, "format_name"))) continue;
                for (JsonObject codec : rows(format, "codec")) {
                    if (restricted(codec) || !"avc".equals(text(codec, "codec_name"))) continue;
                    String path = text(codec, "base_url");
                    if (!path.startsWith("/") || path.startsWith("//") || path.indexOf('#') >= 0) continue;
                    String quality = "";
                    for (JsonObject q : rows(play, "g_qn_desc")) if (text(q, "qn").equals(text(codec, "current_qn"))) {
                        quality = text(q, "desc");
                        break;
                    }
                    for (JsonObject line : rows(codec, "url_info")) {
                        if (restricted(line)) continue;
                        HttpUrl host = DeviceLiveHttp.secureUrl(text(line, "host"));
                        if (host == null || !"/".equals(host.encodedPath()) || host.encodedQuery() != null) continue;
                        String extra = text(line, "extra");
                        boolean hasQuery = path.indexOf('?') >= 0;
                        if (extra.indexOf('#') >= 0 || extra.matches("(?s).*\\p{Cntrl}.*")) continue;
                        if (!extra.isEmpty() && !(extra.startsWith("?") && !hasQuery)
                                && !(extra.startsWith("&") && hasQuery)
                                && !((path.endsWith("?") || path.endsWith("&"))
                                && extra.matches("[A-Za-z0-9_%-]{1,64}=.*"))) continue;
                        add(stream, "bilibili", "https://" + host.host() + path + extra, hint, "", quality, false);
                    }
                }
            }
        }
    }

    private static void douyin(String page, String id, PlatformLive.Stream stream) throws IOException {
        String boot = bootstrap(page);
        java.util.List<JsonElement> stores = staticValues(boot, "[\"']roomStore[\"']\\s*:\\s*", '{', false);
        if (!page.equals(boot)) stores.addAll(staticValues(page, "[\"']roomStore[\"']\\s*:\\s*", '{', false));
        for (JsonElement item : stores) {
            JsonObject store = object(item);
            JsonObject info = obj(store, "roomInfo");
            JsonObject room = obj(info, "room");
            String first = text(info, "web_rid"), second = text(obj(room, "owner"), "web_rid");
            if ((!id.equals(first) && !id.equals(second)) || otherRoom(first, id) || otherRoom(second, id)) continue;
            check(store, info, room);
            if (room == null || !"2".equals(text(room, "status"))) throw DeviceLiveHttp.offline();
            for (JsonObject root : new JsonObject[]{obj(room, "stream_url"), obj(info, "web_stream_url"), obj(info, "stream_url"), room}) {
                JsonObject core = obj(root, "live_core_sdk_data");
                JsonObject pull = obj(core, "pull_data");
                check(root, core, pull);
                JsonElement encoded = value(pull, "stream_data");
                JsonObject parsed = object(encoded);
                if (parsed == null) {
                    String raw = text(encoded);
                    parsed = object(parse(raw.startsWith("$") ? referencedText(boot, raw) : raw));
                }
                check(parsed);
                JsonObject variants = obj(parsed, "data");
                if (variants != null) for (Map.Entry<String, JsonElement> variant : variants.entrySet()) {
                    JsonObject value = object(variant.getValue());
                    JsonObject main = obj(value, "main");
                    if (restricted(value) || restricted(main)
                            || text(main, "sdk_params").toLowerCase(Locale.ROOT).contains("hev")) continue;
                    add(stream, "douyin", text(main, "flv"), "flv", "", "", false);
                    add(stream, "douyin", text(main, "hls"), "hls", "", "", false);
                }
                map(stream, value(root, "flv_pull_url"), "flv");
                map(stream, value(root, "hls_pull_url_map"), "hls");
            }
            return;
        }
        throw DeviceLiveHttp.unavailable();
    }

    private static boolean otherRoom(String given, String id) {
        return !given.isEmpty() && !"0".equals(given) && !given.equals(id);
    }

    private static void map(PlatformLive.Stream stream, JsonElement values, String hint) {
        if (values == null) return;
        if (values.isJsonObject()) for (Map.Entry<String, JsonElement> entry : values.getAsJsonObject().entrySet()) {
            add(stream, "douyin", text(entry.getValue()), hint, "", "", false);
        } else if (values.isJsonArray()) for (JsonElement item : values.getAsJsonArray()) {
            add(stream, "douyin", text(item), hint, "", "", false);
        } else add(stream, "douyin", text(values), hint, "", "", false);
    }

    private static void kuaishou(String page, String id, PlatformLive.Stream stream) throws IOException {
        JsonObject state = first(page, "window\\.__INITIAL_STATE__\\s*=\\s*", true);
        JsonObject room = obj(state, "liveroom");
        check(state, room);
        if (room == null) throw DeviceLiveHttp.unavailable();
        JsonArray entries = array(room, "playList");
        int index = number(text(room, "activeIndex"), 0);
        if (index < 0 || index >= entries.size()) throw DeviceLiveHttp.offline();
        JsonObject item = object(entries.get(index));
        JsonObject author = obj(item, "author");
        JsonObject live = obj(item, "liveStream");
        check(item, author, live, obj(item, "config"), obj(item, "status"));
        String authorId = text(author, "id");
        if (!id.equals(authorId) || obj(item, "errorType") != null || live == null) throw DeviceLiveHttp.unavailable();
        if ("false".equalsIgnoreCase(text(item, "isLiving")) || "0".equals(text(item, "isLiving"))
                || "false".equalsIgnoreCase(text(live, "living")) || "0".equals(text(live, "living"))
                || (!on(item, "isLiving") && !on(live, "living") && text(live, "id").isEmpty())) throw DeviceLiveHttp.offline();
        JsonObject urls = obj(live, "playUrls");
        if (urls == null) urls = obj(item, "playUrls");
        JsonObject avc = obj(urls, "h264");
        JsonObject set = obj(avc, "adaptationSet");
        check(urls, avc, set);
        for (int pass = 0; pass < 2; pass++) for (JsonObject row : rows(set, "representation")) {
            if (restricted(row) || on(row, "hidden") || on(row, "defaultSelect") != (pass == 0)) continue;
            add(stream, "kuaishou", text(row, "url"), "flv", "", text(row, "name"), false);
            for (JsonElement backup : array(row, "backupUrls")) add(stream, "kuaishou", text(backup), "flv", "", text(row, "name"), false);
        }
        add(stream, "kuaishou", text(live, "hlsPlayUrl"), "hls", "", "", false);
    }

    public static boolean allowedMedia(String site, HttpUrl url) {
        if (url == null || DeviceLiveHttp.secureUrl(url.toString()) == null) return false;
        String[] domains;
        switch (site) {
            case "huya": domains = new String[]{"huya.com", "huyacdn.com", "msstatic.com"}; break;
            case "douyu": domains = new String[]{"douyu.com", "douyucdn.cn", "douyucdn.com", "edgesrv.com"}; break;
            case "bilibili": domains = new String[]{"bilibili.com", "bilivideo.com", "bilivideo.cn", "biliapi.net"}; break;
            case "douyin": domains = new String[]{"douyincdn.com", "douyinliving.com", "douyin.com", "douyinvod.com"}; break;
            case "kuaishou": domains = new String[]{"kuaishou.com", "kwaicdn.com", "yximgs.com", "kwimgs.com"}; break;
            default: return false;
        }
        for (String domain : domains) if (DeviceLiveHttp.domain(url.host(), domain)) return true;
        return false;
    }

    private static void add(PlatformLive.Stream stream, String site, String raw, String protocol, String label,
                            String quality, boolean observed) {
        if (stream.candidates.size() >= 16) return;
        HttpUrl url = DeviceLiveHttp.secureUrl(raw.replace("&amp;", "&"));
        if (!allowedMedia(site, url) || (!observed && "douyu".equals(site)
                && DeviceLiveHttp.domain(url.host(), "edgesrv.com"))) return;
        String path = url.encodedPath().toLowerCase(Locale.ROOT);
        String type = path.endsWith(".m3u8") || path.endsWith(".m3u") ? "hls" : path.endsWith(".flv") ? "flv" : protocol;
        if (!"flv".equals(type) && !"hls".equals(type)) return;
        if (path.endsWith(".html") || path.endsWith("/")) return;
        for (PlatformLive.StreamCandidate candidate : stream.candidates) if (candidate.url.equals(url.toString())) return;
        stream.candidates.add(new PlatformLive.StreamCandidate(label.isEmpty() ? url.host() : label, type, url.toString(), quality));
    }

    static String playerOrigin(String site) {
        return "huya".equals(site) ? "https://m.huya.com" : "douyu".equals(site) ? "https://www.douyu.com" : null;
    }

    static boolean validRoomMedia(String site, String id, String value) {
        HttpUrl url = DeviceLiveHttp.secureUrl(value);
        if (!allowedMedia(site, url)) return false;
        String name = url.pathSegments().get(url.pathSegments().size() - 1);
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".flv") && !lower.endsWith(".m3u8")) return false;
        if ("huya".equals(site)) return url.host().endsWith(".huya.com") && url.encodedPath().startsWith("/src/");
        return "douyu".equals(site) && name.startsWith(id) && name.length() > id.length()
                && !Character.isDigit(name.charAt(id.length()));
    }
}
