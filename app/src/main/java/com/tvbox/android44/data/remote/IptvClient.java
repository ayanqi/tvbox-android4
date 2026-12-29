package com.tvbox.android44.data.remote;

import androidx.annotation.Nullable;

import com.tvbox.android44.common.AppConstants;

import java.io.IOException;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** IPTV 文本源下载。 */
public class IptvClient {
    public static final int MAX_LIST_BYTES = 8 * 1024 * 1024;

    public String getText(String url, @Nullable CancelScope scope) throws IOException {
        return getText(url, scope, AppConstants.LIVE_LIST_TIMEOUT_MS);
    }

    public String getText(String url, @Nullable CancelScope scope, long timeoutMs) throws IOException {
        Request request = new Request.Builder().url(url).get().build();
        try (Response response = HttpExecutor.executeForStream(
                HttpClients.withTimeout(timeoutMs), request, scope)) {
            ResponseBody body = response.body();
            if (body == null || body.contentLength() > MAX_LIST_BYTES
                    || body.source().request(MAX_LIST_BYTES + 1L)) {
                throw new IOException("Invalid IPTV list size");
            }
            String text = body.string();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        }
    }
}
