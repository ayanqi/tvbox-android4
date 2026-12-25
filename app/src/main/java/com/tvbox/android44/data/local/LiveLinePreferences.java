package com.tvbox.android44.data.local;

import android.content.Context;
import android.content.SharedPreferences;

import com.tvbox.android44.domain.model.LiveChannel;

import org.json.JSONArray;

import okio.ByteString;

/** Local preference for the last line that played steadily on an IPTV channel. */
public final class LiveLinePreferences {
    private final SharedPreferences prefs;

    public LiveLinePreferences(Context context) {
        prefs = context.getSharedPreferences("live_line_preferences", Context.MODE_PRIVATE);
    }

    public int preferredIndex(String source, LiveChannel channel) {
        String saved = prefs.getString(channelKey(source, channel), null);
        if (saved != null) {
            for (int i = 0; i < channel.lines.size(); i++) {
                if (saved.equals(fingerprint(channel.lines.get(i).url))) return i;
            }
        }
        return 0;
    }

    public void recordStableLine(String source, LiveChannel channel, String url) {
        String key = channelKey(source, channel);
        String line = fingerprint(url);
        if (!line.equals(prefs.getString(key, null))) prefs.edit().putString(key, line).apply();
    }

    private static String channelKey(String source, LiveChannel channel) {
        return fingerprint(new JSONArray().put(source).put(channel.groupName).put(channel.name).toString());
    }

    private static String fingerprint(String text) {
        return ByteString.encodeUtf8(text).sha256().hex();
    }
}
