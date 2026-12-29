package com.tvbox.android44.data.remote;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.tvbox.android44.domain.model.PlatformLive;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import okhttp3.HttpUrl;

import static com.tvbox.android44.data.remote.DeviceLiveJson.*;

/** Read-only adapters for the public platform directories. */
public final class DeviceLiveDirectory {
    static final String DOUYU = "https://www.douyu.com/";
    static final String HUYA = "https://www.huya.com/";
    static final String BILI = "https://api.live.bilibili.com/";
    static final String BILI_ROOM = "https://live.bilibili.com/";
    static final String DOUYIN = "https://live.douyin.com/";
    static final String KUAISHOU = "https://live.kuaishou.com/";
    private static final String RECOMMENDED = "recommended";

    public interface Fetch {
        String get(String url, String referer, CancelScope scope) throws IOException;
    }

    private final Fetch fetch;

    public DeviceLiveDirectory(Fetch fetch) { this.fetch = fetch; }

    public List<PlatformLive.Site> sites() {
        return Arrays.asList(new PlatformLive.Site("douyu", "斗鱼", ""),
                new PlatformLive.Site("huya", "虎牙", ""),
                new PlatformLive.Site("bilibili", "哔哩哔哩", ""),
                new PlatformLive.Site("douyin", "抖音", ""),
                new PlatformLive.Site("kuaishou", "快手", ""));
    }

    public List<PlatformLive.Category> categories(String site, String parent, CancelScope scope) throws IOException {
        if (!known(site)) throw DeviceLiveHttp.unavailable();
        boolean root = parent == null || parent.isEmpty();
        List<PlatformLive.Category> out = new ArrayList<>();
        if (root || RECOMMENDED.equals(parent)) {
            out.add(new PlatformLive.Category(RECOMMENDED, root ? "" : parent, root ? "推荐" : "推荐直播", ""));
        } else if (!categoryId(parent)) throw DeviceLiveHttp.unavailable();
        if (RECOMMENDED.equals(parent)) return out;
        if ("huya".equals(site) || "kuaishou".equals(site)) {
            boolean huya = "huya".equals(site);
            if (root) {
                String[] ids = huya ? new String[]{"1", "2", "3", "8"} : new String[]{"1", "2", "4", "6"};
                String[] labels = huya ? new String[]{"网游", "单机", "手游", "娱乐"}
                        : new String[]{"热门", "网游", "手游", "娱乐"};
                for (int i = 0; i < ids.length; i++) add(out, ids[i], "", labels[i], "");
            } else if (huya) {
                for (JsonObject row : rows(api(fetch.get("https://live.cdn.huya.com/liveconfig/game/bussLive?bussType="
                        + parent, HUYA, scope)), "data")) {
                    String id = text(obj(row, "gid"), "value");
                    if (id.isEmpty()) id = text(row, "gid");
                    add(out, id.split(",", 2)[0].replaceFirst("\\.0+$", ""), parent, text(row, "gameFullName"), "");
                }
            } else {
                JsonObject data = obj(api(fetch.get(KUAISHOU + "live_api/category/data?type=" + parent
                        + "&page=1&size=50", KUAISHOU, scope)), "data");
                for (JsonObject row : rows(data, "list")) add(out, text(row, "id"), parent, text(row, "name"), text(row, "poster"));
            }
        } else if ("douyu".equals(site)) {
            String origin = "https://m.douyu.com/";
            JsonObject data = obj(api(fetch.get(origin + "api/cate/list", origin, scope)), "data");
            if (data == null) throw DeviceLiveHttp.unavailable();
            for (JsonObject row : rows(data, root ? "cate1Info" : "cate2Info")) {
                if (root) add(out, text(row, "cate1Id"), "", text(row, "cate1Name"), "");
                else if (parent.equals(text(row, "cate1Id"))) {
                    add(out, text(row, "cate2Id"), parent, text(row, "cate2Name"), text(row, "icon", "pic"));
                }
            }
        } else if ("bilibili".equals(site)) {
            JsonObject data = api(fetch.get(BILI + "room/v1/Area/getList?need_entrance=1&parent_id=0", BILI_ROOM, scope));
            for (JsonObject row : rows(data, "data")) {
                String id = text(row, "id");
                if (root) add(out, id, "", text(row, "name"), text(row, "pic"));
                else if (parent.equals(id)) for (JsonObject child : rows(row, "list")) {
                    add(out, id + ":" + text(child, "id"), parent, text(child, "name"), text(child, "pic"));
                }
            }
        } else {
            String boot = bootstrap(fetch.get(DOUYIN, DOUYIN, scope));
            List<JsonElement> entries = staticValues(boot, "\"liveCategoryData\"\\s*:\\s*", '[', false);
            if (entries.isEmpty()) entries = staticValues(boot, "\"[^\"]{0,24}CategoryData\"\\s*:\\s*", '[', false);
            if (entries.isEmpty()) throw DeviceLiveHttp.unavailable();
            for (JsonObject row : objects(entries.get(0).getAsJsonArray())) {
                JsonObject part = obj(row, "partition");
                String id = douyinCategory(part, "1");
                String label = text(part, "title", "name");
                if (root) add(out, id, "", label, "");
                else if (id.equals(parent)) {
                    add(out, id, parent, label, "");
                    for (JsonObject sub : rows(row, "sub_partition")) {
                        JsonObject child = obj(sub, "partition");
                        add(out, douyinCategory(child, id.split(",", 2)[1]), parent, text(child, "title", "name"), "");
                    }
                }
            }
        }
        if (out.isEmpty()) throw DeviceLiveHttp.unavailable();
        return out;
    }

    public PlatformLive.RoomsPage rooms(String site, String category, int page, CancelScope scope) throws IOException {
        int p = Math.max(1, Math.min(10000, page));
        boolean recommended = RECOMMENDED.equals(category);
        if (!recommended && !categoryId(category)) throw DeviceLiveHttp.unavailable();
        PlatformLive.RoomsPage out = new PlatformLive.RoomsPage();
        out.page = p;
        switch (site) {
            case "douyu": {
                String path = recommended ? "japi/weblist/apinc/allpage/6/" : "gapi/rkc/directory/mixList/2_" + category + "/";
                JsonObject data = data(fetch.get(DOUYU + path + p, DOUYU + "directory", scope));
                out.hasMore = p < number(text(data, "pgcnt"), p);
                for (JsonObject row : rows(data, "rl")) if (recommended || "1".equals(text(row, "type"))) {
                    room(out, site, text(row, "rid"), text(row, "rn"), text(row, "nn"), text(row, "rs16"), text(row, "ol"));
                }
                break;
            }
            case "huya": {
                JsonObject data = data(fetch.get(HUYA + "cache.php?m=LiveList&do=getLiveListByPage&tagAll=0&page=" + p
                        + (recommended ? "" : "&gameId=" + category), HUYA, scope));
                out.hasMore = p < number(text(data, "totalPage"), p);
                for (JsonObject row : rows(data, "datas")) room(out, site, text(row, "profileRoom"),
                        text(row, "introduction", "roomName"), text(row, "nick"), text(row, "screenshot"), text(row, "totalCount"));
                break;
            }
            case "bilibili": {
                String[] ids = (recommended ? "2:0" : category).split(":", 2);
                JsonObject root = api(fetch.get(BILI + "room/v1/Area/getRoomList?platform=web&parent_area_id=" + ids[0]
                        + "&area_id=" + (ids.length == 2 ? ids[1] : "0") + "&page=" + p + "&page_size=30", BILI_ROOM, scope));
                JsonElement raw = value(root, "data");
                if (raw == null || !raw.isJsonArray()) throw DeviceLiveHttp.unavailable();
                List<JsonObject> rows = rows(root, "data");
                out.hasMore = rows.size() >= 30;
                for (JsonObject row : rows) room(out, site, text(row, "roomid"), text(row, "title"), text(row, "uname"),
                        text(row, "cover", "user_cover", "system_cover"), text(row, "online"));
                break;
            }
            case "douyin": {
                if (p != 1) return out;
                String[] ids = (recommended ? "720,1" : category).split(",", 2);
                String boot = bootstrap(fetch.get(DOUYIN + "categorynew/" + (ids.length == 2 ? ids[1] : "1") + "_" + ids[0], DOUYIN, scope));
                JsonObject data = first(boot, "\"roomsData\"\\s*:\\s*", false);
                if (data == null || !data.has("data")) throw DeviceLiveHttp.unavailable();
                for (JsonObject row : rows(data, "data")) {
                    JsonObject live = obj(row, "room");
                    JsonObject owner = obj(live, "owner");
                    String id = text(row, "web_rid");
                    com.google.gson.JsonArray covers = array(obj(live, "cover"), "url_list");
                    room(out, site, id.isEmpty() ? text(owner, "web_rid") : id, text(live, "title"),
                            text(owner, "nickname"), covers.size() == 0 ? "" : text(covers.get(0)),
                            text(obj(live, "room_view_stats"), "display_value", "display_short"));
                }
                break;
            }
            case "kuaishou": {
                String id = recommended ? "1" : category;
                JsonObject data = data(fetch.get(KUAISHOU + "live_api/" + (id.length() < 7 ? "gameboard" : "non-gameboard")
                        + "/list?filterType=0&pageSize=20&gameId=" + id + "&page=" + p, KUAISHOU, scope));
                List<JsonObject> rows = rows(data, "list");
                out.hasMore = !data.has("hasMore") ? rows.size() >= 20 : on(data, "hasMore");
                for (JsonObject row : rows) {
                    JsonObject author = obj(row, "author");
                    String idValue = text(author, "id");
                    room(out, site, idValue.isEmpty() ? text(row, "authorId", "userId") : idValue, text(row, "caption", "title"),
                            text(author, "name"), text(row, "poster"), text(row, "watchingCount"));
                }
                break;
            }
            default: throw DeviceLiveHttp.unavailable();
        }
        Set<String> seen = new HashSet<>();
        for (java.util.Iterator<PlatformLive.Room> it = out.rooms.iterator(); it.hasNext();) {
            if (!seen.add(it.next().roomId)) it.remove();
        }
        out.hasMore &= !out.rooms.isEmpty() && p < 10000;
        return out;
    }

    private static JsonObject data(String body) throws IOException {
        JsonObject data = obj(api(body), "data");
        if (data == null) throw DeviceLiveHttp.unavailable();
        return data;
    }

    static boolean known(String site) {
        return Arrays.asList("douyu", "huya", "bilibili", "douyin", "kuaishou").contains(site);
    }

    static boolean roomId(String site, String id) {
        return id != null && ("kuaishou".equals(site) ? id.matches("[A-Za-z0-9_-]{1,80}")
                : id.matches("[1-9][0-9]{0,19}"));
    }

    private static boolean categoryId(String id) { return id != null && id.matches("[0-9]{1,20}(?:[,:][0-9]{1,20})?"); }

    private static String douyinCategory(JsonObject part, String fallback) {
        String type = text(part, "type");
        return text(part, "id_str", "id") + "," + (type.isEmpty() ? fallback : type);
    }

    private static void add(List<PlatformLive.Category> out, String id, String parent, String title, String cover) {
        if (!categoryId(id) || title.trim().isEmpty()) return;
        for (PlatformLive.Category item : out) if (item.id.equals(id)) return;
        out.add(new PlatformLive.Category(id, parent, title, image(cover)));
    }

    private static void room(PlatformLive.RoomsPage out, String site, String id, String name, String anchor, String cover, String count) {
        if (!roomId(site, id)) return;
        out.rooms.add(new PlatformLive.Room(site, id, name.isEmpty() ? "直播间 " + id : name, image(cover),
                anchor, "", Math.max(0, number(count, 0)), true));
    }

    private static String image(String value) {
        HttpUrl url = DeviceLiveHttp.secureUrl(value.startsWith("//") ? "https:" + value : value);
        return url == null ? "" : url.toString();
    }
}
