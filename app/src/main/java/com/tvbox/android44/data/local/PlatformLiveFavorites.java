package com.tvbox.android44.data.local;

import android.content.Context;
import android.content.SharedPreferences;

import com.tvbox.android44.domain.model.PlatformLive;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PlatformLiveFavorites {
    private final SharedPreferences preferences;
    private final Map<String, PlatformLive.Room> rooms = new LinkedHashMap<>();

    public PlatformLiveFavorites(Context context) {
        preferences = context.getSharedPreferences("platform_live_favorites", Context.MODE_PRIVATE);
        try {
            JSONArray saved = new JSONArray(preferences.getString("rooms", "[]"));
            for (int index = 0; index < saved.length(); index++) {
                JSONObject item = saved.optJSONObject(index);
                if (item == null) continue;
                String site = item.optString("site");
                String id = item.optString("id");
                if (site.isEmpty() || id.isEmpty()) continue;
                PlatformLive.Room room = new PlatformLive.Room(site, id, item.optString("title"),
                        item.optString("cover"), item.optString("anchor"), "", -1, false);
                rooms.put(room.dedupeKey(), room);
            }
        } catch (JSONException ignored) {
        }
    }

    public List<PlatformLive.Room> all() {
        return new ArrayList<>(rooms.values());
    }

    public boolean contains(PlatformLive.Room room) {
        return rooms.containsKey(room.dedupeKey());
    }

    public boolean toggle(PlatformLive.Room room) {
        Map<String, PlatformLive.Room> next = new LinkedHashMap<>(rooms);
        if (next.remove(room.dedupeKey()) == null) next.put(room.dedupeKey(), room);
        JSONArray saved = new JSONArray();
        try {
            for (PlatformLive.Room item : next.values()) {
                saved.put(new JSONObject().put("site", item.siteId).put("id", item.roomId)
                        .put("title", item.title).put("cover", item.coverUrl).put("anchor", item.anchorName));
            }
        } catch (JSONException ignored) {
            return false;
        }
        preferences.edit().putString("rooms", saved.toString()).apply();
        rooms.clear();
        rooms.putAll(next);
        return true;
    }
}
