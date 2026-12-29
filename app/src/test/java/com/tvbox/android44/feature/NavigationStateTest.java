package com.tvbox.android44.feature;

import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.ui.*;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.local.HistoryStore;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.DoubanClient;
import com.tvbox.android44.data.remote.dto.DoubanHotResponseDto;
import com.tvbox.android44.data.repository.*;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.AiRecommendItem;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.feature.home.HomeFragment;
import com.tvbox.android44.feature.detail.DetailActivity;
import com.tvbox.android44.feature.main.MainActivity;
import com.tvbox.android44.feature.search.SearchFragment;
import com.tvbox.android44.feature.player.PlayerActivity;
import com.tvbox.android44.feature.settings.ConfigHttpServer;
import com.tvbox.android44.feature.settings.LoopbackPhoneSearchFragment;
import com.tvbox.android44.testutil.TestSettings;
import okhttp3.mockwebserver.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19}, application = NavigationStateTest.LocalApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class NavigationStateTest {
    public static class LocalApplication extends TvBoxApp {
        private SettingsRepository testSettings;
        private MovieRepository testMovies;
        private MultiSourceSearch testSearch;
        private TitleSuggestionRepository testTitleSuggestions;
        private DoubanRepository testDouban;
        private volatile List<WatchHistoryItem> historyItems = Collections.emptyList();
        private HistoryStore testHistory;
        void configure(String url) {
            configure(new ApiLine("local", "测试源", url, false));
        }
        void configure(ApiLine... sources) {
            configure(new TestSettings(sources));
        }
        void configure(SettingsRepository settings) {
            testSettings = settings;
            testMovies = new MovieRepository(executors().network(), executors().sourceRequests());
            testSearch = new MultiSourceSearch(executors().network(), testMovies, testSettings);
        }
        @Override public SettingsRepository settings() { return testSettings == null ? super.settings() : testSettings; }
        @Override public MovieRepository movies() { return testMovies == null ? super.movies() : testMovies; }
        @Override public MultiSourceSearch search() { return testSearch == null ? super.search() : testSearch; }
        @Override public TitleSuggestionRepository titleSuggestions() {
            if (testTitleSuggestions == null) throw new IllegalStateException("Missing local suggestion fixture");
            return testTitleSuggestions;
        }
        void configureHotFeed(DoubanClient client) {
            testDouban = new DoubanRepository(executors().network(), this, client);
        }
        @Override public DoubanRepository douban() { return testDouban == null ? super.douban() : testDouban; }
        @Override public synchronized HistoryStore history() {
            if (testHistory == null) {
                testHistory = new HistoryStore(this) {
                    @Override public synchronized List<WatchHistoryItem> load() {
                        return new ArrayList<>(historyItems);
                    }
                };
            }
            return testHistory;
        }
    }
    public static class MenuHintSearchFragment extends SearchFragment {
        int opened;
        @Override public void openPhoneSearch() { opened++; }
    }
    private MockWebServer server;
    private ActivityController<MainActivity> controller;
    @Before public void setUp() throws Exception {
        server = new MockWebServer(); server.start();
        LocalApplication app = (LocalApplication) RuntimeEnvironment.getApplication();
        app.configure(server.url("/api/").toString());
        app.testTitleSuggestions = TitleSuggestionRepositoryTest.fixture(server.url("/suggest/"));
        server.setDispatcher(new Dispatcher() {
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody("{\"page\":1,\"pagecount\":1,\"total\":2,\"class\":["
                        + "{\"type_id\":1,\"type_pid\":0,\"type_name\":\"电影\"},"
                        + "{\"type_id\":2,\"type_pid\":1,\"type_name\":\"动作\"}],\"list\":["
                        + "{\"vod_id\":100,\"type_id\":2,\"vod_name\":\"影片一\"},"
                        + "{\"vod_id\":101,\"type_id\":2,\"vod_name\":\"影片二\"}]}" );
            }
        });
        controller = Robolectric.buildActivity(MainActivity.class).create().start().resume().postResume().visible();
    }
    @After public void tearDown() throws Exception {
        controller.pause().stop().destroy(); TvBoxApp.get().executors().shutdown(); server.shutdown();
    }
    private void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            new java.util.concurrent.CountDownLatch(1).await(10, TimeUnit.MILLISECONDS);
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue("UI did not reach expected state", condition.getAsBoolean());
    }
    @Test public void homeUsesSourceContentAndSavesCategorySelection() throws Exception {
        clickHomeTab("1");
        HomeFragment home = (HomeFragment) controller.get().getSupportFragmentManager().findFragmentByTag("HOME");
        Bundle saved = new Bundle(); home.onSaveInstanceState(saved);
        assertEquals("1", saved.getString("tab")); assertEquals("local", saved.getString("api"));
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
        for (int i = 1; i < server.getRequestCount(); i++) {
            assertTrue(server.takeRequest(5, TimeUnit.SECONDS).getPath().startsWith("/api/"));
        }
    }

    @Test public void homeSkipsFailedAndEmptySourcesAndUsesBackupForCategories() throws Exception {
        List<String> pages = Collections.synchronizedList(new ArrayList<String>());
        List<String> categories = Collections.synchronizedList(new ArrayList<String>());
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if ("list".equals(request.getRequestUrl().queryParameter("ac"))) {
                    categories.add(path);
                    // A late category response from the failed source must not appear with the backup.
                    return "/working/".equals(path)
                            ? new MockResponse().setBody("{\"class\":[{\"type_id\":7,\"type_name\":\"备用分类\"}]}")
                            : new MockResponse().setBodyDelay(300, TimeUnit.MILLISECONDS)
                                    .setBody("{\"class\":[{\"type_id\":9,\"type_name\":\"旧分类\"}]}");
                }
                pages.add(path);
                if ("/primary/".equals(path)) return new MockResponse().setResponseCode(504);
                if ("/empty/".equals(path)) return new MockResponse().setBody("{\"list\":[]}");
                return homeMovies();
            }
        }, "primary", "empty", "working");

        RecyclerView grid = controller.get().findViewById(R.id.home_grid);
        RecyclerView tabs = homeHeader().findViewById(R.id.home_tabs);
        ChipAdapter chips = (ChipAdapter) tabs.getAdapter();
        await(() -> homePosters(grid).getItemCount() == 1 && chips.indexOf("7") >= 0);
        assertEquals(Arrays.asList("/primary/", "/empty/", "/working/"), new ArrayList<>(pages));
        assertTrue(categories.contains("/working/"));
        assertEquals(-1, chips.indexOf("9"));
        Movie shown = (Movie) homePosters(grid).entries().get(0).payload;
        assertEquals("working", shown.apiLineId);
        assertEquals("primary", TvBoxApp.get().settings().currentApi().id);
        android.widget.TextView status = homeHeader().findViewById(R.id.home_status);
        assertTrue(status.getText().toString().contains("working"));
        assertFalse(status.isFocusable());
    }

    private void clickHomeTab(String id) throws Exception {
        RecyclerView tabs = homeHeader().findViewById(R.id.home_tabs);
        ChipAdapter chips = (ChipAdapter) tabs.getAdapter();
        await(() -> chips.indexOf(id) >= 0);
        tabs.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY));
        tabs.layout(0, 0, 1200, 100);
        assertTrue(tabs.findViewHolderForAdapterPosition(chips.indexOf(id)).itemView.performClick());
    }

    @Test public void homeSwitchesWhenTheDefaultRepliesSuccessfullyWithNoMovies() throws Exception {
        List<String> pages = Collections.synchronizedList(new ArrayList<>());
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if ("detail".equals(request.getRequestUrl().queryParameter("ac"))) pages.add(path);
                if ("/primary/".equals(path)) return new MockResponse().setBody("{\"list\":[]}");
                return homeMovies();
            }
        }, "primary", "working");
        RecyclerView grid = controller.get().findViewById(R.id.home_grid);
        await(() -> homePosters(grid).getItemCount() == 1);
        Movie shown = (Movie) homePosters(grid).entries().get(0).payload;
        assertEquals("working", shown.apiLineId);
        assertEquals("primary", TvBoxApp.get().settings().currentApi().id);
        assertEquals(Arrays.asList("/primary/", "/working/"), new ArrayList<>(pages));
    }

    @Test public void hotCardsArePagedAndOpenedUsingTheSelectedVideoSource() throws Exception {
        List<String> lookups = Collections.synchronizedList(new ArrayList<>());
        List<Integer> offsets = Collections.synchronizedList(new ArrayList<>());
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String title = request.getRequestUrl().queryParameter("wd");
                if (title == null) return homeMovies();
                lookups.add(request.getRequestUrl().encodedPath() + title);
                return new MockResponse().setBody("{\"list\":["
                        + "{\"vod_id\":4,\"type_id\":1,\"vod_name\":\"热播剧续集\",\"vod_year\":\"2025\"},"
                        + "{\"vod_id\":8,\"type_id\":1,\"vod_name\":\"热播剧\",\"vod_year\":\"2003\"},"
                        + "{\"vod_id\":9,\"type_id\":1,\"vod_name\":\"热播剧\",\"vod_year\":\"2025\"}]}");
            }
        }, "primary");
        ((LocalApplication) TvBoxApp.get()).configureHotFeed(new DoubanClient() {
            @Override public DoubanHotResponseDto recentHot(String category, int start, int limit, CancelScope scope) {
                assertEquals(CATEGORY_TV, category);
                offsets.add(start);
                String item = start == 0
                        ? "{\"id\":\"a\",\"title\":\"热播剧\",\"rating\":{\"value\":8.5},\"card_subtitle\":\"2025 / 剧情\"}"
                        : "{\"id\":\"b\",\"title\":\"第二页剧集\"}";
                return new com.google.gson.Gson().fromJson("{\"total\":21,\"items\":[" + item + "]}", DoubanHotResponseDto.class);
            }
        });

        clickHomeTab("douban-hot");
        RecyclerView grid = controller.get().findViewById(R.id.home_grid);
        PosterGridAdapter posters = homePosters(grid);
        await(() -> posters.indexOfKey("douban-hot|a") == 0);
        grid.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY));
        grid.layout(0, 0, 1200, 700);
        await(() -> posters.getItemCount() == 2);
        assertEquals(Arrays.asList(0, 20), new ArrayList<>(offsets));
        assertTrue(posters.entries().get(0).subtitle.contains("8.5"));
        assertTrue(lookups.isEmpty());

        View card = grid.findViewHolderForAdapterPosition(1).itemView;
        assertTrue(card.requestFocus());
        assertTrue(card.performClick());
        org.robolectric.shadows.ShadowActivity activity = Shadows.shadowOf(controller.get());
        await(() -> activity.peekNextStartedActivityForResult() != null);
        android.content.Intent detail = activity.getNextStartedActivityForResult().intent;
        assertEquals("9", detail.getStringExtra(DetailActivity.EXTRA_MOVIE_ID));
        assertEquals("primary", detail.getStringExtra(DetailActivity.EXTRA_API_ID));
        assertEquals(Collections.singletonList("/primary/热播剧"), new ArrayList<>(lookups));
    }

    @Test public void hotFeedFailureReturnsToTheAvailableSource() throws Exception {
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) { return homeMovies(); }
        }, "primary");
        ((LocalApplication) TvBoxApp.get()).configureHotFeed(new DoubanClient() {
            @Override public DoubanHotResponseDto recentHot(String category, int start, int limit, CancelScope scope)
                    throws java.io.IOException {
                throw new java.io.IOException("offline");
            }
        });
        clickHomeTab("douban-hot");
        android.widget.TextView status = homeHeader().findViewById(R.id.home_status);
        PosterGridAdapter posters = homePosters(controller.get().findViewById(R.id.home_grid));
        await(() -> posters.getItemCount() == 1 && status.getText().toString().contains("热播暂不可用"));
        assertTrue(posters.entries().get(0).payload instanceof Movie);
        ChipAdapter chips = (ChipAdapter) ((RecyclerView) homeHeader().findViewById(R.id.home_tabs)).getAdapter();
        assertTrue(chips.chips().get(chips.indexOf("all")).selected);
        assertEquals("primary", TvBoxApp.get().settings().currentApi().id);
    }

    @Test public void disablingDoubanWhileItIsSelectedReturnsToAllAndHidesTheTab() throws Exception {
        ((LocalApplication) TvBoxApp.get()).configureHotFeed(new DoubanClient() {
            @Override public DoubanHotResponseDto recentHot(String category, int start, int limit, CancelScope scope) {
                return new com.google.gson.Gson().fromJson(
                        "{\"items\":[{\"id\":\"x\",\"title\":\"Hot fixture\"}]}", DoubanHotResponseDto.class);
            }
        });
        clickHomeTab("douban-hot");
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(activity.findViewById(R.id.settings_douban_hot).performClick());
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        RecyclerView tabs = homeHeader().findViewById(R.id.home_tabs);
        ChipAdapter chips = (ChipAdapter) tabs.getAdapter();
        assertEquals(-1, chips.indexOf("douban-hot"));
        assertTrue(chips.chips().get(chips.indexOf("all")).selected);
        assertEquals(View.GONE, homeHeader().findViewById(R.id.home_filters).getVisibility());
    }

    @Test public void homeExhaustsBackupsOnceAndRetryPrefersTheDefaultAgain() throws Exception {
        AtomicBoolean primaryRecovered = new AtomicBoolean();
        List<String> pages = Collections.synchronizedList(new ArrayList<String>());
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if ("detail".equals(request.getRequestUrl().queryParameter("ac"))) pages.add(path);
                if ("/primary/".equals(path)) {
                    return primaryRecovered.get() ? homeMovies() : new MockResponse().setBody("{\"list\":[]}");
                }
                return new MockResponse().setResponseCode(503);
            }
        }, "primary", "backup");

        View retry = controller.get().findViewById(R.id.state_retry);
        await(() -> retry.getVisibility() == View.VISIBLE);
        assertEquals(Arrays.asList("/primary/", "/backup/"), new ArrayList<>(pages));
        primaryRecovered.set(true);
        retry.performClick();
        RecyclerView grid = controller.get().findViewById(R.id.home_grid);
        await(() -> homePosters(grid).getItemCount() == 1);
        assertEquals(Arrays.asList("/primary/", "/backup/", "/primary/"), new ArrayList<>(pages));
        Movie shown = (Movie) homePosters(grid).entries().get(0).payload;
        assertEquals("primary", shown.apiLineId);
    }

    @Test public void homeContinuesUnfinishedHistoryUsingTheOriginalSourceAndProgress() throws Exception {
        MainActivity activity = controller.get();
        View section = homeHeader().findViewById(R.id.home_continue_section);
        RecyclerView row = homeHeader().findViewById(R.id.home_continue_grid);
        assertEquals(View.GONE, section.getVisibility());
        List<WatchHistoryItem> items = new ArrayList<>();
        items.add(historyItem("finished", 99000));
        items.add(historyItem("not-started", 0));
        for (int i = 0; i < 7; i++) items.add(historyItem("item-" + i, 30000));
        ((LocalApplication) RuntimeEnvironment.getApplication()).historyItems = items;
        HomeFragment home = (HomeFragment) activity.getSupportFragmentManager().findFragmentByTag("HOME");
        home.onHistoryChanged();
        await(() -> row.getAdapter().getItemCount() == 6);
        assertEquals(View.VISIBLE, section.getVisibility());
        PosterEntry first = ((PosterGridAdapter) row.getAdapter()).entries().get(0);
        assertEquals("old-source|item-0", first.key);
        assertEquals("第3集 · 剩余 2 分钟", first.badge);
        row.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY));
        row.layout(0, 0, 1000, 100);
        View card = row.findViewHolderForAdapterPosition(0).itemView;
        android.widget.ProgressBar progress = card.findViewById(R.id.poster_progress);
        assertEquals(30, progress.getProgress());
        assertTrue(card.requestFocus());
        card.performClick();
        org.robolectric.shadows.ShadowActivity.IntentForResult started =
                Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertEquals(PlayerActivity.class.getName(), started.intent.getComponent().getClassName());
        WatchHistoryItem history = (WatchHistoryItem) started.intent.getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        assertEquals("old-source", history.apiLineId);
        assertEquals(2, history.episodeIndex);
        assertEquals(30000, history.position);
    }

    @Test @Config(sdk = {16, 19, 28}, qualifiers = "w960dp-h540dp-land")
    public void browsingHomeScrollsHeaderContinueAndLatestAsOnePage() throws Exception {
        startScrollableHome();
        MainActivity activity = controller.get();
        View header = homeHeader();
        View navigation = header.findViewById(R.id.nav_bar);
        View resume = header.findViewById(R.id.home_continue_section);
        RecyclerView page = activity.findViewById(R.id.home_grid);
        assertTrue(header.isShown());
        assertTrue(navigation.isShown());
        assertTrue(page.canScrollVertically(1));
        int top = header.getTop();
        page.scrollBy(0, 30);
        assertEquals(top - 30, header.getTop());
        assertEquals(View.VISIBLE, navigation.getVisibility());
        assertEquals(View.VISIBLE, resume.getVisibility());
        page.scrollBy(0, 500);
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertSame(navigation, activity.findViewById(R.id.nav_bar));
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertSame(navigation, header.findViewById(R.id.nav_bar));
    }

    @Test @Config(sdk = {16, 19, 28}, qualifiers = "w960dp-h540dp-land")
    public void partiallyVisibleFirstRowKeepsThePageScrollable() throws Exception {
        startScrollableHome();
        MainActivity activity = controller.get();
        View header = homeHeader();
        View navigation = header.findViewById(R.id.nav_bar);
        RecyclerView grid = activity.findViewById(R.id.home_grid);
        layoutHomeViewport(activity, 960, header.getHeight() + 45);
        View first = grid.findViewHolderForAdapterPosition(1).itemView;
        assertTrue(first.getBottom() > grid.getHeight());
        assertTrue(first.requestFocus());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        assertTrue(grid.canScrollVertically(1));
        assertTrue(first.hasFocus());
        assertEquals(View.VISIBLE, navigation.getVisibility());
        grid.scrollBy(0, 600);
        assertTrue(grid.getChildCount() < grid.getAdapter().getItemCount());
    }

    @Test @Config(sdk = {16, 19, 28}, qualifiers = "w960dp-h540dp-land")
    public void homeReturnsToTopWithoutRestoringHiddenNavigation() throws Exception {
        startScrollableHome();
        MainActivity activity = controller.get();
        RecyclerView page = activity.findViewById(R.id.home_grid);
        View header = homeHeader();
        View navigation = header.findViewById(R.id.nav_bar);
        page.scrollBy(0, 360);
        assertTrue(page.canScrollVertically(-1));
        page.scrollBy(0, -2000);
        assertFalse(page.canScrollVertically(-1));
        assertTrue(header.isShown());
        assertTrue(navigation.isShown());
        assertTrue(header.findViewById(R.id.home_continue_section).isShown());
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w560dp-h250dp-land")
    public void phoneHomeWithContinueWatchingCanReachLatestMovies() throws Exception {
        startScrollableHome();
        MainActivity activity = controller.get();
        RecyclerView page = activity.findViewById(R.id.home_grid);
        View continueSection = homeHeader().findViewById(R.id.home_continue_section);
        View latest = homeHeader().findViewById(R.id.home_section_title);
        layoutHomeViewport(activity, 560, 220);
        assertTrue(continueSection.isShown());
        assertTrue(page.canScrollVertically(1));
        RecyclerView history = homeHeader().findViewById(R.id.home_continue_grid);
        View current = history.findViewHolderForAdapterPosition(0).itemView;
        assertTrue(current.requestFocus());
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN));
        layoutHomeViewport(activity, 560, 220);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        View focused = page.findFocus();
        assertNotNull(focused);
        assertEquals(1, page.getChildAdapterPosition(page.findContainingItemView(focused)));
        View first = page.findViewHolderForAdapterPosition(1).itemView;
        assertTrue(first.getTop() < page.getHeight());
        assertTrue(first.getBottom() > 0);
        assertTrue(first.requestFocus());
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP));
        layoutHomeViewport(activity, 560, 220);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500));
        assertTrue(history.hasFocus());
        page.scrollBy(0, -homeHeader().getHeight() * 2);
        assertFalse(page.canScrollVertically(-1));
        assertTrue(continueSection.isShown());
        assertEquals(View.VISIBLE, latest.getVisibility());
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w560dp-h250dp-land")
    public void verticalSwipeOnHomeHeaderMovesTheWholePage() throws Exception {
        startScrollableHome();
        MainActivity activity = controller.get();
        RecyclerView page = activity.findViewById(R.id.home_grid);
        layoutHomeViewport(activity, 560, 220);
        page.scrollToPosition(0);
        layoutHomeViewport(activity, 560, 220);
        View header = homeHeader();
        int originalTop = header.getTop();
        long start = android.os.SystemClock.uptimeMillis();
        sendHomeTouch(page, start, start, MotionEvent.ACTION_DOWN, 190);
        sendHomeTouch(page, start, start + 100, MotionEvent.ACTION_MOVE, 135);
        sendHomeTouch(page, start, start + 200, MotionEvent.ACTION_MOVE, 30);
        sendHomeTouch(page, start, start + 400, MotionEvent.ACTION_UP, 30);
        assertTrue(header.getTop() < originalTop);
        assertTrue(page.canScrollVertically(-1));
    }

    private static void sendHomeTouch(RecyclerView page, long start, long time, int action, float y) {
        MotionEvent event = MotionEvent.obtain(start, time, action, 100, y, 0);
        try {
            page.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land")
    public void storedCinemaPreferenceUpgradesToDefaultHome() throws Exception {
        android.content.SharedPreferences preferences = RuntimeEnvironment.getApplication()
                .getSharedPreferences("settings", android.content.Context.MODE_PRIVATE);
        preferences.edit().putString("theme", "cinema")
                .putString("font", SettingsRepository.FONT_LARGE).apply();

        startScrollableHome();

        MainActivity activity = controller.get();
        assertTrue(activity.findViewById(R.id.home_section_title).isShown());
        assertTrue(activity.findViewById(R.id.home_continue_section).isShown());
        assertTrue(activity.findViewById(R.id.nav_history).isShown());
        assertFalse(preferences.contains("theme"));
        assertEquals(SettingsRepository.FONT_LARGE, TvBoxApp.get().settings().fontScale());
    }

    private void startScrollableHome() throws Exception {
        List<String> movies = new ArrayList<>();
        for (int i = 1; i <= 36; i++) {
            movies.add("{\"vod_id\":" + i + ",\"type_id\":7,\"vod_name\":\"影片 " + i + "\"}");
        }
        String response = "{\"page\":1,\"pagecount\":1,\"total\":36,"
                + "\"class\":[{\"type_id\":7,\"type_name\":\"Films\"}],"
                + "\"list\":[" + android.text.TextUtils.join(",", movies) + "]}";
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody(response);
            }
        }, "primary");
        MainActivity activity = controller.get();
        View resume = homeHeader().findViewById(R.id.home_continue_section);
        RecyclerView list = activity.findViewById(R.id.home_grid);
        HomeFragment home = (HomeFragment) activity.getSupportFragmentManager().findFragmentByTag("HOME");
        ((LocalApplication) RuntimeEnvironment.getApplication()).historyItems =
                Collections.singletonList(historyItem("resume", 30000));
        home.onHistoryChanged();
        await(() -> homePosters(list).getItemCount() == 36 && resume.getVisibility() == View.VISIBLE);
        layoutHomeViewport(activity);
        assertTrue(homeHeader().findViewById(R.id.nav_history).requestFocus());
    }

    private static void layoutHomeViewport(MainActivity activity) {
        layoutHomeViewport(activity, 960, 540);
    }

    private static void layoutHomeViewport(MainActivity activity, int width, int height) {
        View decor = activity.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, width, height);
    }

    private View homeHeader() {
        HomeFragment home = (HomeFragment) controller.get().getSupportFragmentManager().findFragmentByTag("HOME");
        return org.robolectric.util.ReflectionHelpers.getField(home, "browseHeader");
    }

    private static PosterGridAdapter homePosters(RecyclerView grid) {
        return (PosterGridAdapter) ((ConcatAdapter) grid.getAdapter()).getAdapters().get(1);
    }

    private static WatchHistoryItem historyItem(String id, long position) {
        WatchHistoryItem item = new WatchHistoryItem();
        item.apiLineId = "old-source";
        item.movieId = id;
        item.movieName = id;
        item.lineId = "old-source|line";
        item.episodeIndex = 2;
        item.duration = 100000;
        item.position = position;
        return item;
    }

    @Test public void phoneSearchSubmitsKeywordToTvAndLeavingSearchStopsTheSession() throws Exception {
        MainActivity activity = controller.get();
        SearchFragment search = new LoopbackPhoneSearchFragment();
        activity.getSupportFragmentManager().beginTransaction()
                .add(R.id.content, search, "SEARCH").hide(search).commitNow();
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        ConfigHttpServer session = openLoopbackSearch(search);
        String url = "http://127.0.0.1:" + session.port() + "/" + session.token();
        Future<Integer> response = TvBoxApp.get().executors().network().submit(() -> {
            java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            connection.setConnectTimeout(2000);
            connection.setReadTimeout(6000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            try {
                try (java.io.OutputStream stream = connection.getOutputStream()) {
                    stream.write("query=%E5%BD%B1%E7%89%87%E4%B8%80".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                return connection.getResponseCode();
            } finally {
                connection.disconnect();
            }
        });
        await(response::isDone);
        assertEquals(200, (int) response.get());
        EditText input = activity.findViewById(R.id.search_input);
        RecyclerView results = activity.findViewById(R.id.search_grid);
        await(() -> !session.isRunning() && results.getAdapter().getItemCount() == 2
                && org.robolectric.util.ReflectionHelpers.getField(search, "phoneSearchSession") == null);
        assertEquals("影片一", input.getText().toString());
        assertEquals(input.length(), input.getSelectionStart());

        ConfigHttpServer reopened = openLoopbackSearch(search);
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(search.isHidden());
        assertFalse(reopened.isRunning());
    }

    @Test @Config(sdk = {16, 28})
    public void phoneSearchMenuHintSharesStylingAndSettingWithoutDisablingShortcut() {
        MainActivity activity = controller.get();
        MenuHintSearchFragment search = new MenuHintSearchFragment();
        activity.getSupportFragmentManager().beginTransaction()
                .add(R.id.content, search, "SEARCH").hide(search).commitNow();
        showSearchPage();
        android.widget.TextView button = activity.findViewById(R.id.search_phone);
        String label = activity.getString(R.string.search_phone_action);
        String key = activity.getString(R.string.search_phone_menu_shortcut);
        android.text.Spanned text = (android.text.Spanned) button.getText();
        assertEquals(label + " " + key, text.toString());
        android.text.style.RelativeSizeSpan size = text.getSpans(0, text.length(),
                android.text.style.RelativeSizeSpan.class)[0];
        android.text.style.ForegroundColorSpan color = text.getSpans(0, text.length(),
                android.text.style.ForegroundColorSpan.class)[0];
        assertEquals(0.75f, size.getSizeChange(), 0f);
        assertEquals(activity.getResources().getColor(R.color.accent), color.getForegroundColor());
        assertEquals(label.length() + 1, text.getSpanStart(size));
        assertEquals(text.getSpanStart(size), text.getSpanStart(color));
        assertEquals(text.length(), text.getSpanEnd(size));
        assertEquals(text.length(), text.getSpanEnd(color));

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        activity.findViewById(R.id.settings_shortcut_hints).performClick();
        showSearchPage();
        assertSame(button, activity.findViewById(R.id.search_phone));
        assertEquals(label, button.getText().toString());
        searchKey(activity, KeyEvent.KEYCODE_MENU);
        assertEquals(1, search.opened);
        assertTrue(button.performClick());
        assertEquals(2, search.opened);

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        activity.findViewById(R.id.settings_shortcut_hints).performClick();
        showSearchPage();
        assertEquals(label + " " + key, button.getText().toString());
    }

    private static ConfigHttpServer openLoopbackSearch(SearchFragment search) {
        assertTrue("Search fragment must be resumed before opening a session", search.isResumed());
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(search, "openPhoneSearchAt",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String.class, "127.0.0.1"));
        ConfigHttpServer session = org.robolectric.util.ReflectionHelpers.getField(search, "phoneSearchSession");
        assertNotNull(session);
        assertTrue(session.isRunning());
        return session;
    }

    private void restartWithSources(Dispatcher dispatcher, String... names) {
        controller.pause().stop().destroy();
        ApiLine[] sources = new ApiLine[names.length];
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            sources[i] = new ApiLine(name, name, server.url("/" + name + "/").toString(), false);
        }
        server.setDispatcher(dispatcher);
        ((LocalApplication) RuntimeEnvironment.getApplication()).configure(sources);
        controller = Robolectric.buildActivity(MainActivity.class).create().start().resume().postResume().visible();
    }

    private static MockResponse homeMovies() {
        return new MockResponse().setBody("{\"page\":1,\"pagecount\":1,\"total\":1,"
                + "\"list\":[{\"vod_id\":300,\"type_id\":7,\"vod_name\":\"测试影片\"}]}");
    }
    @Test public void presetQueryBeforeViewCreationRunsAndQueryIsSaved() throws Exception {
        SearchFragment search = new SearchFragment();
        search.presetQuery("影片一");
        controller.get().getSupportFragmentManager().beginTransaction().replace(R.id.content, search, "test-search").commitNow();
        RecyclerView grid = search.getView().findViewById(R.id.search_grid);
        await(() -> grid.getAdapter().getItemCount() == 2);
        assertEquals("影片一", ((EditText) search.getView().findViewById(R.id.search_input)).getText().toString());
        Bundle saved = new Bundle(); search.onSaveInstanceState(saved);
        assertEquals("影片一", saved.getString("query"));
    }
    @Test public void bookmarkTracksStableCardAfterMetadataChangesAndReordering() throws Exception {
        RecyclerView grid = controller.get().findViewById(R.id.home_grid);
        await(() -> homePosters(grid).getItemCount() == 2);
        grid.setItemAnimator(null);
        grid.measure(android.view.View.MeasureSpec.makeMeasureSpec(1200, 1073741824),
                android.view.View.MeasureSpec.makeMeasureSpec(800, 1073741824));
        grid.layout(0, 0, 1200, 800);
        android.view.View card = grid.findViewHolderForAdapterPosition(2).itemView;
        assertTrue("API 19 cards must be explicitly keyboard-focusable", card.isFocusable());
        assertTrue(card.requestFocus());
        Bundle bookmark = PageFocusState.capture(controller.get().findViewById(R.id.content));
        assertEquals(R.id.home_grid, bookmark.getInt("list"));
        assertEquals(2, bookmark.getInt("position"));
        PosterGridAdapter adapter = homePosters(grid);
        List<PosterEntry> entries = new ArrayList<>(adapter.entries());
        PosterEntry selected = entries.get(1);
        entries.set(1, new PosterEntry(selected.key, "更新的主源元数据", "", "", selected.payload));
        adapter.updateEntries(entries);
        grid.layout(0, 0, 1200, 800);
        assertEquals(bookmark.getLong("item"), adapter.getItemId(1));
        Collections.reverse(entries); adapter.setEntries(entries);
        grid.measure(android.view.View.MeasureSpec.makeMeasureSpec(1200, 1073741824),
                android.view.View.MeasureSpec.makeMeasureSpec(800, 1073741824));
        grid.layout(0, 0, 1200, 800);
        assertTrue(PageFocusState.restore(controller.get().findViewById(R.id.content), bookmark));
        await(() -> grid.findFocus() != null && grid.findContainingItemView(grid.findFocus()) != null
                && grid.getChildAdapterPosition(grid.findContainingItemView(grid.findFocus())) == 1);
    }
    @Test @Config(sdk = {16, 28}, qualifiers = "w500dp-h360dp-land")
    public void liveShortcutsAndButtonsOpenTheMatchingActivities() {
        MainActivity activity = controller.get();
        activity.getSupportFragmentManager().executePendingTransactions();
        View tv = activity.findViewById(R.id.nav_live_tv);
        View live = activity.findViewById(R.id.nav_platform_live);
        assertTrue(tv.isShown() && tv.isFocusable());
        assertTrue(live.isShown() && live.isFocusable());
        assertEquals(R.id.nav_platform_live, tv.getNextFocusRightId());
        assertEquals(R.id.nav_live_tv, live.getNextFocusLeftId());

        org.robolectric.shadows.ShadowActivity shadow = Shadows.shadowOf(activity);
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_4));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_4));
        assertEquals("com.tvbox.android44.feature.live.LiveTvActivity",
                shadow.getNextStartedActivity().getComponent().getClassName());
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_5));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_NUMPAD_5));
        assertEquals("com.tvbox.android44.feature.platformlive.PlatformLiveActivity",
                shadow.getNextStartedActivity().getComponent().getClassName());
        assertTrue(live.performClick());
        assertEquals("com.tvbox.android44.feature.platformlive.PlatformLiveActivity",
                shadow.getNextStartedActivity().getComponent().getClassName());
        assertTrue(tv.performClick());
        assertEquals("com.tvbox.android44.feature.live.LiveTvActivity",
                shadow.getNextStartedActivity().getComponent().getClassName());
        assertFalse(activity.getSupportFragmentManager().findFragmentByTag("HOME").isHidden());
    }

    @Test public void activityRecreationRestoresSelectedSourceCategory() throws Exception {
        clickHomeTab("1");
        Bundle saved = new Bundle(); controller.saveInstanceState(saved).pause().stop().destroy();
        controller = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible();
        RecyclerView restored = homeHeader().findViewById(R.id.home_tabs);
        await(() -> ((ChipAdapter) restored.getAdapter()).indexOf("1") >= 0);
        ChipAdapter chips = (ChipAdapter) restored.getAdapter();
        assertTrue(chips.chips().get(chips.indexOf("1")).selected);
        assertFalse(chips.chips().get(chips.indexOf("all")).selected);
    }

    @Test public void fontSettingAppliesToMainPageAfterRecreation() {
        TvBoxApp.get().settings().setFontScale(SettingsRepository.FONT_LARGE);
        Bundle saved = new Bundle(); controller.saveInstanceState(saved).pause().stop().destroy();
        controller = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible();
        assertEquals(com.tvbox.android44.common.FontScale.SCALE_LARGE,
                controller.get().getResources().getConfiguration().fontScale, 0.001f);
    }

    @Test @Config(sdk = {16, 19, 28}, qualifiers = "w960dp-h540dp-land")
    public void fontSizeButtonsAdjustScaleAndPersistNormalDefault() throws Exception {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        SettingsRepository settings = TvBoxApp.get().settings();
        assertEquals(16, settings.fontSizeSp());

        View minus = activity.findViewById(R.id.settings_font_minus);
        View plus = activity.findViewById(R.id.settings_font_plus);
        assertNotNull(minus);
        assertNotNull(plus);
        assertTrue(minus.isFocusable());
        assertTrue(plus.isFocusable());
        assertTrue(minus.requestFocus());
        plus.performClick();
        assertEquals(17, settings.fontSizeSp());
        assertTrue(activity.findViewById(R.id.settings_font).getContentDescription().toString().contains("17sp"));
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land")
    public void fontSizeStepperLimitsKeepRemoteFocusReachable() {
        SettingsRepository settings = TvBoxApp.get().settings();
        settings.setFontSizeSp(SettingsRepository.FONT_SIZE_MIN_SP);
        rebuildActivity();
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();

        View minus = activity.findViewById(R.id.settings_font_minus);
        View plus = activity.findViewById(R.id.settings_font_plus);
        assertFalse(minus.isEnabled());
        assertTrue(plus.isEnabled());
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_font_plus);
        direction(KeyEvent.KEYCODE_DPAD_LEFT, R.id.settings_category_appearance);

        settings.setFontSizeSp(SettingsRepository.FONT_SIZE_MAX_SP);
        rebuildActivity();
        activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(activity.findViewById(R.id.settings_font_minus).isEnabled());
        assertFalse(activity.findViewById(R.id.settings_font_plus).isEnabled());
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_font_minus);
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_font_minus);
        direction(KeyEvent.KEYCODE_DPAD_LEFT, R.id.settings_category_appearance);
    }

    private void rebuildActivity() {
        Bundle saved = new Bundle();
        controller.saveInstanceState(saved).pause().stop().destroy();
        controller = Robolectric.buildActivity(MainActivity.class)
                .create(saved).start().resume().postResume().visible();
    }

    @Test @Config(sdk = {16, 19, 23, 28})
    public void settingsOnlyKeepsQrConfigurationAndManagementEntries() {
        controller.get().selectTab(MainActivity.Tab.SETTINGS, true);
        controller.get().getSupportFragmentManager().executePendingTransactions();
        android.view.View settings = controller.get().getSupportFragmentManager()
                .findFragmentByTag("SETTINGS").getView();
        assertNotNull(settings);
        for (String removed : new String[]{"settings_api_add", "settings_ai_model", "settings_theme"}) {
            int id = controller.get().getResources().getIdentifier(removed, "id", controller.get().getPackageName());
            assertTrue(id == 0 || settings.findViewById(id) == null);
        }
        assertTrue(settings.findViewById(R.id.settings_api_manage).isFocusable());
        assertTrue(settings.findViewById(R.id.settings_default_apis).isFocusable());
        assertTrue(settings.findViewById(R.id.settings_api_qr).isFocusable());
        assertTrue(settings.findViewById(R.id.settings_ai_qr).isFocusable());
        assertTrue(settings.findViewById(R.id.settings_ai_key).isFocusable());
    }

    @Test @Config(sdk = {16, 28})
    public void settingsSaveSeparateVodWaitsAndExplicitAdOptIn() {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        SettingsRepository preferences = TvBoxApp.get().settings();
        assertEquals(10, preferences.vodStartupWaitSeconds());
        assertEquals(15, preferences.vodBufferWaitSeconds());
        assertFalse(preferences.vodAdSkip());

        activity.findViewById(R.id.settings_vod_wait).performClick();
        androidx.appcompat.app.AlertDialog dialog = (androidx.appcompat.app.AlertDialog)
                org.robolectric.shadows.ShadowDialog.getLatestDialog();
        android.widget.EditText startup = dialog.findViewById(R.id.vod_startup_seconds);
        android.widget.EditText buffer = dialog.findViewById(R.id.vod_buffer_seconds);
        startup.setText("20");
        buffer.setText("3");
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick();
        assertTrue(dialog.isShowing());
        assertEquals(10, preferences.vodStartupWaitSeconds());
        buffer.setText("24");
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).performClick();
        assertFalse(dialog.isShowing());
        assertEquals(20, preferences.vodStartupWaitSeconds());
        assertEquals(24, preferences.vodBufferWaitSeconds());
        activity.findViewById(R.id.settings_vod_ad_skip).performClick();
        assertTrue(preferences.vodAdSkip());
    }

    @Test @Config(sdk = {16, 19, 23, 28}, qualifiers = "w500dp-h360dp-land")
    public void settingsRemoteFocusFollowsVisibleRowsAndDoesNotJumpByGeometry() {
        controller.get().selectTab(MainActivity.Tab.SETTINGS, true);
        controller.get().getSupportFragmentManager().executePendingTransactions();
        android.view.View settings = controller.get().getSupportFragmentManager()
                .findFragmentByTag("SETTINGS").getView();
        assertNotNull(settings);

        assertTrue(settings.findViewById(R.id.settings_font_minus).requestFocus());
        direction(KeyEvent.KEYCODE_DPAD_UP, R.id.settings_back_home);
        direction(KeyEvent.KEYCODE_DPAD_UP, R.id.nav_settings);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_back_home);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_font_minus);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_shortcut_hints);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_auto_line);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_intro_skip);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_outro_skip);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_vod_wait);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_vod_ad_skip);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_decoder_mode);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_playback_clock);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_playback_progress);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_cache_manager);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_stats);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_stats_clear);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_api);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_default_apis);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_api_manage);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_api_qr);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_douban_hot);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_ai_provider);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_ai_key);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_ai_qr);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_check_toggle);
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_check_toggle);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_update_action);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_update_action);
        assertTrue(settings.findViewById(R.id.settings_update_action).getContentDescription()
                .toString().endsWith("v" + com.tvbox.android44.BuildConfig.VERSION_NAME));
        assertFalse(settings.findViewById(R.id.settings_update_action).getContentDescription()
                .toString().contains("内部版本"));
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land")
    public void wideSettingsChangesCategoryAndFocusesOnlyItsRows() {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(activity.findViewById(R.id.settings_category_appearance).requestFocus());
        assertTrue(activity.findViewById(R.id.settings_font).isShown());
        assertFalse(activity.findViewById(R.id.settings_api).isShown());
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_category_playback);
        assertTrue(activity.findViewById(R.id.settings_outro_skip).isShown());
        assertFalse(activity.findViewById(R.id.settings_font).isShown());
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_category_video);
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_api);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_default_apis);
        direction(KeyEvent.KEYCODE_DPAD_LEFT, R.id.settings_category_video);
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_default_apis);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_api_manage);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_api_qr);
        direction(KeyEvent.KEYCODE_DPAD_LEFT, R.id.settings_category_video);
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.settings_category_ai);
        assertFalse(activity.findViewById(R.id.settings_api_qr).isShown());
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.settings_ai_provider);
    }

    private void direction(int code, int target) {
        View focused = controller.get().getWindow().getDecorView().findFocus();
        assertTrue("D-pad " + code + " from " + focused + " to " + controller.get().findViewById(target),
                controller.get().dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code)));
        controller.get().dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
        assertTrue(controller.get().findViewById(target).hasFocus());
    }

    @Test @Config(sdk = {16, 28})
    public void titleSuggestionsDebounceAndDpadSelectionSearchesImmediately() throws Exception {
        List<String> suggestionQueries = Collections.synchronizedList(new ArrayList<>());
        List<String> searches = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/suggest/".equals(request.getRequestUrl().encodedPath())) {
                    suggestionQueries.add(request.getRequestUrl().queryParameter("key"));
                    return suggestionResponse("阿甘正传", "阿甘正传（普通话）");
                }
                String query = request.getRequestUrl().queryParameter("wd");
                if (query != null) searches.add(query);
                return homeMovies();
            }
        });
        MainActivity activity = showSearchPage();
        EditText input = activity.findViewById(R.id.search_input);
        View section = activity.findViewById(R.id.search_title_suggestions);
        android.widget.LinearLayout items = activity.findViewById(R.id.search_title_suggestion_items);
        input.setText("A");
        idleSearchTime(299);
        assertTrue(suggestionQueries.isEmpty());
        input.setText("AGZZ");
        assertEquals(View.GONE, section.getVisibility());
        idleSearchTime(300);
        await(() -> section.getVisibility() == View.VISIBLE);
        assertEquals(Collections.singletonList("AGZZ"), suggestionQueries);
        assertEquals(2, items.getChildCount());
        assertTrue(input.requestFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(items.getChildAt(0).hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(items.getChildAt(1).hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_UP);
        assertTrue(input.hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("阿甘正传", input.getText().toString());
        assertEquals(View.GONE, section.getVisibility());
        await(() -> !searches.isEmpty());
        idleSearchTime(400);
        assertEquals(Collections.singletonList("AGZZ"), suggestionQueries);
        assertEquals(Collections.singletonList("阿甘正传"), searches);
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w1066dp-h576dp-land-finger")
    public void wideTouchscreenSearchShowsSplitKeyboardAndStillSupportsIme() {
        MainActivity activity = showSearchPage();
        assertNotNull(activity.findViewById(R.id.search_tv_keyboard));
        assertEquals(View.GONE, activity.findViewById(R.id.nav_search).getVisibility());
        EditText input = activity.findViewById(R.id.search_input);
        assertNotNull(input.onCreateInputConnection(new android.view.inputmethod.EditorInfo()));
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w799dp-h360dp-land-finger")
    public void narrowLandscapeTouchscreenKeepsOriginalSearchAndIme() {
        MainActivity activity = showSearchPage();
        assertNull(activity.findViewById(R.id.search_tv_keyboard));
        assertEquals(View.VISIBLE, activity.findViewById(R.id.nav_search).getVisibility());
        EditText input = activity.findViewById(R.id.search_input);
        assertNotNull(input.onCreateInputConnection(new android.view.inputmethod.EditorInfo()));
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w640dp-h360dp-land-television-notouch")
    public void tvSearchKeyboardEditsAtCaretAndSelectsVerticalSuggestions() throws Exception {
        List<String> searches = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/suggest/".equals(request.getRequestUrl().encodedPath())) {
                    return suggestionResponse("阿甘正传", "阿甘正传（普通话）");
                }
                String query = request.getRequestUrl().queryParameter("wd");
                if (query != null) searches.add(query);
                return homeMovies();
            }
        });
        MainActivity activity = showSearchPage();
        View root = activity.getSupportFragmentManager().findFragmentByTag("SEARCH").requireView();
        android.widget.LinearLayout keyboard = root.findViewById(R.id.search_tv_keyboard);
        assertNotNull(keyboard);
        assertEquals(View.GONE, activity.findViewById(R.id.nav_search).getVisibility());
        StringBuilder keys = new StringBuilder();
        for (int row = 0; row < keyboard.getChildCount(); row++) {
            android.widget.LinearLayout line = (android.widget.LinearLayout) keyboard.getChildAt(row);
            assertEquals(new int[]{9, 9, 8, 10}[row], line.getChildCount());
            for (int col = 0; col < line.getChildCount(); col++) {
                keys.append(((android.widget.TextView) line.getChildAt(col)).getText());
            }
        }
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789", keys.toString());
        android.view.ViewGroup actions = (android.view.ViewGroup) root.findViewById(R.id.search_phone).getParent();
        assertEquals(5, actions.getChildCount());
        assertEquals(R.id.search_phone, actions.getChildAt(0).getId());
        assertEquals(R.id.search_cursor_left, actions.getChildAt(1).getId());
        assertEquals(R.id.search_cursor_right, actions.getChildAt(2).getId());
        assertEquals(R.id.search_delete_character, actions.getChildAt(3).getId());
        assertEquals(R.id.search_button, actions.getChildAt(4).getId());
        for (int i = 0; i < actions.getChildCount(); i++) {
            assertEquals(1f, ((android.widget.LinearLayout.LayoutParams) actions.getChildAt(i).getLayoutParams()).weight, 0f);
        }

        EditText input = root.findViewById(R.id.search_input);
        assertNull(input.onCreateInputConnection(new android.view.inputmethod.EditorInfo()));
        input.setText("AZ");
        input.setSelection(input.length());
        assertTrue(input.requestFocus());
        direction(KeyEvent.KEYCODE_DPAD_DOWN, R.id.search_phone);
        direction(KeyEvent.KEYCODE_DPAD_RIGHT, R.id.search_cursor_left);
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(1, input.getSelectionStart());
        View firstRow = keyboard.getChildAt(0);
        View insertC = ((android.view.ViewGroup) firstRow).getChildAt(2);
        searchKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(insertC.hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("ACZ", input.getText().toString());
        assertEquals(2, input.getSelectionStart());
        assertTrue(root.findViewById(R.id.search_delete_character).requestFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals("AZ", input.getText().toString());
        direction(KeyEvent.KEYCODE_DPAD_LEFT, R.id.search_cursor_right);
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        assertEquals(2, input.getSelectionStart());

        input.setText("A\uD83D\uDE42Z");
        input.setSelection(3);
        assertTrue(root.findViewById(R.id.search_delete_character).performClick());
        assertEquals("AZ", input.getText().toString());
        assertEquals(1, input.getSelectionStart());
        idleSearchTime(300);
        View section = root.findViewById(R.id.search_title_suggestions);
        await(() -> section.getVisibility() == View.VISIBLE);
        android.widget.TextView heading = (android.widget.TextView) ((android.view.ViewGroup) section).getChildAt(0);
        assertEquals("片名联想", heading.getText().toString());
        android.widget.LinearLayout suggestions = root.findViewById(R.id.search_title_suggestion_items);
        assertTrue(root.findViewById(R.id.search_button).requestFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(suggestions.getChildAt(0).hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_DOWN);
        assertTrue(suggestions.getChildAt(1).hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_LEFT);
        assertTrue(root.findViewById(R.id.search_button).hasFocus());
        searchKey(activity, KeyEvent.KEYCODE_DPAD_RIGHT);
        searchKey(activity, KeyEvent.KEYCODE_DPAD_CENTER);
        await(() -> searches.size() == 1);
        assertEquals(Collections.singletonList("阿甘正传"), searches);
        assertEquals(View.GONE, section.getVisibility());
        assertEquals(View.VISIBLE, keyboard.getVisibility());
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertEquals(View.VISIBLE, activity.findViewById(R.id.nav_search).getVisibility());
    }

    @Test @Config(sdk = {16, 28}, qualifiers = "w960dp-h540dp-land-television")
    public void searchShortcutsShareTheHeaderAndKeepTitleState() {
        MainActivity activity = showSearchPage();
        View header = activity.findViewById(R.id.search_workspace_header);
        EditText input = activity.findViewById(R.id.search_input);
        input.setText("XJ");
        assertTrue(input.requestFocus());
        direction(KeyEvent.KEYCODE_DPAD_UP, R.id.search_tab_title);
        assertTrue(activity.findViewById(R.id.search_tab_title).isSelected());
        assertTrue(input.requestFocus());
        searchKey(activity, KeyEvent.KEYCODE_3);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(header.isShown());
        assertTrue(activity.findViewById(R.id.search_tab_ai).isSelected());
        assertTrue(activity.findViewById(R.id.recommend_input).isShown()
                || activity.findViewById(R.id.recommend_setup).isShown());
        searchKey(activity, KeyEvent.KEYCODE_2);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertSame(header, activity.findViewById(R.id.search_workspace_header));
        assertTrue(activity.findViewById(R.id.search_tab_title).isSelected());
        assertEquals("XJ", input.getText().toString());
    }

    @Test @Config(sdk = {16, 28})
    public void titleSuggestionsDiscardLateResponsesOnSameWordAndWhenLeavingSearch() throws Exception {
        java.util.concurrent.CountDownLatch oldStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseOld = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch oldReleased = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch leaveStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseLeave = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                if (!"/suggest/".equals(request.getRequestUrl().encodedPath())) return homeMovies();
                if ("leave".equals(request.getRequestUrl().queryParameter("key"))) {
                    leaveStarted.countDown();
                    releaseLeave.await(4, TimeUnit.SECONDS);
                    return suggestionResponse("离开后结果");
                }
                if (count.incrementAndGet() == 1) {
                    oldStarted.countDown();
                    releaseOld.await(4, TimeUnit.SECONDS);
                    oldReleased.countDown();
                    return suggestionResponse("过期候选");
                }
                return suggestionResponse("最新候选");
            }
        });
        try {
            MainActivity activity = showSearchPage();
            EditText input = activity.findViewById(R.id.search_input);
            View section = activity.findViewById(R.id.search_title_suggestions);
            android.widget.LinearLayout items = activity.findViewById(R.id.search_title_suggestion_items);
            input.setText("A");
            idleSearchTime(300);
            assertTrue(oldStarted.await(2, TimeUnit.SECONDS));
            input.setText("AGZZ");
            input.setText("A");
            idleSearchTime(300);
            await(() -> items.getChildCount() == 1);
            releaseOld.countDown();
            assertTrue(oldReleased.await(2, TimeUnit.SECONDS));
            idleSearchTime(400);
            assertEquals("最新候选", ((android.widget.TextView) items.getChildAt(0)).getText());
            input.setText("leave");
            idleSearchTime(300);
            assertTrue(leaveStarted.await(2, TimeUnit.SECONDS));
            activity.selectTab(MainActivity.Tab.HOME, true);
            activity.getSupportFragmentManager().executePendingTransactions();
            releaseLeave.countDown();
            showSearchPage();
            idleSearchTime(400);
            assertEquals(View.GONE, section.getVisibility());
            assertEquals("leave", input.getText().toString());
            input.setText("pending");
            controller.pause().stop();
            idleSearchTime(400);
            assertEquals(2, count.get());
            assertEquals(View.GONE, section.getVisibility());
            controller.restart().start().resume().visible();
        } finally {
            releaseOld.countDown();
            releaseLeave.countDown();
        }
    }

    @Test public void titleSuggestionsIgnoreOldOffSettingButNeverLookUpPresetQueries() throws Exception {
        java.util.concurrent.atomic.AtomicInteger suggestions = new java.util.concurrent.atomic.AtomicInteger();
        List<String> searches = Collections.synchronizedList(new ArrayList<>());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if ("/suggest/".equals(request.getRequestUrl().encodedPath())) {
                    suggestions.incrementAndGet();
                    return suggestionResponse("阿甘正传");
                }
                String query = request.getRequestUrl().queryParameter("wd");
                if (query != null) searches.add(query);
                return homeMovies();
            }
        });
        MainActivity activity = showSearchPage();
        SearchFragment search = (SearchFragment) activity.getSupportFragmentManager().findFragmentByTag("SEARCH");
        search.presetQuery("推荐片名");
        await(() -> searches.contains("推荐片名"));
        idleSearchTime(400);
        assertEquals(0, suggestions.get());

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        assertEquals(0, activity.getResources().getIdentifier(
                "settings_title_suggestions", "id", activity.getPackageName()));
        activity.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("title_suggestions", false).apply();
        showSearchPage();
        EditText input = activity.findViewById(R.id.search_input);
        input.setText("AGZZ");
        idleSearchTime(300);
        View section = activity.findViewById(R.id.search_title_suggestions);
        await(() -> section.getVisibility() == View.VISIBLE);
        assertEquals(1, suggestions.get());
        activity.findViewById(R.id.search_button).performClick();
        await(() -> searches.contains("AGZZ"));
        assertEquals(1, suggestions.get());
        assertEquals(View.GONE, section.getVisibility());
    }

    private MainActivity showSearchPage() {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        return activity;
    }

    private static MockResponse suggestionResponse(String... titles) {
        com.google.gson.JsonArray data = new com.google.gson.JsonArray();
        for (String title : titles) {
            com.google.gson.JsonObject entry = new com.google.gson.JsonObject();
            entry.addProperty("name", title);
            data.add(entry);
        }
        return new MockResponse().setBody("{\"code\":\"A00000\",\"data\":" + data + "}");
    }

    private static void idleSearchTime(long millis) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis));
    }

    private static void searchKey(MainActivity activity, int code) {
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Test @Config(sdk = {16, 28})
    public void customOnlyHomeBackupSearchAndBenchmarkNeverQueryDefaultSource() throws Exception {
        controller.pause().stop().destroy();
        LocalApplication app = (LocalApplication) TvBoxApp.get();
        ApiLine defaultLine = new ApiLine("liangzi", "Default", server.url("/default/").toString(), true);
        org.robolectric.util.ReflectionHelpers.setField(app.sourceCatalog(), "defaults",
                Collections.singletonList(defaultLine));
        SettingsRepository settings = new SettingsRepository(app, app.sourceCatalog());
        ApiLine first = settings.addCustomApi("First", server.url("/first/").toString());
        ApiLine second = settings.addCustomApi("Second", server.url("/second/").toString());
        settings.setUseDefaultApis(false);
        app.configure(settings);
        java.util.concurrent.atomic.AtomicInteger defaultRequests = new java.util.concurrent.atomic.AtomicInteger();
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if ("/default/".equals(path)) defaultRequests.incrementAndGet();
                if ("/first/".equals(path) && request.getRequestUrl().queryParameter("wd") == null) {
                    return new MockResponse().setResponseCode(503);
                }
                return homeMovies();
            }
        });
        controller = Robolectric.buildActivity(MainActivity.class).create().start().resume().postResume().visible();
        MainActivity activity = controller.get();
        HomeFragment home = (HomeFragment) activity.getSupportFragmentManager().findFragmentByTag("HOME");
        await(() -> {
            Bundle state = new Bundle();
            home.onSaveInstanceState(state);
            return second.id.equals(state.getString("api"));
        });
        assertEquals(first.id, settings.currentApi().id);

        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        EditText input = activity.findViewById(R.id.search_input);
        input.setText("测试影片");
        activity.findViewById(R.id.search_button).performClick();
        RecyclerView results = activity.findViewById(R.id.search_grid);
        await(() -> results.getAdapter().getItemCount() == 1);
        android.widget.TextView status = activity.findViewById(R.id.search_status);
        await(() -> status.getText().toString().contains("2/2"));

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        activity.findViewById(R.id.settings_api).performClick();
        android.app.Dialog picker = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        android.widget.ListView list = picker.findViewById(R.id.source_picker_list);
        assertEquals(2, list.getAdapter().getCount());
        picker.findViewById(R.id.source_picker_scan).performClick();
        await(() -> picker.findViewById(R.id.source_picker_progress).getVisibility() == View.GONE);
        assertEquals(second.id, ((ApiLine) list.getAdapter().getItem(0)).id);
        picker.findViewById(R.id.source_picker_back).performClick();
        assertEquals(0, defaultRequests.get());

        settings.removeCustomApi(first.id);
        assertEquals(second.id, settings.currentApi().id);
        settings.removeCustomApi(second.id);
        activity.onVodSourcesChanged();
        assertNull(settings.currentApi());
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        android.widget.TextView homeMessage = home.requireView().findViewById(R.id.state_message);
        assertEquals(activity.getString(R.string.source_none_enabled_hint), homeMessage.getText());
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        View searchView = activity.getSupportFragmentManager().findFragmentByTag("SEARCH").requireView();
        android.widget.TextView searchMessage = searchView.findViewById(R.id.state_message);
        assertEquals(activity.getString(R.string.source_none_enabled_hint), searchMessage.getText());
        assertEquals(0, results.getAdapter().getItemCount());
        assertEquals(0, defaultRequests.get());

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        View toggle = activity.findViewById(R.id.settings_default_apis);
        assertTrue(toggle.performClick());
        assertTrue(settings.useDefaultApis());
        assertEquals(defaultLine.id, settings.currentApi().id);
        activity.selectTab(MainActivity.Tab.HOME, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        await(() -> defaultRequests.get() > 0);
    }

    @Test @Config(sdk = {16, 28})
    public void firstBenchmarkRecommendsFastestAndSettingsRescanOnlySavesOnConfirmation() throws Exception {
        restartWithSources(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if ("list".equals(request.getRequestUrl().queryParameter("ac"))) {
                    return new MockResponse().setBody("{\"class\":[{\"type_id\":7,\"type_name\":\"Films\"}]}");
                }
                if ("/empty/".equals(path)) return new MockResponse().setBody("{\"list\":[]}");
                MockResponse result = homeMovies();
                return "/slow/".equals(path) ? result.setBodyDelay(420, TimeUnit.MILLISECONDS) : result;
            }
        }, "slow", "empty", "fast");
        MainActivity activity = controller.get();
        SettingsRepository settings = TvBoxApp.get().settings();
        settings.setCurrentApi("slow");
        org.robolectric.util.ReflectionHelpers.setField(activity, "catalogCheckedForOnboarding", true);
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity, "maybeOfferHomeSourcePicker");
        android.app.Dialog first = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotNull(first);
        android.widget.ListView list = first.findViewById(R.id.source_picker_list);
        View progress = first.findViewById(R.id.source_picker_progress);
        assertEquals(View.VISIBLE, progress.getVisibility());
        await(() -> progress.getVisibility() == View.GONE);
        assertTrue(list.hasFocus());
        assertEquals("fast", ((ApiLine) list.getAdapter().getItem(0)).id);
        assertEquals("empty", ((ApiLine) list.getAdapter().getItem(2)).id);
        assertTrue(settings.isPreferredApi("slow"));
        first.findViewById(R.id.source_picker_back).performClick();
        await(settings::isHomeSourcePromptHandled);
        assertTrue(settings.isPreferredApi("slow"));
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity, "maybeOfferHomeSourcePicker");
        assertFalse(first.isShowing());
        assertSame(first, org.robolectric.shadows.ShadowDialog.getLatestDialog());

        activity.selectTab(MainActivity.Tab.SETTINGS, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        View source = activity.findViewById(R.id.settings_api);
        source.performClick();
        android.app.Dialog picker = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertNotSame(first, picker);
        View secondProgress = picker.findViewById(R.id.source_picker_progress);
        assertEquals(View.GONE, secondProgress.getVisibility());
        picker.findViewById(R.id.source_picker_scan).performClick();
        assertEquals(View.VISIBLE, secondProgress.getVisibility());
        await(() -> secondProgress.getVisibility() == View.GONE);
        android.widget.ListView ranked = picker.findViewById(R.id.source_picker_list);
        assertEquals("fast", ((ApiLine) ranked.getAdapter().getItem(0)).id);
        assertTrue(settings.isPreferredApi("slow"));
        View fastestRow = ranked.getAdapter().getView(0, null, ranked);
        ranked.performItemClick(fastestRow, 0, ranked.getAdapter().getItemId(0));
        await(() -> settings.isPreferredApi("fast"));
        assertTrue(source.hasFocus());
    }

    @Test public void focusedSearchEditorReceivesDigitsAndShortcutsDoNotRepeat() {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        EditText input = activity.findViewById(R.id.search_input);
        assertTrue(input.requestFocus());
        KeyEvent[] typing = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                .getEvents("2012".toCharArray());
        assertNotNull(typing);
        for (KeyEvent event : typing) {
            activity.dispatchKeyEvent(event);
        }
        activity.getSupportFragmentManager().executePendingTransactions();
        assertFalse(activity.getSupportFragmentManager().findFragmentByTag("SEARCH").isHidden());
        assertNull(activity.getSupportFragmentManager().findFragmentByTag("HISTORY"));
        assertTrue(input.hasFocus());
        assertTrue(activity.findViewById(R.id.search_button).requestFocus());
        assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_6)));
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(activity.findViewById(R.id.settings_api).requestFocus());
        assertTrue(activity.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_6, 1)));
        assertTrue(activity.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_6)));
        activity.getSupportFragmentManager().executePendingTransactions();
        assertTrue(activity.findViewById(R.id.settings_api).hasFocus());
    }

    @Test public void searchOpenedFromRecommendationReturnsToItsCard() throws Exception {
        MainActivity activity = controller.get();
        activity.selectTab(MainActivity.Tab.RECOMMEND, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        RecyclerView list = activity.findViewById(R.id.recommend_list);
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(list.getAdapter(), "setItems",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(List.class,
                        Collections.singletonList(new AiRecommendItem("Title", "Title", "Reason"))));
        ((com.tvbox.android44.common.StateLayout) activity.findViewById(R.id.recommend_state)).showContent();
        list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY));
        list.layout(0, 0, 1000, 500);
        View card = list.findViewHolderForAdapterPosition(0).itemView;
        assertTrue(card.requestFocus());
        card.performClick();
        assertEquals("Title", ((EditText) activity.findViewById(R.id.search_input)).getText().toString());
        activity.onBackPressed();
        activity.getSupportFragmentManager().executePendingTransactions();
        await(() -> card.hasFocus());
        activity.selectTab(MainActivity.Tab.SEARCH, true);
        activity.getSupportFragmentManager().executePendingTransactions();
        activity.onBackPressed();
        activity.getSupportFragmentManager().executePendingTransactions();
        assertFalse(activity.getSupportFragmentManager().findFragmentByTag("HOME").isHidden());
    }
}
