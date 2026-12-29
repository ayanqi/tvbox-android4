package com.tvbox.android44.data.repository;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class TitleSuggestionRepositoryTest {
    private MockWebServer server;
    private TitleSuggestionRepository repository;

    public static TitleSuggestionRepository fixture(HttpUrl endpoint) {
        return new TitleSuggestionRepository(new OkHttpClient(), endpoint);
    }

    @Before public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        repository = fixture(server.url("/"));
    }

    @After public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test public void requestEncodesKeywordAndOnlyKeepsFiveOrderedValidTitles() throws Exception {
        server.enqueue(new MockResponse().setBody("\uFEFF{\"data\":[null,42,"
                + "{\"name\":17},{\"name\":true},{\"name\":\" \\u0000bad \"},"
                + "{\"name\":\"" + repeat('x', 101) + "\"},{\"name\":\"   \"},"
                + "{\"name\":\" Title \",\"url\":\"https://example.test/play\"},{\"name\":\"title\"},"
                + "{\"name\":\"阿甘正传\"},{\"name\":\"Three\"},{\"name\":\"Four\"},{\"name\":\"Five\"},{\"name\":\"Six\"}],"
                + "\"code\":\"A00000\"}"));
        assertEquals(Arrays.asList("Title", "阿甘正传", "Three", "Four", "Five"), titles("  阿甘 & AGZZ  "));
        RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("GET", request.getMethod());
        assertEquals("mobile", request.getRequestUrl().queryParameter("if"));
        assertEquals("阿甘 & AGZZ", request.getRequestUrl().queryParameter("key"));
        assertEquals(2, request.getRequestUrl().querySize());
        assertEquals("application/json", request.getHeader("Accept"));
        assertNull(request.getHeader("Cookie"));
        assertNull(request.getHeader("Authorization"));
    }

    @Test public void blankOversizedAndControlKeywordsNeverReachServer() {
        for (String keyword : new String[]{" ", "\u0000A", "A\nB", repeat('a', 81)}) {
            assertNull(repository.suggest(keyword, ignored -> fail("No callback expected")));
        }
        assertEquals(0, server.getRequestCount());
    }

    @Test public void invalidBodyAndChunkedOversizeSilentlyReturnEmpty() throws Exception {
        for (String body : new String[]{"[]", "{\"code\":\"A00001\",\"data\":[]}",
                "{\"code\":\"A00000\",\"data\":{}}", "{\"code\":\"A00000\",\"data\":[",
                "{code:'A00000',data:[{name:'no'}]}",
                "{\"code\":\"A00000\",\"data\":[{\"name\":\"no\"}]}{}"}) {
            server.enqueue(new MockResponse().setBody(body));
            assertEquals(Collections.emptyList(), titles("A"));
        }
        server.enqueue(new MockResponse().setChunkedBody(repeat('x', 128 * 1024 + 1), 1024));
        assertEquals(Collections.emptyList(), titles("A"));
        assertEquals(7, server.getRequestCount());
    }

    @Test public void redirect503AndTimeoutDoNotRetry() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "/redirected"));
        assertTrue(titles("A").isEmpty());
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "0"));
        assertTrue(titles("A").isEmpty());
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        assertTrue(titles("A").isEmpty());
        assertEquals(3, server.getRequestCount());
    }

    private List<String> titles(String keyword) throws Exception {
        CompletableFuture<List<String>> result = new CompletableFuture<>();
        assertNotNull(repository.suggest(keyword, result::complete));
        return result.get(4, TimeUnit.SECONDS);
    }

    private static String repeat(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }
}
