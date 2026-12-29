package com.tvbox.android44.feature.player;

import android.app.Activity;
import android.content.Intent;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;
import com.google.android.exoplayer2.*;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.text.CueGroup;
import com.google.android.exoplayer2.video.VideoSize;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.repository.*;
import com.tvbox.android44.domain.model.*;
import com.tvbox.android44.feature.detail.DetailActivity;
import com.tvbox.android44.testutil.TestSettings;
import okhttp3.mockwebserver.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19}, application = PlayerFlowTest.LocalApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class PlayerFlowTest {
    public static class LocalApplication extends TvBoxApp {
        SettingsRepository localSettings;
        MovieRepository localMovies;
        DetailSupplement localSupplement;
        void configure(String url) {
            configure(new ApiLine("local", "测试源", url, false));
        }
        void configure(ApiLine... sources) {
            configure(new TestSettings(sources));
        }
        void configure(SettingsRepository settings) {
            localSettings = settings;
            localMovies = new MovieRepository(executors().network(), executors().sourceRequests());
            localSupplement = new DetailSupplement(executors().network(), localMovies, localSettings);
        }
        @Override public SettingsRepository settings() { return localSettings == null ? super.settings() : localSettings; }
        @Override public MovieRepository movies() { return localMovies == null ? super.movies() : localMovies; }
        @Override public DetailSupplement supplement() { return localSupplement == null ? super.supplement() : localSupplement; }
    }
    public static class TestPlayerActivity extends PlayerActivity {
        final List<FakePlayer> players = new ArrayList<>();
        long time = 100000;
        @Override protected long playbackTime() { return time; }
        @Override protected ExoPlayer createPlayer() {
            FakePlayer player = new FakePlayer(); players.add(player); return player.proxy;
        }
        FakePlayer current() { return players.get(players.size() - 1); }
        void tick(long millis) {
            time += millis;
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500));
        }
    }
    static class FakePlayer implements InvocationHandler {
        final List<Player.Listener> listeners = new ArrayList<>();
        final ExoPlayer proxy = (ExoPlayer) Proxy.newProxyInstance(ExoPlayer.class.getClassLoader(), new Class[]{ExoPlayer.class}, this);
        int state = Player.STATE_BUFFERING, prepared, released;
        long position, duration = 100000;
        boolean playWhenReady;
        PlaybackParameters parameters = PlaybackParameters.DEFAULT;
        final List<MediaSource> sources = new ArrayList<>();
        void state(int next) {
            state = next;
            for (Player.Listener listener : new ArrayList<>(listeners)) listener.onPlaybackStateChanged(next);
        }
        @Override public Object invoke(Object ignored, Method method, Object[] args) {
            switch (method.getName()) {
                case "addListener": listeners.add((Player.Listener) args[0]); return null;
                case "removeListener": listeners.remove(args[0]); return null;
                case "getApplicationLooper": return Looper.getMainLooper();
                case "getPlaybackState": return state;
                case "getPlayWhenReady": return playWhenReady;
                case "isPlaying": return playWhenReady && state == Player.STATE_READY;
                case "getCurrentPosition": case "getBufferedPosition": return position;
                case "getDuration": case "getContentDuration": return duration;
                case "isCurrentWindowSeekable": case "isCurrentMediaItemSeekable": return true;
                case "getCurrentTimeline": return Timeline.EMPTY;
                case "getAvailableCommands": return Player.Commands.EMPTY;
                case "getCurrentTracks": return Tracks.EMPTY;
                case "getVideoSize": return VideoSize.UNKNOWN;
                case "getCueGroup": return CueGroup.EMPTY_TIME_ZERO;
                case "getCurrentCues": return Collections.emptyList();
                case "getAudioAttributes": return AudioAttributes.DEFAULT;
                case "getMediaMetadata": case "getPlaylistMetadata": return MediaMetadata.EMPTY;
                case "getPlaybackParameters": return parameters;
                case "setPlaybackParameters": parameters = (PlaybackParameters) args[0]; return null;
                case "setMediaSource": sources.add((MediaSource) args[0]); position = (Long) args[1]; return null;
                case "prepare": prepared++; return null;
                case "release": released++; listeners.clear(); return null;
                case "setPlayWhenReady":
                    playWhenReady = (Boolean) args[0];
                    for (Player.Listener listener : new ArrayList<>(listeners)) listener.onPlayWhenReadyChanged(playWhenReady, 1);
                    return null;
                case "seekTo": position = (Long) args[args.length - 1]; return null;
                case "toString": return "controlled player";
                case "equals": return ignored == args[0];
                case "hashCode": return System.identityHashCode(ignored);
                default:
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 0;
                    if (method.getReturnType() == long.class) return 0L;
                    if (method.getReturnType() == float.class) return 1f;
                    return null;
            }
        }
    }

    private MockWebServer server;
    private LocalApplication app;
    private final List<ActivityController<?>> screens = new ArrayList<>();
    private CountDownLatch unblockDisk;
    @Before public void setUp() throws Exception {
        server = new MockWebServer(); server.start();
        app = (LocalApplication) RuntimeEnvironment.getApplication(); app.configure(server.url("/api/").toString());
        app.settings().setAutoLineSwitch(true);
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) { return new MockResponse().setBody(detail()); }
        });
    }
    @After public void tearDown() throws Exception {
        if (unblockDisk != null) unblockDisk.countDown();
        for (ActivityController<?> screen : screens) screen.pause().stop().destroy();
        app.executors().disk().submit(() -> {}).get(3, TimeUnit.SECONDS);
        app.executors().shutdown(); server.shutdown();
    }
    private static String detail() {
        return "{\"list\":[{\"vod_id\":1,\"type_id\":1,\"vod_name\":\"测试影片\","
                + "\"vod_play_from\":\"lineA$$$lineB\",\"vod_play_url\":\""
                + "第1集$https://example.com/1.mp4#第2集$https://example.com/2.mp4#第3集$https://example.com/3.mp4$$$"
                + "第1集$https://example.com/a.mp4#第2集$https://example.com/b.mp4#第3集$https://example.com/c.mp4\"}]}";
    }
    private void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!ready.getAsBoolean() && System.nanoTime() < end) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            new CountDownLatch(1).await(10, TimeUnit.MILLISECONDS);
        }
        assertTrue("playback UI did not load", ready.getAsBoolean());
    }
    private TestPlayerActivity player(Intent intent) throws Exception {
        ActivityController<TestPlayerActivity> screen = Robolectric.buildActivity(TestPlayerActivity.class, intent).create().start().resume().visible();
        screens.add(screen); await(() -> !screen.get().players.isEmpty()); return screen.get();
    }
    private TestPlayerActivity player() throws Exception {
        return player(new Intent(app, PlayerActivity.class).putExtra(PlayerActivity.EXTRA_API_ID, "local")
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1").putExtra(PlayerActivity.EXTRA_LINE_ID, "local|lineA"));
    }
    private String line(TestPlayerActivity player) { return ReflectionHelpers.getField(player, "lineId"); }
    private void key(TestPlayerActivity player, int code) { player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code)); }

    private void press(TestPlayerActivity player, int code) {
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void confirmActivatesFocusedEpisodeInsteadOfPausing() throws Exception {
        TestPlayerActivity player = player(); player.current().state(Player.STATE_READY);
        assertTrue(player.findViewById(R.id.player_next).requestFocus());
        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertEquals(2, player.players.size()); assertTrue(player.current().playWhenReady);
        assertTrue(player.findViewById(R.id.player_next).hasFocus());
        assertTrue(player.findViewById(R.id.player_prev).requestFocus());
        press(player, KeyEvent.KEYCODE_ENTER);
        assertEquals(0, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertTrue(player.current().playWhenReady);
        assertTrue(player.findViewById(R.id.player_prev).hasFocus());
        player.findViewById(R.id.player_next).requestFocus();
        press(player, KeyEvent.KEYCODE_NUMPAD_ENTER);
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertTrue(player.current().playWhenReady);
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void hiddenControllerShowsPlaybackOverlaysAndNumericKeysWorkWithoutLabels() throws Exception {
        app.settings().setShowShortcutHints(false);
        TestPlayerActivity screen = player();
        FakePlayer playback = screen.current();
        playback.state(Player.STATE_READY);
        playback.position = playback.duration / 4;
        PlayerControllerView controls = ReflectionHelpers.getField(screen, "controller");
        android.widget.TextView clock = screen.findViewById(R.id.player_clock);
        android.widget.ProgressBar line = screen.findViewById(R.id.player_full_width_progress);
        controls.hide();
        assertEquals(View.VISIBLE, clock.getVisibility());
        assertFalse(clock.getText().toString().isEmpty());
        assertEquals(View.VISIBLE, line.getVisibility());
        assertEquals(250, line.getProgress());
        controls.show();
        assertEquals(View.GONE, clock.getVisibility());
        assertEquals(View.GONE, line.getVisibility());
        android.widget.TextView next = screen.findViewById(R.id.player_next);
        assertEquals(screen.getString(R.string.next_episode), next.getText().toString());
        press(screen, KeyEvent.KEYCODE_3);
        assertEquals(1, (int) ReflectionHelpers.getField(screen, "episodeIndex"));
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void directionsReachEveryButtonWithoutSeekingOrPausing() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current();
        first.state(Player.STATE_READY); first.position = 20000;
        assertTrue(player.findViewById(R.id.player_toggle).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(player.findViewById(R.id.player_prev).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(player.findViewById(R.id.player_prev).hasFocus());
        for (int id : new int[]{R.id.player_toggle, R.id.player_next, R.id.player_speed,
                R.id.player_settings}) {
            press(player, KeyEvent.KEYCODE_DPAD_RIGHT);
            assertTrue("unreachable player action " + id, player.findViewById(id).hasFocus());
        }
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(player.findViewById(R.id.player_settings).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_UP);
        assertTrue(player.findViewById(R.id.player_seek).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(player.findViewById(R.id.player_settings).hasFocus());
        assertEquals(20000, first.position); assertTrue(first.playWhenReady);
        assertEquals(1, player.players.size());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void confirmationRepeatAndReleaseDoNotSwitchAnotherEpisode() throws Exception {
        TestPlayerActivity player = player(); player.findViewById(R.id.player_next).requestFocus();
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
        player.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1));
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertEquals(2, player.players.size()); assertTrue(player.current().playWhenReady);
        assertTrue(player.findViewById(R.id.player_next).hasFocus());
        player.finish();
        WatchHistoryItem result = (WatchHistoryItem) Shadows.shadowOf(player).getResultIntent()
                .getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(1, result.episodeIndex); assertEquals("第2集", result.episodeTitle);
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void focusedPauseAndDedicatedMediaKeyHaveDistinctActions() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current();
        press(player, KeyEvent.KEYCODE_DPAD_CENTER); assertFalse(first.playWhenReady);
        press(player, KeyEvent.KEYCODE_ENTER); assertTrue(first.playWhenReady);
        player.findViewById(R.id.player_next).requestFocus();
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        player.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 2));
        player.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        assertFalse(first.playWhenReady); assertEquals(1, player.players.size());
        assertEquals(0, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertTrue(player.findViewById(R.id.player_next).hasFocus());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void onlyTheFocusedProgressBarSeeksByTenSeconds() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current();
        first.position = 25000;
        press(player, KeyEvent.KEYCODE_DPAD_UP);
        assertTrue(player.findViewById(R.id.player_seek).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals(35000, first.position);
        press(player, KeyEvent.KEYCODE_DPAD_LEFT); assertEquals(25000, first.position);
        press(player, KeyEvent.KEYCODE_DPAD_CENTER); assertTrue(first.playWhenReady);
        press(player, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(player.findViewById(R.id.player_toggle).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(player.findViewById(R.id.player_next).hasFocus());
        assertEquals(25000, first.position); assertEquals(1, player.players.size());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void directionReopensHiddenControlsWithoutSeeking() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current(); first.position = 25000;
        ((PlayerControllerView) ReflectionHelpers.getField(player, "controller")).hide();
        assertEquals(View.GONE, player.findViewById(R.id.player_controller).getVisibility());
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertEquals(View.VISIBLE, player.findViewById(R.id.player_controller).getVisibility());
        assertTrue(player.findViewById(R.id.player_toggle).hasFocus());
        assertEquals(25000, first.position); assertTrue(first.playWhenReady);
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void oneBackExitsWithControlsVisibleHiddenOrAnError() throws Exception {
        TestPlayerActivity withControls = player();
        key(withControls, KeyEvent.KEYCODE_BACK);
        assertFalse(withControls.isFinishing());
        withControls.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
        assertTrue(withControls.isFinishing());

        TestPlayerActivity hidden = player();
        ((PlayerControllerView) ReflectionHelpers.getField(hidden, "controller")).hide();
        press(hidden, KeyEvent.KEYCODE_BACK);
        assertTrue(hidden.isFinishing());

        app.settings().setAutoLineSwitch(false);
        TestPlayerActivity failed = player();
        failed.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertEquals(View.VISIBLE, failed.findViewById(R.id.player_error).getVisibility());
        press(failed, KeyEvent.KEYCODE_3);
        assertEquals(1, failed.players.size());
        press(failed, KeyEvent.KEYCODE_BACK);
        assertTrue(failed.isFinishing());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void firstAndLastEpisodeButtonsDoNotPauseOrWrap() throws Exception {
        TestPlayerActivity player = player(); player.findViewById(R.id.player_prev).requestFocus();
        press(player, KeyEvent.KEYCODE_ENTER);
        assertEquals(0, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertTrue(player.current().playWhenReady); assertEquals(1, player.players.size());
        assertEquals(app.getString(R.string.player_first_episode),
                ((TextView) player.findViewById(R.id.player_hint)).getText().toString());
        player.findViewById(R.id.player_next).requestFocus();
        press(player, KeyEvent.KEYCODE_ENTER); press(player, KeyEvent.KEYCODE_ENTER);
        assertEquals(2, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        int count = player.players.size(); press(player, KeyEvent.KEYCODE_ENTER);
        assertEquals(count, player.players.size()); assertTrue(player.current().playWhenReady);
        assertEquals(app.getString(R.string.player_last_episode),
                ((TextView) player.findViewById(R.id.player_hint)).getText().toString());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void errorButtonsOwnConfirmAndKeepFocusInsideTheirOverlay() throws Exception {
        app.settings().setAutoLineSwitch(false);
        TestPlayerActivity player = player();
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertTrue(player.findViewById(R.id.player_error_retry).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(player.findViewById(R.id.player_error_back).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(player.findViewById(R.id.player_error_back).hasFocus());
        press(player, KeyEvent.KEYCODE_DPAD_LEFT);
        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(2, player.players.size()); assertTrue(player.current().playWhenReady);
        assertEquals(View.GONE, player.findViewById(R.id.player_error).getVisibility());
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        press(player, KeyEvent.KEYCODE_DPAD_RIGHT); press(player, KeyEvent.KEYCODE_ENTER);
        assertTrue(player.isFinishing());
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void numericMediaAndMenuShortcutsStaySinglePressActions() throws Exception {
        TestPlayerActivity player = player();
        press(player, KeyEvent.KEYCODE_NUMPAD_3);
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        player.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_3, 1));
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        press(player, KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        assertEquals(0, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        press(player, KeyEvent.KEYCODE_3); press(player, KeyEvent.KEYCODE_MEDIA_NEXT);
        assertEquals(2, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        press(player, KeyEvent.KEYCODE_1); press(player, KeyEvent.KEYCODE_NUMPAD_1);
        assertEquals(0, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        for (float speed : new float[] {1.25f, 1.5f, 2f, 2.5f, 3f, 0.5f, 0.75f, 1f}) {
            press(player, KeyEvent.KEYCODE_MENU);
            assertEquals(speed, player.current().parameters.speed, 0.001f);
        }
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void focusedSpeedAndSettingsWorkAndBackExitsPlayback() throws Exception {
        TestPlayerActivity player = player(); player.findViewById(R.id.player_speed).requestFocus();
        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(1.25f, player.current().parameters.speed, 0.001f);
        assertTrue(player.current().playWhenReady); assertEquals(1, player.players.size());
        for (int repeat = 0; repeat < 4; repeat++) press(player, KeyEvent.KEYCODE_MENU);
        assertEquals(3f, player.current().parameters.speed, 0.001f);
        selectPlaybackLine(player, 1);
        assertEquals(3f, player.current().parameters.speed, 0.001f);
        assertTrue(line(player).endsWith("lineB")); assertEquals(2, player.players.size());
        assertTrue(player.findViewById(R.id.player_settings).hasFocus());
        assertTrue(player.current().playWhenReady);
        press(player, KeyEvent.KEYCODE_BACK);
        assertTrue(player.isFinishing());
    }

    private void selectPlaybackLine(TestPlayerActivity player, int index) {
        assertTrue(player.findViewById(R.id.player_settings).requestFocus());
        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        PlayerOptionsDialog dialog = (PlayerOptionsDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        android.widget.ListView options = dialog.findViewById(android.R.id.list);
        int lineRow = -1;
        for (int row = 0; row < options.getCount(); row++) {
            PlayerOptionsDialog.Option entry = (PlayerOptionsDialog.Option) options.getItemAtPosition(row);
            if (player.getText(R.string.player_lines).equals(entry.label)) lineRow = row;
        }
        assertTrue("The line menu must remain available", lineRow >= 0);
        assertTrue(options.performItemClick(null, lineRow, lineRow));
        assertTrue(options.performItemClick(null, index, index));
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void changingLineWhilePausedKeepsTheMatchedEpisodeAndPosition() throws Exception {
        TestPlayerActivity player = player();
        press(player, KeyEvent.KEYCODE_3);
        player.current().position = 25000;
        player.findViewById(R.id.player_toggle).requestFocus();
        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        assertFalse(player.current().playWhenReady);
        selectPlaybackLine(player, 1);
        assertTrue(line(player).endsWith("lineB"));
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertEquals(25000, player.current().position);
        assertFalse(player.current().playWhenReady);
        assertTrue(player.findViewById(R.id.player_settings).hasFocus());
    }

    @Test public void unmatchedEpisodesAreNeverSelectedAutomaticallyOrGivenOldProgress() throws Exception {
        TestPlayerActivity player = player();
        Movie movie = ReflectionHelpers.getField(player, "movie");
        PlaySource other = movie.playSources.get(1);
        other.episodes.set(0, new PlayEpisode(0, "Special", "https://example.com/special.mp4"));
        player.current().position = 25000;
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertEquals(1, player.players.size());
        assertEquals(View.VISIBLE, player.findViewById(R.id.player_error).getVisibility());

        press(player, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(View.GONE, player.findViewById(R.id.player_error).getVisibility());
        selectPlaybackLine(player, 1);
        assertTrue(line(player).endsWith("lineB"));
        assertEquals(0, player.current().position);
        assertEquals("Special", ((PlayEpisode) ReflectionHelpers.getField(player, "currentEpisode")).title);
    }

    @Test public void longDescriptionOpensOnlyOnClickAndReturnsFocusWhenClosed() throws Exception {
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String content = String.join(" ", Collections.nCopies(200, "A long movie description."));
                return new MockResponse().setBody(detail().replace("\"vod_play_from\"", "\"vod_content\":\"" + content
                        + "\",\"vod_play_from\""));
            }
        });
        ActivityController<DetailActivity> screen = Robolectric.buildActivity(DetailActivity.class,
                new Intent(app, DetailActivity.class).putExtra(DetailActivity.EXTRA_API_ID, "local")
                        .putExtra(DetailActivity.EXTRA_MOVIE_ID, "1")).create().start().resume().visible();
        screens.add(screen);
        await(() -> ReflectionHelpers.getField(screen.get(), "movie") != null);
        layoutDetail(screen.get(), 960, 540);
        View button = screen.get().findViewById(R.id.detail_description_button);
        TextView description = screen.get().findViewById(R.id.detail_desc);
        assertEquals(View.VISIBLE, button.getVisibility());
        assertTrue(button.requestFocus());
        assertEquals(2, description.getMaxLines());
        assertFalse(description.isFocusable());
        button.performClick();
        android.app.Dialog dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        assertEquals(2, description.getMaxLines());
        dialog.dismiss();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(button.hasFocus());
    }

    @Test public void skipsConfirmedHlsRangeWhilePlayingAndUsesOriginalPosition() throws Exception {
        app.settings().setVodAdSkip(true);
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(detail().replace(".mp4", ".m3u8"));
            }
        });
        TestPlayerActivity activity = player();
        VodMediaSources sources = ReflectionHelpers.getField(activity, "mediaSources");
        HlsAdSkipper skipper = ReflectionHelpers.getField(sources, "adSkipper");
        assertNotNull(skipper);
        String playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n"
                + "#EXTINF:4,\nmain/a.ts\n#EXTINF:4,\nmain/b.ts\n"
                + "#EXT-X-DISCONTINUITY\n# ppvod-ad-injected v1\n"
                + "#EXTINF:4,\nad/a.ts\n#EXTINF:4,\nad/b.ts\n"
                + "#EXT-X-DISCONTINUITY\n#EXTINF:4,\nmain/c.ts\n#EXT-X-ENDLIST\n";
        skipper.createPlaylistParser().parse(android.net.Uri.parse("https://example.com/1.m3u8"),
                new java.io.ByteArrayInputStream(playlist.getBytes("UTF-8")));
        FakePlayer player = activity.current();
        player.duration = 20000;
        player.state(Player.STATE_READY);
        player.position = 9000;
        player.proxy.setPlayWhenReady(false);
        activity.tick(500);
        assertEquals(9000L, player.position);
        player.proxy.setPlayWhenReady(true);
        activity.tick(500);
        assertEquals(16000L, player.position);
        assertEquals(20000L, player.duration);
    }

    @Test public void continuousBufferingSwitchesDespiteIsPlayingFalse() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current();
        first.state(Player.STATE_READY); first.state(Player.STATE_BUFFERING); player.onIsPlayingChanged(false);
        player.tick(14999);
        assertEquals(1, player.players.size());
        player.tick(1);
        assertEquals(2, player.players.size()); assertEquals(1, first.released); assertTrue(line(player).endsWith("lineB"));
    }
    @Test public void readyEndsBufferWindowsWithoutAccumulatingThem() throws Exception {
        TestPlayerActivity player = player(); player.current().state(Player.STATE_READY);
        for (int i = 0; i < 3; i++) {
            player.current().state(Player.STATE_BUFFERING);
            player.tick(7000);
            player.current().state(Player.STATE_READY);
        }
        assertEquals(1, player.players.size());
    }
    @Test public void pausedSeekingAndDisabledAutomaticSwitchDoNotSwitch() throws Exception {
        TestPlayerActivity player = player(); player.current().state(Player.STATE_READY);
        player.current().state(Player.STATE_BUFFERING); player.current().proxy.setPlayWhenReady(false); player.tick(6000);
        assertEquals(1, player.players.size());
        player.current().state(Player.STATE_READY); player.current().proxy.setPlayWhenReady(true);
        player.current().state(Player.STATE_BUFFERING); player.time += 4000;
        player.findViewById(R.id.player_seek).requestFocus();
        key(player, KeyEvent.KEYCODE_DPAD_RIGHT); player.tick(2000); assertEquals(1, player.players.size());
        player.current().state(Player.STATE_READY); app.settings().setAutoLineSwitch(false);
        player.current().state(Player.STATE_BUFFERING); player.tick(15000); assertEquals(1, player.players.size());
    }
    @Test public void exhaustedLinesDoNotLoopAndStoppingReleasesPlayer() throws Exception {
        TestPlayerActivity player = player();
        player.tick(9999);
        assertEquals(1, player.players.size());
        player.tick(1);
        assertEquals(2, player.players.size());
        player.tick(10000);
        player.tick(10000);
        assertEquals(2, player.players.size()); assertEquals(View.VISIBLE, player.findViewById(R.id.player_error).getVisibility());
        screens.get(0).pause().stop(); assertEquals(1, player.current().released);
        player.tick(10000); assertEquals(2, player.players.size());
    }
    @Test public void parsingFallbackIsLimitedToOneAndHttpErrorsDoNotRetryType() throws Exception {
        app.settings().setAutoLineSwitch(false);
        TestPlayerActivity player = player(); FakePlayer fake = player.current();
        PlaybackException badType = new PlaybackException("format", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED);
        player.onPlayerError(badType); assertEquals(2, fake.sources.size());
        player.onPlayerError(badType); assertEquals(2, fake.sources.size());
        assertEquals(View.VISIBLE, player.findViewById(R.id.player_error).getVisibility());
        assertTrue(fake.sources.get(1) instanceof com.google.android.exoplayer2.source.hls.HlsMediaSource);
    }
    @Test public void httpFailureDoesNotTriggerFormatFallback() throws Exception {
        app.settings().setAutoLineSwitch(false); TestPlayerActivity player = player();
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertEquals(1, player.current().sources.size());
    }

    @Test @Config(sdk = {16, 28})
    public void historyRetryRefreshesTheOriginalLineWithAutoSwitchOff() throws Exception {
        app.settings().setAutoLineSwitch(false);
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = "local"; saved.movieId = "1"; saved.movieName = "测试影片";
        saved.lineId = "local|lineA"; saved.episodeTitle = "第2集";
        saved.episodeUrl = "https://example.com/expired.mp4"; saved.position = 28000;

        TestPlayerActivity player = player(new Intent(app, PlayerActivity.class)
                .putExtra(PlayerActivity.EXTRA_API_ID, saved.apiLineId)
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, saved.movieId)
                .putExtra(PlayerActivity.EXTRA_FALLBACK_URL, saved.episodeUrl)
                .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved));
        int firstRequests = server.getRequestCount();
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertEquals(View.VISIBLE, player.findViewById(R.id.player_error).getVisibility());
        assertEquals(1, player.players.size());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(detail().replace("/2.mp4", "/fresh-2.mp4"));
            }
        });
        player.findViewById(R.id.player_error_retry).performClick();
        await(() -> player.players.size() == 2);
        assertEquals(firstRequests + 1, server.getRequestCount());
        assertEquals(saved.lineId, line(player));
        PlayEpisode episode = ReflectionHelpers.getField(player, "currentEpisode");
        assertEquals(saved.episodeTitle, episode.title);
        assertEquals("https://example.com/fresh-2.mp4", episode.url);
        assertEquals(saved.position, player.current().position);
        assertEquals(View.GONE, player.findViewById(R.id.player_error).getVisibility());
        assertNull(player.findViewById(R.id.player_clock).getBackground());
    }

    @Test @Config(sdk = {16, 28})
    public void historyRetryWithoutAnInitialEpisodeFetchesDetailAgain() throws Exception {
        app.settings().setAutoLineSwitch(false);
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = "local"; saved.movieId = "1"; saved.movieName = "测试影片";
        saved.lineId = "local|lineA"; saved.episodeTitle = "第2集"; saved.position = 18000;
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(detail().replace("lineA", "differentLine"));
            }
        });
        ActivityController<TestPlayerActivity> screen = Robolectric.buildActivity(TestPlayerActivity.class,
                new Intent(app, PlayerActivity.class).putExtra(PlayerActivity.EXTRA_API_ID, "local")
                        .putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1")
                        .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved)).create().start().resume().visible();
        screens.add(screen);
        TestPlayerActivity player = screen.get();
        await(() -> player.findViewById(R.id.player_error).getVisibility() == View.VISIBLE);
        assertTrue(player.players.isEmpty());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(detail());
            }
        });
        player.findViewById(R.id.player_error_retry).performClick();
        await(() -> player.players.size() == 1);
        assertEquals("local|lineA", line(player));
        assertEquals(saved.position, player.current().position);
        assertEquals("第2集", ((PlayEpisode) ReflectionHelpers.getField(player, "currentEpisode")).title);
    }

    @Test @Config(sdk = {16, 28})
    public void shortDetailViewportScrollsToEpisodes() throws Exception {
        Intent intent = new Intent(app, DetailActivity.class).putExtra(DetailActivity.EXTRA_API_ID, "local")
                .putExtra(DetailActivity.EXTRA_MOVIE_ID, "1");
        ActivityController<DetailActivity> screen = Robolectric.buildActivity(DetailActivity.class, intent)
                .create().start().resume().visible();
        screens.add(screen);
        await(() -> ReflectionHelpers.getField(screen.get(), "movie") != null);
        layoutDetail(screen.get(), 560, 220);
        androidx.recyclerview.widget.RecyclerView grid = screen.get().findViewById(R.id.detail_episodes);
        assertTrue(grid.canScrollVertically(1));
        grid.scrollBy(0, 600);
        View firstEpisode = grid.findViewHolderForAdapterPosition(1).itemView;
        assertTrue(firstEpisode.getBottom() <= grid.getHeight());
        assertTrue(firstEpisode.getTop() >= 0);
        assertTrue(firstEpisode.requestFocus());
        firstEpisode.performClick();
        org.robolectric.shadows.ShadowActivity.IntentForResult launch =
                Shadows.shadowOf(screen.get()).getNextStartedActivityForResult();
        assertEquals(0, launch.intent.getIntExtra(PlayerActivity.EXTRA_EPISODE, -1));
    }

    private static void layoutDetail(DetailActivity activity, int width, int height) {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, width, height);
    }

    @Test public void resultRestoresLatestLineEpisodeAndContinueWithoutWaitingForDisk() throws Exception {
        Intent detailIntent = new Intent(app, DetailActivity.class).putExtra(DetailActivity.EXTRA_API_ID, "local").putExtra(DetailActivity.EXTRA_MOVIE_ID, "1");
        ActivityController<DetailActivity> details = Robolectric.buildActivity(DetailActivity.class, detailIntent).create().start().resume().visible();
        screens.add(details); await(() -> ReflectionHelpers.getField(details.get(), "movie") != null);
        layoutDetail(details.get(), 1200, 640);
        details.get().findViewById(R.id.detail_play).performClick();
        org.robolectric.shadows.ShadowActivity.IntentForResult launch = Shadows.shadowOf(details.get()).getNextStartedActivityForResult();
        assertEquals(PlayerActivity.REQUEST_PLAYBACK, launch.requestCode);
        TestPlayerActivity player = player(launch.intent); player.current().state(Player.STATE_READY);
        key(player, KeyEvent.KEYCODE_3); player.current().state(Player.STATE_READY);
        key(player, KeyEvent.KEYCODE_3); player.current().state(Player.STATE_READY);
        selectPlaybackLine(player, 1); player.current().state(Player.STATE_READY);
        unblockDisk = new CountDownLatch(1); CountDownLatch blocked = new CountDownLatch(1);
        app.executors().disk().execute(() -> { blocked.countDown(); try { unblockDisk.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
        assertTrue(blocked.await(3, TimeUnit.SECONDS));
        player.current().position = 25000; player.finish();
        Intent result = Shadows.shadowOf(player).getResultIntent();
        Shadows.shadowOf(details.get()).receiveResult(launch.intent, Activity.RESULT_OK, result);
        assertEquals(2, (int) ReflectionHelpers.getField(details.get(), "selectedEpisode"));
        assertTrue(((String) ReflectionHelpers.getField(details.get(), "selectedLineId")).endsWith("lineB"));
        assertEquals("继续播放 第3集", ((TextView) details.get().findViewById(R.id.detail_continue)).getText().toString());
        androidx.recyclerview.widget.RecyclerView grid = details.get().findViewById(R.id.detail_episodes);
        layoutDetail(details.get(), 1200, 640);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(grid.findViewHolderForAdapterPosition(3)); assertTrue(grid.findViewHolderForAdapterPosition(3).itemView.hasFocus());
        details.get().findViewById(R.id.detail_continue).performClick();
        WatchHistoryItem next = (WatchHistoryItem) Shadows.shadowOf(details.get()).getNextStartedActivityForResult().intent.getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(2, next.episodeIndex); assertEquals(25000, next.position); assertTrue(next.lineId.endsWith("lineB"));
    }
    @Test public void nearEndResumeUsesNextEpisodeFromZero() throws Exception {
        WatchHistoryItem saved = new WatchHistoryItem(); saved.apiLineId = "local"; saved.movieId = "1";
        saved.lineId = "local|lineA"; saved.episodeTitle = "第1集"; saved.duration = 100000; saved.position = 99000;
        TestPlayerActivity player = player(new Intent(app, PlayerActivity.class).putExtra(PlayerActivity.EXTRA_API_ID, "local")
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1").putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved));
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex")); assertEquals(0, player.current().position);
    }

    @Test public void naturalEndAdvancesFromZeroAndReturnsCurrentEpisode() throws Exception {
        TestPlayerActivity player = player(); FakePlayer first = player.current();
        first.state(Player.STATE_READY); first.position = first.duration; first.state(Player.STATE_ENDED);
        assertEquals(2, player.players.size()); assertEquals(0, player.current().position);
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        player.current().state(Player.STATE_READY); player.current().position = 15000; player.finish();
        WatchHistoryItem result = (WatchHistoryItem) Shadows.shadowOf(player).getResultIntent().getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(1, result.episodeIndex); assertEquals("第2集", result.episodeTitle); assertEquals(15000, result.position);
    }

    @Test public void finalEpisodeEndRemainsAtZeroWhenReturningAndStopping() throws Exception {
        TestPlayerActivity player = player(new Intent(app, PlayerActivity.class).putExtra(PlayerActivity.EXTRA_API_ID, "local")
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1").putExtra(PlayerActivity.EXTRA_EPISODE, 2));
        FakePlayer fake = player.current(); fake.state(Player.STATE_READY); fake.position = fake.duration;
        fake.state(Player.STATE_ENDED); assertEquals(1, player.players.size()); player.finish();
        WatchHistoryItem result = (WatchHistoryItem) Shadows.shadowOf(player).getResultIntent().getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(2, result.episodeIndex); assertEquals(0, result.position);
        screens.get(0).pause().stop(); app.executors().disk().submit(() -> {}).get(3, TimeUnit.SECONDS);
        WatchHistoryItem saved = app.history().find("local", "1");
        assertNotNull(saved); assertEquals(2, saved.episodeIndex); assertEquals(0, saved.position);
    }

    @Test public void idleFromPlaybackFailureDoesNotTriggerASecondBufferRecovery() throws Exception {
        TestPlayerActivity player = player();
        player.current().state(Player.STATE_READY);
        for (int i = 0; i < 2; i++) {
            player.current().state(Player.STATE_BUFFERING); player.time += 1000; player.current().state(Player.STATE_READY);
        }
        player.current().state(Player.STATE_BUFFERING); player.time += 1000; player.current().state(Player.STATE_IDLE);
        assertEquals(1, player.players.size());
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        assertEquals(2, player.players.size()); assertTrue(line(player).endsWith("lineB"));
    }

    @Test public void pausingPersistsCurrentPositionWithoutWaitingForPeriodicSave() throws Exception {
        TestPlayerActivity player = player(); player.current().state(Player.STATE_READY);
        player.current().position = 27000; player.current().proxy.setPlayWhenReady(false);
        app.executors().disk().submit(() -> {}).get(3, TimeUnit.SECONDS);
        WatchHistoryItem saved = app.history().find("local", "1");
        assertNotNull(saved); assertEquals(27000, saved.position);
    }

    @Test public void recreatingNearEndSessionKeepsTheCurrentEpisode() throws Exception {
        TestPlayerActivity player = player(); player.current().state(Player.STATE_READY);
        player.current().position = 99000;
        android.os.Bundle saved = new android.os.Bundle(); screens.get(0).saveInstanceState(saved).pause().stop().destroy();
        screens.clear();
        ActivityController<TestPlayerActivity> restored = Robolectric.buildActivity(TestPlayerActivity.class, player.getIntent())
                .create(saved).start().resume().visible();
        screens.add(restored); await(() -> !restored.get().players.isEmpty());
        assertEquals(0, (int) ReflectionHelpers.getField(restored.get(), "episodeIndex"));
        assertEquals(99000, restored.get().current().position);
    }

    @Test public void historyFromRemovedCatalogSourceUsesSavedAddressAndProgress() throws Exception {
        WatchHistoryItem history = new WatchHistoryItem();
        history.apiLineId = "niuniu";
        history.movieId = "123";
        history.movieName = "Historical movie";
        history.lineId = "niuniu|line";
        history.episodeTitle = "Episode 3";
        history.episodeIndex = 2;
        history.episodeUrl = "https://example.com/saved.mp4";
        history.position = 42000;
        history.duration = 120000;

        TestPlayerActivity screen = player(new Intent(app, PlayerActivity.class)
                .putExtra(PlayerActivity.EXTRA_API_ID, history.apiLineId)
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, history.movieId)
                .putExtra(PlayerActivity.EXTRA_LINE_ID, history.lineId)
                .putExtra(PlayerActivity.EXTRA_RESUME_POSITION, history.position)
                .putExtra(PlayerActivity.EXTRA_FALLBACK_URL, history.episodeUrl)
                .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, history));
        assertEquals(42000, screen.current().position);
        screen.finish();
        Intent result = Shadows.shadowOf(screen).getResultIntent();
        WatchHistoryItem resumed = (WatchHistoryItem) result.getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(history.apiLineId, resumed.apiLineId);
        assertEquals(history.movieId, resumed.movieId);
        assertEquals(history.episodeIndex, resumed.episodeIndex);
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void recoveryWaitsForBackupAndKeepsTheSameEpisodeAndPosition() throws Exception {
        app.configure(new ApiLine("local", "主源", server.url("/api/").toString(), false),
                new ApiLine("backup", "备用源", server.url("/backup/").toString(), false));
        CountDownLatch searched = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                if (!request.getPath().startsWith("/backup/")) return new MockResponse().setResponseCode(503);
                searched.countDown();
                if (!proceed.await(2, TimeUnit.SECONDS)) return new MockResponse().setResponseCode(503);
                return new MockResponse().setBody("{\"list\":[{\"vod_id\":44,\"type_id\":1,\"vod_name\":\"测试影片\","
                        + "\"vod_year\":\"2024\",\"vod_play_from\":\"hls\",\"vod_play_url\":\""
                        + "EP03$https://example.com/new-3.mp4#EP02$https://example.com/new-2.mp4\"}]}");
            }
        });
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = "local"; saved.movieId = "1"; saved.movieName = "测试影片"; saved.movieYear = "2024";
        saved.lineId = "local|lineA"; saved.episodeTitle = "第2集"; saved.episodeIndex = 0;
        saved.episodeUrl = "https://example.com/old-2.mp4"; saved.position = 28000; saved.duration = 100000;
        assertTrue(app.history().addOrUpdate(saved));
        TestPlayerActivity player = player(new Intent(app, PlayerActivity.class)
                .putExtra(PlayerActivity.EXTRA_API_ID, "local").putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1")
                .putExtra(PlayerActivity.EXTRA_LINE_ID, saved.lineId)
                .putExtra(PlayerActivity.EXTRA_FALLBACK_URL, saved.episodeUrl)
                .putExtra(PlayerActivity.EXTRA_RESUME_POSITION, saved.position)
                .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved));
        try {
            player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
            assertTrue(searched.await(1, TimeUnit.SECONDS));
            assertEquals(1, player.players.size());
            assertEquals(View.GONE, player.findViewById(R.id.player_error).getVisibility());
            assertEquals(28000, app.history().find("local", "1").position);
        } finally {
            proceed.countDown();
        }
        await(() -> player.players.size() == 2);
        assertTrue(line(player).startsWith("backup|"));
        assertEquals(1, (int) ReflectionHelpers.getField(player, "episodeIndex"));
        assertEquals(28000, player.current().position);
    }

    @Test public void customOnlyResumeDoesNotTrySavedDefaultAddressAndFindsCustomBackup() throws Exception {
        ApiLine defaultSource = new ApiLine("liangzi", "Default", server.url("/default/").toString(), true);
        ReflectionHelpers.setField(app.sourceCatalog(), "defaults", Collections.singletonList(defaultSource));
        SettingsRepository settings = new SettingsRepository(app, app.sourceCatalog());
        ApiLine custom = settings.addCustomApi("Backup", server.url("/custom/").toString());
        settings.setUseDefaultApis(false);
        app.configure(settings);
        java.util.concurrent.atomic.AtomicInteger defaultRequests = new java.util.concurrent.atomic.AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if (!request.getPath().startsWith("/custom/")) {
                    defaultRequests.incrementAndGet();
                    return new MockResponse().setResponseCode(503);
                }
                return new MockResponse().setBody("{\"list\":[{\"vod_id\":44,\"type_id\":1,\"vod_name\":\"测试影片\","
                        + "\"vod_play_from\":\"hls\",\"vod_play_url\":\"第2集$https://example.com/custom.mp4\"}]}");
            }
        });
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = defaultSource.id;
        saved.movieId = "1";
        saved.movieName = "测试影片";
        saved.lineId = defaultSource.id + "|line";
        saved.episodeTitle = "第2集";
        saved.episodeUrl = server.url("/default/saved.mp4").toString();
        saved.position = 28000;
        saved.duration = 100000;
        TestPlayerActivity screen = player(new Intent(app, PlayerActivity.class)
                .putExtra(PlayerActivity.EXTRA_API_ID, saved.apiLineId)
                .putExtra(PlayerActivity.EXTRA_MOVIE_ID, saved.movieId)
                .putExtra(PlayerActivity.EXTRA_LINE_ID, saved.lineId)
                .putExtra(PlayerActivity.EXTRA_FALLBACK_URL, saved.episodeUrl)
                .putExtra(PlayerActivity.EXTRA_RESUME_POSITION, saved.position)
                .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved));
        await(() -> !screen.players.isEmpty());
        assertEquals(1, screen.players.size());
        assertTrue(line(screen).startsWith(custom.id + "|"));
        assertEquals(28000, screen.current().position);
        assertEquals(0, defaultRequests.get());
    }

    @Test public void recoveryExhaustionDoesNotReplaceHistoryWithAnUnmatchedEpisode() throws Exception {
        app.configure(new ApiLine("local", "主源", server.url("/api/").toString(), false),
                new ApiLine("backup", "备用源", server.url("/backup/").toString(), false));
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if (!request.getPath().startsWith("/backup/")) return new MockResponse().setResponseCode(503);
                return new MockResponse().setBody(detail().replace("第2集", "第8集"));
            }
        });
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = "local"; saved.movieId = "1"; saved.movieName = "测试影片";
        saved.lineId = "local|lineA"; saved.episodeTitle = "第2集";
        saved.episodeUrl = "https://example.com/old-2.mp4"; saved.position = 28000; saved.duration = 100000;
        assertTrue(app.history().addOrUpdate(saved));
        TestPlayerActivity player = player(new Intent(app, PlayerActivity.class)
                .putExtra(PlayerActivity.EXTRA_API_ID, "local").putExtra(PlayerActivity.EXTRA_MOVIE_ID, "1")
                .putExtra(PlayerActivity.EXTRA_LINE_ID, saved.lineId)
                .putExtra(PlayerActivity.EXTRA_FALLBACK_URL, saved.episodeUrl)
                .putExtra(PlayerActivity.EXTRA_RESUME_POSITION, saved.position)
                .putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved));
        player.onPlayerError(new PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS));
        await(() -> player.findViewById(R.id.player_error).getVisibility() == View.VISIBLE);
        assertEquals(1, player.players.size());
        player.finish();
        WatchHistoryItem snapshot = (WatchHistoryItem) Shadows.shadowOf(player).getResultIntent()
                .getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals(28000, snapshot.position);
        assertEquals("第2集", snapshot.episodeTitle);
        assertEquals(28000, app.history().find("local", "1").position);
    }

    @Test public void introSkipsOncePerNewEpisodeAndPictureChangesWithoutRebuilding() throws Exception {
        app.settings().setDefaultIntroSeconds(20);
        app.settings().setIntroSeconds("local", "1", 30);
        TestPlayerActivity player = player();
        FakePlayer first = player.current();
        first.state(Player.STATE_READY);
        assertEquals(30000, first.position);
        first.position = 2000;
        first.state(Player.STATE_BUFFERING);
        first.state(Player.STATE_READY);
        assertEquals(2000, first.position);

        player.findViewById(R.id.player_settings).performClick();
        PlayerOptionsDialog dialog = (PlayerOptionsDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
        android.widget.ListView options = dialog.findViewById(android.R.id.list);
        options.performItemClick(null, 0, 0);
        options.performItemClick(null, 1, 1);
        assertEquals(1, app.settings().pictureMode());
        assertEquals(1, player.players.size());
        dialog.onBackPressed();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(player.findViewById(R.id.player_settings).hasFocus());
        press(player, KeyEvent.KEYCODE_3);
        player.current().state(Player.STATE_READY);
        assertEquals(30000, player.current().position);
    }

    @Test public void outroWaitsForThresholdAndReusesNaturalEpisodeCompletion() throws Exception {
        app.settings().setDefaultIntroSeconds(10);
        app.settings().setDefaultOutroSeconds(20);
        TestPlayerActivity activity = player();
        FakePlayer first = activity.current();
        first.state(Player.STATE_READY);
        assertEquals(10000, first.position);
        first.position = 79999;
        activity.tick(500);
        assertEquals(79999, first.position);
        first.position = 80000;
        activity.tick(500);
        assertEquals(first.duration, first.position);
        first.position = 81000;
        activity.tick(500);
        assertEquals(81000, first.position); // One seek per playback.
        first.state(Player.STATE_ENDED);
        assertNotSame(first, activity.current());
        activity.current().state(Player.STATE_READY);
        assertEquals(10000, activity.current().position);
    }

    @Test public void overlappingSkipRangesDoNotFinishAShortVideo() throws Exception {
        app.settings().setDefaultIntroSeconds(30);
        app.settings().setDefaultOutroSeconds(30);
        TestPlayerActivity activity = player();
        FakePlayer first = activity.current();
        first.duration = 45000;
        first.state(Player.STATE_READY);
        assertEquals(30000, first.position);
        activity.tick(500);
        assertEquals(30000, first.position);
        assertSame(first, activity.current());
    }

    @Test public void failedFirstDetailCanLaunchLastUrlWithOriginalHistoryMetadata() throws Exception {
        server.setDispatcher(new Dispatcher() { @Override public MockResponse dispatch(RecordedRequest request) { return new MockResponse().setResponseCode(500); } });
        WatchHistoryItem saved = new WatchHistoryItem(); saved.apiLineId = "local"; saved.movieId = "1";
        saved.lineId = "local|lineA"; saved.lineName = "lineA"; saved.apiLineName = "测试源";
        saved.movieName = "上次影片"; saved.episodeIndex = 2; saved.episodeTitle = "第3集";
        saved.episodeUrl = "https://example.com/3.mp4"; saved.position = 25000; saved.duration = 100000;
        Intent intent = new Intent(app, DetailActivity.class).putExtra(DetailActivity.EXTRA_API_ID, "local")
                .putExtra(DetailActivity.EXTRA_MOVIE_ID, "1").putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, saved);
        ActivityController<DetailActivity> detail = Robolectric.buildActivity(DetailActivity.class, intent).create().start().resume().visible();
        screens.add(detail); await(() -> (boolean) ReflectionHelpers.getField(detail.get(), "fallbackOffered"));
        android.app.Dialog prompt = org.robolectric.shadows.ShadowDialog.getLatestDialog(); assertNotNull(prompt);
        prompt.findViewById(R.id.dialog_ok).performClick();
        Intent launch = Shadows.shadowOf(detail.get()).getNextStartedActivityForResult().intent;
        assertTrue(launch.getBooleanExtra(PlayerActivity.EXTRA_USE_LAST_URL, false));
        TestPlayerActivity player = player(launch); player.current().state(Player.STATE_READY); player.finish();
        WatchHistoryItem result = (WatchHistoryItem) Shadows.shadowOf(player).getResultIntent().getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals("上次影片", result.movieName); assertEquals(2, result.episodeIndex); assertEquals("第3集", result.episodeTitle);
        assertEquals(25000, result.position); assertEquals(1, server.getRequestCount());
    }
}
