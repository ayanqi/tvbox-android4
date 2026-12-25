package com.tvbox.android44.data.repository;

import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.HomeFilters;
import com.tvbox.android44.domain.model.PagedMovies;
import com.tvbox.android44.testutil.AsyncTest;
import okhttp3.mockwebserver.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class MovieRepositoryAsyncTest {
    private MockWebServer server;
    private ExecutorService parentPool, childPool;
    private MovieRepository repo;
    private ApiLine api;

    @Before public void setUp() throws Exception {
        server = new MockWebServer(); server.start();
        parentPool = Executors.newSingleThreadExecutor(); childPool = Executors.newFixedThreadPool(3);
        repo = new MovieRepository(parentPool, childPool);
        api = new ApiLine("test", "测试", server.url("/api/").toString(), false);
    }
    @After public void tearDown() throws Exception {
        parentPool.shutdownNow(); childPool.shutdownNow(); TvBoxApp.get().executors().shutdown(); server.shutdown();
    }
    private static String body(String id) {
        return "{\"page\":1,\"pagecount\":2,\"total\":2,\"list\":[{\"vod_id\":\"" + id + "\",\"type_id\":1,\"vod_name\":\"测试影片\"}]}";
    }

    @Test public void categoryAggregationCompletesWithSingleParentWorkerAndPartialFailure() throws Exception {
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) {
                String type = request.getRequestUrl().queryParameter("t");
                if ("bad".equals(type)) return new MockResponse().setResponseCode(503);
                return new MockResponse().setBody(body(type));
            }
        });
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Result<PagedMovies>> result = new AtomicReference<>();
        repo.fetchByCategories(api, Arrays.asList("1", "2", "bad"), 1, r -> { result.set(r); done.countDown(); });
        AsyncTest.await(done);
        assertTrue(result.get().isSuccess());
        assertEquals(2, result.get().data().movies.size());
        assertEquals(3, server.getRequestCount());
        assertFalse(repo.isCoolingDown(api, System.currentTimeMillis()));
    }

    @Test public void filtersAreEncodedOnEveryPageAndKeepAnIndependentCache() throws Exception {
        String supported = "https://api.ffzyapi.com/api.php/provide/vod/";
        assertEquals(HomeFilters.YEAR | HomeFilters.AREA | HomeFilters.GENRE,
                HomeFilters.supportedBy(new ApiLine("video", "Video", supported, false)));
        assertEquals(0, HomeFilters.supportedBy(new ApiLine("video", "Video",
                Arrays.asList(supported, api.baseUrl), false)));
        HomeFilters selected = new HomeFilters("2025", "中国大陆", "剧情 & 冒险");
        server.enqueue(new MockResponse().setBody(body("1")));
        server.enqueue(new MockResponse().setBody(body("2")));
        server.enqueue(new MockResponse().setBody(body("3")));
        for (int page : new int[]{1, 2}) {
            CountDownLatch done = new CountDownLatch(1);
            repo.fetchByCategories(api, Arrays.asList("7"), page, selected, value -> done.countDown());
            AsyncTest.await(done);
            okhttp3.HttpUrl url = server.takeRequest(1, TimeUnit.SECONDS).getRequestUrl();
            assertEquals(String.valueOf(page), url.queryParameter("pg"));
            assertEquals("7", url.queryParameter("t"));
            assertEquals("2025", url.queryParameter("year"));
            assertEquals("中国大陆", url.queryParameter("area"));
            assertEquals("剧情 & 冒险", url.queryParameter("class"));
        }
        CountDownLatch unfiltered = new CountDownLatch(1);
        AtomicReference<Result<PagedMovies>> result = new AtomicReference<>();
        repo.fetchByCategory(api, "7", 1, value -> {
            result.set(value);
            unfiltered.countDown();
        });
        AsyncTest.await(unfiltered);
        assertEquals("3", result.get().data().movies.get(0).id);
        okhttp3.HttpUrl url = server.takeRequest(1, TimeUnit.SECONDS).getRequestUrl();
        assertNull(url.queryParameter("year"));
        assertNull(url.queryParameter("area"));
        assertNull(url.queryParameter("class"));
    }

    @Test public void cancellingOneSubscriberKeepsSharedRequestForOtherCaller() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                entered.countDown(); release.await(5, TimeUnit.SECONDS);
                return new MockResponse().setBody(body("1"));
            }
        });
        AtomicInteger cancelledCallbacks = new AtomicInteger();
        MovieRepository.Request first = repo.fetchHome(api, 1, r -> cancelledCallbacks.incrementAndGet());
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Result<PagedMovies>> result = new AtomicReference<>();
        repo.fetchHome(api, 1, r -> { result.set(r); done.countDown(); });
        first.cancel(); release.countDown(); AsyncTest.await(done);
        assertTrue(result.get().isSuccess());
        assertEquals(1, server.getRequestCount());
        assertEquals(0, cancelledCallbacks.get());
    }

    @Test public void cancellationAbortsIoWithoutPuttingSourceIntoCooldown() throws Exception {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        CancelScope scope = new CancelScope();
        Future<Result<PagedMovies>> search = parentPool.submit(() -> repo.searchSync(api, "标题 & 空格", 1, scope, 3000));
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull(request);
        assertEquals("标题 & 空格", request.getRequestUrl().queryParameter("wd"));
        scope.cancel();
        assertTrue(search.get(5, TimeUnit.SECONDS) instanceof Result.Cancelled);
        assertFalse(repo.isCoolingDown(api, System.currentTimeMillis()));
    }

    @Test public void timeoutReturnsFailureAndCoolsOnlyFailedSource() {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        Result<PagedMovies> result = repo.searchSync(api, "慢源", 1, new CancelScope(), 150);
        assertTrue(result.isFailure());
        assertEquals(com.tvbox.android44.common.ErrorKind.TIMEOUT, result.asFailure().kind);
        assertTrue(repo.isCoolingDown(api, System.currentTimeMillis()));
        assertFalse(repo.isCoolingDown(new ApiLine(api.id, api.name, server.url("/new/").toString(), false),
                System.currentTimeMillis()));
    }

    @Test public void triesMirrorWithinBudgetAndDoesNotReuseCacheForUpdatedAddresses() throws Exception {
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        server.enqueue(new MockResponse().setBody(body("1")));
        ApiLine withMirror = new ApiLine(api.id, api.name,
                Arrays.asList(server.url("/slow/").toString(), server.url("/mirror/").toString()), false);
        Result<PagedMovies> mirrored = repo.searchSync(withMirror, "title", 1, new CancelScope(), 2500);
        assertTrue(mirrored.isSuccess());
        assertEquals("1", mirrored.data().movies.get(0).id);
        assertEquals("/slow/", server.takeRequest(1, TimeUnit.SECONDS).getRequestUrl().encodedPath());
        assertEquals("/mirror/", server.takeRequest(1, TimeUnit.SECONDS).getRequestUrl().encodedPath());

        server.enqueue(new MockResponse().setBody(body("2")));
        ApiLine refreshed = new ApiLine(api.id, api.name, server.url("/refreshed/").toString(), false);
        Result<PagedMovies> updated = repo.searchSync(refreshed, "title", 1, new CancelScope(), 2500);
        assertTrue(updated.isSuccess());
        assertEquals("2", updated.data().movies.get(0).id);
        assertEquals("/refreshed/", server.takeRequest(1, TimeUnit.SECONDS).getRequestUrl().encodedPath());
    }

    @Test public void concurrentClientsShareThreeRequestLimit() throws Exception {
        AtomicInteger active = new AtomicInteger(), max = new AtomicInteger();
        CountDownLatch firstThree = new CountDownLatch(3), release = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                int count = active.incrementAndGet(); max.accumulateAndGet(count, Math::max);
                firstThree.countDown(); release.await(5, TimeUnit.SECONDS);
                active.decrementAndGet(); return new MockResponse().setBody(body("1"));
            }
        });
        ExecutorService callers = Executors.newFixedThreadPool(6);
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 6; i++) {
                final String q = "q" + i;
                futures.add(callers.submit(() -> assertTrue(repo.searchSync(api, q, 1, new CancelScope(), 5000).isSuccess())));
            }
            assertTrue(firstThree.await(5, TimeUnit.SECONDS));
            assertEquals(3, server.getRequestCount());
            release.countDown();
            for (Future<?> future : futures) future.get(6, TimeUnit.SECONDS);
            assertEquals(3, max.get());
        } finally { release.countDown(); callers.shutdownNow(); }
    }
}
