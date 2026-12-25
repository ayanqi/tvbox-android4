package com.tvbox.android44.data.remote;

import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonIOException;
import com.google.gson.JsonSyntaxException;
import com.google.gson.stream.JsonReader;
import com.tvbox.android44.data.remote.dto.VodResponseDto;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.HomeFilters;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringReader;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.Request;

/**
 * MacCMS V10 JSON VOD 客户端（统一 GET；参数必须 URL encode）。
 * Base URL 必须以 '/' 结尾后再使用。
 */
public class MacCmsClient {

    private static final Gson GSON = new Gson();

    public static class MacCmsException extends IOException {
        public final int kind;

        public MacCmsException(int kind, String message) {
            super(message);
            this.kind = kind;
        }
    }

    /**
     * 执行一次 MacCMS 查询。
     *
     * @param source    带有顺序地址列表的数据源
     * @param wd        搜索词（可空）
     * @param typeId    分类（可空）
     * @param ids       详情 id（可空，优先）
     * @param hours     最近更新小时（<=0 忽略）
     * @param timeoutMs 整体超时
     */
    public VodResponseDto query(ApiLine source, @Nullable String wd, @Nullable String typeId,
                                @Nullable String ids, int hours, long timeoutMs,
                                @Nullable CancelScope scope) throws IOException {
        return request(source, "detail", 1, typeId, wd, ids, hours, HomeFilters.NONE, timeoutMs, scope);
    }

    public VodResponseDto queryPage(ApiLine source, int page, @Nullable String typeId,
                                    long timeoutMs, @Nullable CancelScope scope) throws IOException {
        return queryPage(source, page, typeId, HomeFilters.NONE, timeoutMs, scope);
    }

    public VodResponseDto queryPage(ApiLine source, int page, @Nullable String typeId,
                                    HomeFilters filters, long timeoutMs, @Nullable CancelScope scope) throws IOException {
        return request(source, "detail", page, typeId, null, null, 0, filters, timeoutMs, scope);
    }

    public VodResponseDto listCategories(ApiLine source, long timeoutMs,
                                         @Nullable CancelScope scope) throws IOException {
        return request(source, "list", 1, null, null, null, 0, HomeFilters.NONE, timeoutMs, scope);
    }

    private VodResponseDto request(ApiLine source, String action, int page, @Nullable String typeId,
                                   @Nullable String wd, @Nullable String ids, int hours,
                                   HomeFilters filters, long timeoutMs,
                                   @Nullable CancelScope scope) throws IOException {
        List<String> addresses = source.addresses();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        IOException failure = new SocketTimeoutException("source timeout");
        for (int i = 0; i < addresses.size(); i++) {
            if ((scope != null && scope.isCancelled()) || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Cancelled");
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw failure;
            // Reserve a share of the deadline for each still-untried address.
            long budget = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining / (addresses.size() - i)));
            HttpUrl base = addresses.get(i) == null ? null : HttpUrl.parse(addresses.get(i));
            if (base == null) {
                failure = new IOException("Invalid source address");
                continue;
            }
            Request request = buildRequest(base, action, page, typeId, wd, ids, hours, filters);
            try {
                VodResponseDto dto = parseBody(SourceRequestGate.execute(request, budget, scope));
                if ("list".equals(action) ? dto.classList == null || dto.classList.isEmpty()
                        : dto.list == null || (ids != null && !ids.isEmpty() && dto.list.isEmpty())) {
                    throw new MacCmsException(0, "response missing requested data");
                }
                return dto;
            } catch (IOException error) {
                failure = error;
            }
        }
        throw failure;
    }

    private Request buildRequest(HttpUrl base, String action, int page, @Nullable String typeId,
                                 @Nullable String wd, @Nullable String ids, int hours, HomeFilters filters) {
        HttpUrl.Builder url = base.newBuilder().setQueryParameter("ac", action)
                .setQueryParameter("pg", String.valueOf(page)).fragment(null);
        if (ids != null && !ids.isEmpty()) {
            url.setQueryParameter("ids", ids);
        }
        if (wd != null && !wd.trim().isEmpty()) {
            url.setQueryParameter("wd", wd.trim());
        }
        if (typeId != null && !typeId.isEmpty()) {
            url.setQueryParameter("t", typeId);
        }
        if (hours > 0) {
            url.setQueryParameter("h", String.valueOf(hours));
        }
        if (filters.year != null) url.setQueryParameter("year", filters.year);
        if (filters.area != null) url.setQueryParameter("area", filters.area);
        if (filters.genre != null) url.setQueryParameter("class", filters.genre);
        return new Request.Builder().url(url.build()).get().build();
    }

    static VodResponseDto parseBody(String body) throws IOException {
        if (body == null) {
            throw new MacCmsException(0, "empty body");
        }
        String s = body;
        if (s.startsWith("\uFEFF")) {
            s = s.substring(1);
        }
        s = s.trim();
        if (s.isEmpty()) {
            throw new MacCmsException(0, "empty body");
        }
        // 去掉 PHP 调试输出等前置噪声
        int brace = s.indexOf('{');
        if (brace > 0) {
            s = s.substring(brace);
        }
        try {
            JsonReader reader = new JsonReader(new StringReader(s));
            reader.setLenient(true);
            VodResponseDto dto = GSON.fromJson(reader, VodResponseDto.class);
            if (dto == null) {
                throw new MacCmsException(0, "null dto");
            }
            return dto;
        } catch (JsonSyntaxException e) {
            throw new MacCmsException(0, "parse error");
        } catch (JsonIOException e) {
            throw new MacCmsException(0, "io error");
        }
    }

    static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException error) {
            throw new AssertionError(error);
        }
    }
}
