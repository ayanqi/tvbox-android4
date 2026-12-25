package com.tvbox.android44.data.local;

import android.content.Context;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.domain.model.WatchHistoryItem;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class VodCacheTest {
    private VodCache cache;
    private MockWebServer server;
    private Context context;

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        server = new MockWebServer();
        server.start();
        cache = new VodCache(context);
    }

    @After public void cleanup() throws Exception {
        cache.close();
        server.shutdown();
        TvBoxApp.get().executors().shutdown();
    }

    private WatchHistoryItem item(String path) {
        WatchHistoryItem item = new WatchHistoryItem();
        item.apiLineId = "test"; item.movieId = "movie"; item.lineId = "test|line";
        item.movieName = "Fixture"; item.episodeTitle = "Episode 1";
        item.episodeUrl = server.url(path).toString();
        return item;
    }

    private VodCache.Task awaitState(WatchHistoryItem item, VodCache.State... states) throws Exception {
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < deadline) {
            VodCache.Task task = cache.find(item);
            if (task != null) for (VodCache.State state : states) if (task.state == state) return task;
            Thread.sleep(20);
        }
        fail("Expected task state, actual: " + (cache.find(item) == null ? "missing" : cache.find(item).state));
        return null;
    }

    private byte[] offline(WatchHistoryItem item, String url, boolean manifest) throws Exception {
        DataSource.Factory neverNetwork = () -> { throw new AssertionError("Completed task requested the network"); };
        DataSource source = cache.playbackFactory(item, neverNetwork, manifest).createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(url).build());
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int read;
            while ((read = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) output.write(buffer, 0, read);
            return output.toByteArray();
        } finally { source.close(); }
    }

    @Test public void progressiveServerIgnoringRangeDownloadsExactlyOnceAndReadsOffline() throws Exception {
        byte[] media = new byte[64 * 1024];
        for (int i = 0; i < media.length; i++) media[i] = (byte) i;
        media[4] = 'f'; media[5] = 't'; media[6] = 'y'; media[7] = 'p';
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                // This server intentionally returns HTTP 200 even for a Range request.
                return new MockResponse().setHeader("Content-Type", "video/mp4").setBody(new Buffer().write(media));
            }
        });
        WatchHistoryItem item = item("/movie.mp4");
        cache.enqueue(Collections.singletonList(item));
        cache.enqueue(Collections.singletonList(item));
        cache.startTransfer();
        VodCache.Task done = awaitState(item, VodCache.State.COMPLETE, VodCache.State.FAILED, VodCache.State.PAUSED);
        assertEquals(done.message, VodCache.State.COMPLETE, done.state);
        assertEquals(media.length, done.bytes);
        assertEquals(1, cache.snapshot().size());
        int requests = server.getRequestCount();
        assertArrayEquals(media, offline(item, item.episodeUrl, false));
        assertEquals(requests, server.getRequestCount());
        WatchHistoryItem alternate = new WatchHistoryItem(item);
        alternate.episodeUrl = server.url("/new.mp4").toString();
        assertNull(cache.find(alternate));
        cache.remove(done.id);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (cache.find(item) != null && System.nanoTime() < deadline) Thread.sleep(20);
        assertNull(cache.find(item));
    }

    @Test public void hlsVodStoresManifestAndSegmentsAndRejectsLive() throws Exception {
        final String vod = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n"
                + "#EXTINF:6.0,\npart.ts\n#EXT-X-ENDLIST\n";
        final byte[] segment = new byte[188 * 4];
        segment[0] = segment[188] = segment[376] = 0x47;
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/part.ts".equals(request.getPath())) return new MockResponse().setBody(new Buffer().write(segment));
                String text = "/live.m3u8".equals(request.getPath()) ? vod.replace("#EXT-X-ENDLIST\n", "") : vod;
                return new MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(text);
            }
        });
        WatchHistoryItem item = item("/film.m3u8");
        cache.enqueue(Collections.singletonList(item));
        cache.startTransfer();
        VodCache.Task done = awaitState(item, VodCache.State.COMPLETE, VodCache.State.FAILED, VodCache.State.PAUSED);
        assertEquals(done.message, VodCache.State.COMPLETE, done.state);
        assertTrue(done.hls);
        int requests = server.getRequestCount();
        assertArrayEquals(vod.getBytes("UTF-8"), offline(item, item.episodeUrl, true));
        assertArrayEquals(segment, offline(item, server.url("/part.ts").toString(), false));
        assertEquals(requests, server.getRequestCount());
        WatchHistoryItem live = item("/live.m3u8");
        cache.enqueue(Collections.singletonList(live));
        cache.startTransfer();
        assertEquals(VodCache.State.FAILED, awaitState(live, VodCache.State.FAILED, VodCache.State.COMPLETE).state);
    }

    @Test public void pausedRangeDownloadCanResumeWithoutDuplicatedBytes() throws Exception {
        byte[] media = new byte[128 * 1024];
        for (int i = 0; i < media.length; i++) media[i] = (byte) (i % 251);
        media[4] = 'f'; media[5] = 't'; media[6] = 'y'; media[7] = 'p';
        CountDownLatch transfer = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String range = request.getHeader("Range");
                int start = 0;
                int end = media.length - 1;
                if (range != null) {
                    String[] positions = range.substring(6).split("-", -1);
                    start = Integer.parseInt(positions[0]);
                    if (!positions[1].isEmpty()) end = Math.min(end, Integer.parseInt(positions[1]));
                }
                MockResponse response = new MockResponse().setBody(new Buffer().write(Arrays.copyOfRange(media, start, end + 1)));
                if (range != null) response.setResponseCode(206)
                        .setHeader("Content-Range", "bytes " + start + "-" + end + "/" + media.length);
                if (requests.incrementAndGet() == 2) {
                    transfer.countDown();
                    response.throttleBody(4096, 500, TimeUnit.MILLISECONDS);
                }
                return response;
            }
        });
        WatchHistoryItem item = item("/pause.mp4");
        cache.enqueue(Collections.singletonList(item));
        cache.startTransfer();
        assertTrue(transfer.await(5, TimeUnit.SECONDS));
        cache.pause(VodCache.id(item));
        assertEquals(VodCache.State.PAUSED, cache.find(item).state);
        cache.resume(VodCache.id(item));
        VodCache.Task completed = awaitState(item, VodCache.State.COMPLETE, VodCache.State.FAILED);
        assertEquals(completed.message, VodCache.State.COMPLETE, completed.state);
        assertArrayEquals(media, offline(item, item.episodeUrl, false));
        cache.close();
        cache = new VodCache(context);
        assertEquals(VodCache.State.COMPLETE, cache.find(item).state);
        assertArrayEquals(media, offline(item, item.episodeUrl, false));
    }
}
