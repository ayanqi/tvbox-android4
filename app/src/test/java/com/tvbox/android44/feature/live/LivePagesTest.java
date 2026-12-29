package com.tvbox.android44.feature.live;

import android.app.Activity;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.video.VideoSize;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.data.local.PlatformLiveFavorites;
import com.tvbox.android44.data.remote.DeviceLiveDirectory;
import com.tvbox.android44.data.remote.DeviceLiveResolver;
import com.tvbox.android44.data.repository.PlatformLiveRepository;
import com.tvbox.android44.domain.model.LiveChannel;
import com.tvbox.android44.feature.platformlive.PlatformLiveActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.Shadows;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land", application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class LivePagesTest {
    private MockWebServer server;
    private ActivityController<? extends Activity> controller;

    private void directPlatform(DeviceLiveDirectory.Fetch fetch) {
        TvBoxApp app = TvBoxApp.get();
        org.robolectric.util.ReflectionHelpers.setField(app, "platformLive", new PlatformLiveRepository(
                app.executors().network(), new DeviceLiveDirectory(fetch), new DeviceLiveResolver(fetch, null)));
    }

    @Before public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @After public void tearDown() throws Exception {
        if (controller != null) controller.pause().stop().destroy();
        TvBoxApp.get().executors().shutdown();
        server.shutdown();
    }

    @Test public void channelRowsAreFocusableAndSelectTheBoundChannel() {
        ActivityController<HostActivity> host = Robolectric.buildActivity(HostActivity.class)
                .create().start().resume().visible();
        controller = host;
        Activity activity = host.get();
        RecyclerView list = new RecyclerView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        AtomicInteger chosen = new AtomicInteger(-1);
        LiveTvActivity.ChannelAdapter adapter = new LiveTvActivity.ChannelAdapter(chosen::set);
        adapter.setChannels(Arrays.asList(channel("Group A", "First", 1),
                channel("Group A", "Second", 2), channel("Group B", "Third", 3)), 0);
        list.setAdapter(adapter);
        activity.setContentView(list);
        layout(activity);

        View first = item(list, 0);
        TextView row = first.findViewById(R.id.channel_row);
        assertEquals("1  First", row.getText().toString());
        assertTrue(row.isSelected());
        assertArrayEquals(new android.graphics.drawable.Drawable[4], row.getCompoundDrawables());
        assertFalse(row.isFocusableInTouchMode());
        assertTrue(row.requestFocus());
        assertTrue(row.performClick());
        assertEquals(0, chosen.get());
    }

    @Test @Config(sdk = 28)
    public void televisionPickerMovesBetweenColumnsAndTunesOnlyOnConfirm() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/channels.txt".equals(request.getPath())) {
                    return new MockResponse().setBody("Group A,#genre#\nFirst," + server.url("/live.m3u8")
                            + "\nGroup B,#genre#\nSecond," + server.url("/other.m3u8")
                            + "\nThird," + server.url("/third.m3u8"));
                }
                return new MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE);
            }
        });
        TvBoxApp.get().settings().setIptvUrl(server.url("/channels.txt").toString());
        ActivityController<LiveTvActivity> tv = Robolectric.buildActivity(LiveTvActivity.class)
                .create().start().resume().visible();
        controller = tv;
        LiveTvActivity activity = tv.get();
        View catalog = activity.findViewById(R.id.live_catalog);
        View panel = activity.findViewById(R.id.live_channel_panel);
        await(() -> !catalog.isShown());
        assertFalse(panel.isShown());
        assertTrue(activity.findViewById(R.id.live_player_view).hasFocus());

        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(panel.isShown());
        layout(activity);
        RecyclerView channels = activity.findViewById(R.id.live_channel_list);
        assertEquals(1, channels.getAdapter().getItemCount());
        assertEquals("1  First", ((TextView) item(channels, 0)).getText().toString());
        assertTrue(item(channels, 0).hasFocus());
        int screenWidth = activity.findViewById(R.id.live_root).getWidth();
        assertEquals((int) (screenWidth / 4.3f), panel.getWidth(), 1);

        LinearLayout groupRows = activity.findViewById(R.id.live_group_rows);
        View firstGroup = groupRows.getChildAt(0);
        View secondGroup = groupRows.getChildAt(1);
        assertTrue(firstGroup.isSelected());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_UP);
        assertTrue(item(channels, 0).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(firstGroup.hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(secondGroup.hasFocus());
        assertTrue(secondGroup.isSelected());
        assertEquals(2, channels.getAdapter().getItemCount());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        layout(activity);
        assertTrue(item(channels, 0).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(item(channels, 1).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(item(channels, 1).hasFocus());
        assertEquals("First", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));

        activity.onBackPressed();
        assertFalse(panel.isShown());
        assertFalse(activity.isFinishing());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        layout(activity);
        assertTrue(item(channels, 0).hasFocus());
        assertTrue(firstGroup.isSelected());

        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        layout(activity);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(secondGroup.hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(item(channels, 1).hasFocus());
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertFalse(panel.isShown());
        assertEquals("Third", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));

        tapVideo(activity);
        assertTrue(panel.isShown());
        layout(activity);
        tapVideo(activity);
        assertFalse(panel.isShown());
        layout(activity);
        tapVideo(activity);
        assertTrue(panel.isShown());
        layout(activity);
        assertTrue(item(channels, 1).isSelected());
        assertTrue(item(channels, 1).hasFocus());
        assertTrue(firstGroup.performClick());
        layout(activity);
        assertEquals("1  First", ((TextView) item(channels, 0)).getText().toString());
        assertTrue(item(channels, 0).performClick());
        assertFalse(panel.isShown());
        assertEquals("First", activity.getPreferences(Activity.MODE_PRIVATE).getString("lastName", null));
        sendKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertTrue(panel.isShown());
        activity.onBackPressed();
        activity.onBackPressed();
        assertTrue(activity.isFinishing());
    }

    @Test public void televisionRemembersOnlyStableManualLinesPerChannelAndAcrossReopen() throws Exception {
        serveTelevision("one", "two", "three", "four");
        TestLiveTvActivity activity = openTelevision();
        assertLine(activity, "one");

        sendKey(activity, KeyEvent.KEYCODE_DPAD_UP);
        assertLine(activity, "four");
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 6);
        activity.current.state(Player.STATE_BUFFERING);
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 6);
        controller.pause().stop();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(15, TimeUnit.SECONDS);
        controller.start().resume();
        advancePlayback(activity, 6);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertLine(activity, "other-one");
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertLine(activity, "one");

        sendKey(activity, KeyEvent.KEYCODE_DPAD_UP);
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 11);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertLine(activity, "other-one");
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertLine(activity, "four");

        controller.pause().stop().destroy();
        controller = null;
        assertLine(openTelevision(), "four");
    }

    @Test public void televisionRemembersAutomaticRecoveryAndKeepsMatchingTheAddressAfterRefresh() throws Exception {
        AtomicReference<String> playlist = serveTelevision("one", "two", "three", "four");
        TestLiveTvActivity activity = openTelevision();
        activity.current.fail();
        assertLine(activity, "two");
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(7, TimeUnit.SECONDS);
        assertLine(activity, "three");
        activity.current.fail();
        assertLine(activity, "four");
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 11);

        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertLine(activity, "four");
        activity.current.fail();
        assertLine(activity, "one");
        activity.current.fail();
        assertLine(activity, "two");
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 11);

        playlist.set(televisionPlaylist("three", "one", "four", "two"));
        refreshTelevision(activity);
        assertLine(activity, "two");

        playlist.set(televisionPlaylist("three", "one", "four"));
        refreshTelevision(activity);
        assertLine(activity, "three");
    }

    @Test public void televisionDoesNotReuseTheRememberedLineForADifferentSubscription() throws Exception {
        serveTelevision("one", "two");
        TestLiveTvActivity activity = openTelevision();
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertLine(activity, "two");
        activity.current.state(Player.STATE_READY);
        advancePlayback(activity, 11);

        TvBoxApp.get().settings().setIptvUrl(server.url("/other-channels.txt").toString());
        refreshTelevision(activity);
        assertLine(activity, "one");
    }

    @Test public void automaticRefreshKeepsPlayerWhileRemappingLineAddress() throws Exception {
        serveTelevision("one", "two", "three");
        TestLiveTvActivity activity = openTelevision();
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertLine(activity, "two");
        ControlledLivePlayer oldPlayer = activity.current;
        applyAutomaticList(activity, televisionPlaylist("two", "one", "three"));
        assertSame(oldPlayer, activity.current);
        assertLine(activity, "two");
        sendKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertLine(activity, "one");
    }

    @Test public void automaticRefreshDoesNotInterruptAStreamRemovedFromTheNewList() throws Exception {
        serveTelevision("one", "two");
        TestLiveTvActivity activity = openTelevision();
        ControlledLivePlayer oldPlayer = activity.current;
        applyAutomaticList(activity, televisionPlaylist("new-one", "new-two"));
        assertSame(oldPlayer, activity.current);
        assertLine(activity, "one");
        sendKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertLine(activity, "other-one");
        sendKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertLine(activity, "new-one");
    }

    private static void applyAutomaticList(TestLiveTvActivity activity, String playlist) {
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity, "setChannels",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String.class, TvBoxApp.get().settings().iptvUrl()),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(java.util.List.class,
                        com.tvbox.android44.domain.parser.IptvTextParser.parse(playlist)),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(boolean.class, true));
    }

    private AtomicReference<String> serveTelevision(String... lines) {
        AtomicReference<String> playlist = new AtomicReference<>(televisionPlaylist(lines));
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(playlist.get());
            }
        });
        TvBoxApp.get().settings().setIptvUrl(server.url("/channels.txt").toString());
        return playlist;
    }

    private String televisionPlaylist(String... lines) {
        StringBuilder text = new StringBuilder("Group A,#genre#\n");
        for (String line : lines) text.append("First,").append(server.url("/" + line + ".m3u8")).append('\n');
        return text.append("Group B,#genre#\nFirst,").append(server.url("/other-one.m3u8"))
                .append("\nFirst,").append(server.url("/other-two.m3u8")).toString();
    }

    private TestLiveTvActivity openTelevision() throws Exception {
        ActivityController<TestLiveTvActivity> screen = Robolectric.buildActivity(TestLiveTvActivity.class)
                .create().start().resume().visible();
        controller = screen;
        await(() -> screen.get().current != null);
        return screen.get();
    }

    private static void refreshTelevision(TestLiveTvActivity activity) throws Exception {
        ControlledLivePlayer previous = activity.current;
        sendKey(activity, KeyEvent.KEYCODE_MENU);
        androidx.appcompat.app.AlertDialog dialog = (androidx.appcompat.app.AlertDialog) ShadowDialog.getLatestDialog();
        android.widget.ListView list = dialog.getListView();
        assertTrue(list.performItemClick(null, 2, list.getAdapter().getItemId(2)));
        await(() -> activity.current != previous);
    }

    private static void advancePlayback(TestLiveTvActivity activity, int seconds) {
        ControlledLivePlayer playing = activity.current;
        for (int i = 0; i < seconds; i++) {
            playing.position += 1000;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
        }
        assertSame(playing, activity.current);
    }

    private static void assertLine(TestLiveTvActivity activity, String line) {
        assertEquals("/" + line + ".m3u8", activity.current.source.getMediaItem().localConfiguration.uri.getPath());
    }

    public static class TestLiveTvActivity extends LiveTvActivity {
        ControlledLivePlayer current;

        @Override protected ExoPlayer createPlayer() {
            current = new ControlledLivePlayer();
            return current.player;
        }
    }

    private static final class ControlledLivePlayer {
        Player.Listener listener;
        MediaSource source;
        int state;
        long position;
        boolean playWhenReady;

        final ExoPlayer player = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(),
                new Class<?>[]{ExoPlayer.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "addListener":
                            if (args[0] instanceof LiveTvActivity) listener = (Player.Listener) args[0];
                            return null;
                        case "removeListener":
                            if (args[0] == listener) listener = null;
                            return null;
                        case "getApplicationLooper": return Looper.getMainLooper();
                        case "getPlaybackState": return state;
                        case "getPlayWhenReady": return playWhenReady;
                        case "isPlaying": return isPlaying();
                        case "getCurrentPosition": return position;
                        case "getCurrentCues": return Collections.emptyList();
                        case "getVideoSize": return VideoSize.UNKNOWN;
                        case "getAvailableCommands": return Player.Commands.EMPTY;
                        case "setMediaSource":
                            source = (MediaSource) args[0];
                            return null;
                        case "setPlayWhenReady":
                            playWhenReady = (Boolean) args[0];
                            if (listener != null) listener.onIsPlayingChanged(isPlaying());
                            return null;
                        case "prepare":
                            state(Player.STATE_BUFFERING);
                            return null;
                        default:
                            if (method.getReturnType() == boolean.class) return false;
                            if (method.getReturnType() == int.class) return 0;
                            if (method.getReturnType() == long.class) return 0L;
                            return null;
                    }
                });

        private boolean isPlaying() {
            return playWhenReady && state == Player.STATE_READY;
        }

        void state(int value) {
            state = value;
            if (listener != null) {
                listener.onPlaybackStateChanged(state);
                if (listener != null) listener.onIsPlayingChanged(isPlaying());
            }
        }

        void fail() {
            listener.onPlayerError(new PlaybackException("Unavailable", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED));
        }
    }

    private static void tapVideo(Activity activity) {
        View root = activity.findViewById(R.id.live_root);
        float x = root.getWidth() * 0.75f;
        float y = root.getHeight() * 0.5f;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_UP, x, y, 0);
        try {
            assertTrue(activity.dispatchTouchEvent(down));
            assertTrue(activity.dispatchTouchEvent(up));
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    private static void sendKey(Activity activity, int code) {
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Test public void televisionFailureKeepsRetryAndSourceConfigurationAvailable() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(503));
        TvBoxApp.get().settings().setIptvUrl(server.url("/channels.txt").toString());
        ActivityController<LiveTvActivity> tv = Robolectric.buildActivity(LiveTvActivity.class)
                .create().start().resume().visible();
        controller = tv;
        Activity activity = tv.get();
        View retry = activity.findViewById(R.id.live_channel_state).findViewById(R.id.state_retry);
        await(retry::isShown);
        assertTrue(activity.findViewById(R.id.live_browse_source).isShown());
        assertTrue(retry.performClick());
        assertEquals("/channels.txt", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        assertEquals("/channels.txt", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        await(retry::isShown);
        tv.get().onBackPressed();
        assertTrue(tv.get().isFinishing());
    }

    @Test public void platformFiltersStayVisibleAndPlayerReturnsToTheSameRoom() throws Exception {
        directPlatform((url, referer, scope) -> {
            if (url.contains("/api/cate/list")) return "{\"data\":{\"cate1Info\":[{\"cate1Id\":7,\"cate1Name\":\"Parent\"}],"
                    + "\"cate2Info\":[{\"cate1Id\":7,\"cate2Id\":9,\"cate2Name\":\"Child\"}]}}";
            if (url.contains("weblist") || url.contains("mixList")) return "{\"data\":{\"rl\":["
                    + "{\"rid\":42,\"rn\":\"Live room\",\"type\":1},{\"rid\":43,\"rn\":\"Second room\",\"type\":1}]}}";
            if (url.contains("getLiveListByPage")) return "{\"data\":{\"datas\":["
                    + "{\"profileRoom\":42,\"roomName\":\"Another room\"},{\"profileRoom\":43,\"roomName\":\"Second room\"}]}}";
            throw new java.io.IOException("fixture offline");
        });
        ActivityController<PlatformLiveActivity> platform = Robolectric.buildActivity(PlatformLiveActivity.class)
                .create().start().resume().visible();
        controller = platform;
        PlatformLiveActivity activity = platform.get();
        RecyclerView list = activity.findViewById(R.id.platform_list);

        await(() -> list.isShown() && list.getAdapter().getItemCount() == 2);
        layout(activity);
        RecyclerView sites = activity.findViewById(R.id.platform_sites);
        RecyclerView groups = activity.findViewById(R.id.platform_groups);
        RecyclerView categories = activity.findViewById(R.id.platform_categories);
        assertTrue(sites.isShown() && groups.isShown() && categories.isShown());
        assertTrue(item(sites, 0).isSelected());
        assertFalse(item(categories, 0).isFocusableInTouchMode());
        assertEquals("推荐", ((TextView) item(groups, 0)).getText().toString());
        assertEquals("推荐直播", ((TextView) item(categories, 0)).getText().toString());
        assertFalse(activity.findViewById(R.id.live_browse_source).isFocusable());
        View room = item(list, 0);
        assertEquals("Live room", ((TextView) room.findViewById(R.id.room_title)).getText().toString());
        assertTrue(room.requestFocus());
        View opened = item(list, 1);
        assertFalse(opened.isFocusableInTouchMode());
        assertTrue(opened.performClick());
        assertFalse(list.isShown());
        assertTrue(activity.findViewById(R.id.platform_player_back).isShown());

        await(() -> activity.findViewById(R.id.platform_player_retry).isShown());
        activity.onBackPressed();
        assertTrue(list.isShown());
        assertTrue(opened.hasFocus());
        assertTrue(item(sites, 1).performClick());
        await(() -> list.isShown() && list.getAdapter().getItemCount() == 2);
        layout(activity);
        assertTrue(item(sites, 1).isSelected());
        assertEquals("Another room", ((TextView) item(list, 0)
                .findViewById(R.id.room_title)).getText().toString());
        activity.onBackPressed();
        assertTrue(activity.isFinishing());
    }

    @Test public void platformSearchFindsAnAnchorOnTheNextPageAndSavesTheRoom() throws Exception {
        directPlatform((url, referer, scope) -> {
            if (url.endsWith("/api/cate/list")) return "{\"data\":{\"cate1Info\":[]}}";
            if (url.endsWith("/6/2")) return "{\"data\":{\"pgcnt\":2,\"rl\":[{\"rid\":2,\"rn\":\"Adventure\",\"nn\":\"Alice\"}]}}";
            return "{\"data\":{\"pgcnt\":2,\"rl\":[{\"rid\":1,\"rn\":\"First\",\"nn\":\"Bob\"}]}}";
        });
        ActivityController<PlatformLiveActivity> platform = Robolectric.buildActivity(PlatformLiveActivity.class)
                .create().start().resume().visible();
        controller = platform;
        PlatformLiveActivity activity = platform.get();
        RecyclerView list = activity.findViewById(R.id.platform_list);
        await(() -> list.isShown() && list.getAdapter().getItemCount() == 1);
        assertTrue(activity.findViewById(R.id.platform_room_search).performClick());
        androidx.appcompat.app.AlertDialog dialog =
                (androidx.appcompat.app.AlertDialog) ShadowDialog.getLatestDialog();
        android.widget.EditText query = (android.widget.EditText) dialog.getCurrentFocus();
        query.setText("aLiCe");
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        long expectedRoom = PageFocusState.stableId("douyu|2");
        await(() -> list.isShown() && list.getAdapter().getItemCount() == 1
                && list.getAdapter().getItemId(0) == expectedRoom);
        layout(activity);
        View room = item(list, 0);
        assertEquals("Adventure", ((TextView) room.findViewById(R.id.room_title)).getText().toString());
        View favorite = room.findViewById(R.id.room_favorite);
        assertTrue("favorite must be focusable", favorite.isFocusable());
        assertTrue(favorite.performClick());
        assertEquals("2", new PlatformLiveFavorites(activity).all().get(0).roomId);
        assertTrue(activity.findViewById(R.id.platform_favorites).performClick());
        layout(activity);
        assertEquals(1, list.getAdapter().getItemCount());
        assertTrue(item(list, 0).findViewById(R.id.room_favorite).performClick());
        assertTrue(new PlatformLiveFavorites(activity).all().isEmpty());
    }

    public static class HostActivity extends Activity {}

    private static LiveChannel channel(String group, String name, int number) {
        LiveChannel channel = new LiveChannel(group, name);
        channel.number = number;
        return channel;
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(body);
    }

    private static View item(RecyclerView list, int position) {
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        assertNotNull(holder);
        return holder.itemView;
    }

    private static void layout(Activity activity) {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 960, 540);
    }

    private static void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!ready.getAsBoolean() && System.nanoTime() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            new java.util.concurrent.CountDownLatch(1).await(10, TimeUnit.MILLISECONDS);
        }
        assertTrue("UI did not reach expected state", ready.getAsBoolean());
    }
}
