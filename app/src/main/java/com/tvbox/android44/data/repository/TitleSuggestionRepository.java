package com.tvbox.android44.data.repository;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.tvbox.android44.data.remote.HttpClients;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

/** Isolated title lookup. No source settings, playback data, or search results enter this request. */
public final class TitleSuggestionRepository {
    private static final int MAX_BODY = 128 * 1024;
    private static final int MAX_TITLES = 5;
    private static final HttpUrl ENDPOINT = HttpUrl.get("https://suggest.video.iqiyi.com/");
    private final OkHttpClient client;
    private final HttpUrl endpoint;

    public interface Listener {
        /** Called on the network dispatcher; returns an empty list on failure. */
        void onTitles(List<String> titles);
    }

    public TitleSuggestionRepository() {
        this(HttpClients.client(), ENDPOINT);
    }

    TitleSuggestionRepository(OkHttpClient base, HttpUrl endpoint) {
        client = base.newBuilder()
                .callTimeout(2, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .addNetworkInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    // OkHttp 3 can repeat a 503 with Retry-After: 0 even when connection retries are off.
                    return response.code() == 503 ? response.newBuilder().removeHeader("Retry-After").build() : response;
                })
                .build();
        this.endpoint = endpoint;
    }

    /** Null means invalid, with no HTTP call and no callback. */
    public Call suggest(String query, Listener listener) {
        String keyword = normalizeKeyword(query);
        if (keyword == null) return null;
        HttpUrl url = endpoint.newBuilder().addQueryParameter("if", "mobile")
                .addQueryParameter("key", keyword).build();
        Call call = client.newCall(new Request.Builder().url(url).header("Accept", "application/json").build());
        call.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                listener.onTitles(Collections.emptyList());
            }

            @Override public void onResponse(Call call, Response response) {
                List<String> titles;
                try (Response result = response) {
                    titles = readTitles(result);
                } catch (IOException | IllegalStateException e) {
                    titles = Collections.emptyList();
                }
                if (!call.isCanceled()) listener.onTitles(titles);
            }
        });
        return call;
    }

    public static String normalizeKeyword(CharSequence query) {
        return clean(query, 80);
    }

    private static String clean(CharSequence value, int limit) {
        if (value == null) return null;
        int first = 0, end = value.length();
        while (first < end && isPadding(value.charAt(first))) first++;
        while (end > first && isPadding(value.charAt(end - 1))) end--;
        if (end == first || end - first > limit) return null;
        for (int i = first; i < end; i++) if (Character.isISOControl(value.charAt(i))) return null;
        return value.subSequence(first, end).toString();
    }

    private static boolean isPadding(char c) {
        return !Character.isISOControl(c) && (Character.isWhitespace(c) || Character.isSpaceChar(c));
    }

    private static List<String> readTitles(Response response) throws IOException {
        ResponseBody body = response.body();
        if (!response.isSuccessful() || body == null || body.contentLength() > MAX_BODY) {
            return Collections.emptyList();
        }
        BufferedSource source = body.source();
        if (source.request(MAX_BODY + 1L)) return Collections.emptyList();
        List<String> titles = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean success = false, dataArray = false;
        try (JsonReader reader = new JsonReader(new StringReader(source.readUtf8()))) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) return Collections.emptyList();
            reader.beginObject();
            while (reader.hasNext()) {
                String field = reader.nextName();
                if ("code".equals(field) && reader.peek() == JsonToken.STRING) {
                    success = "A00000".equals(reader.nextString());
                } else if ("data".equals(field) && reader.peek() == JsonToken.BEGIN_ARRAY) {
                    dataArray = true;
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (titles.size() == MAX_TITLES || reader.peek() != JsonToken.BEGIN_OBJECT) {
                            reader.skipValue();
                            continue;
                        }
                        reader.beginObject();
                        String title = null;
                        while (reader.hasNext()) {
                            if ("name".equals(reader.nextName()) && reader.peek() == JsonToken.STRING) {
                                title = clean(reader.nextString(), 100);
                            } else {
                                reader.skipValue();
                            }
                        }
                        reader.endObject();
                        if (title != null && seen.add(title.toLowerCase(Locale.ROOT))) titles.add(title);
                    }
                    reader.endArray();
                } else {
                    if ("code".equals(field)) success = false;
                    if ("data".equals(field)) dataArray = false;
                    reader.skipValue();
                }
            }
            reader.endObject();
            return success && dataArray && reader.peek() == JsonToken.END_DOCUMENT
                    ? titles : Collections.emptyList();
        }
    }
}
