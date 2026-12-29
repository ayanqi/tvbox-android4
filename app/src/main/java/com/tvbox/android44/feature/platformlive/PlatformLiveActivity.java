package com.tvbox.android44.feature.platformlive;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.ui.ChipAdapter;
import com.tvbox.android44.common.ui.GridSpacingDecoration;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.data.local.PlatformLiveFavorites;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.data.remote.DeviceLiveResolver;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.domain.model.PlatformLive;
import com.tvbox.android44.feature.live.LivePageHeader;
import com.tvbox.android44.feature.player.OkHttpDataSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 平台和分类固定在房间列表上方，播放层独立维护返回焦点。 */
public class PlatformLiveActivity extends BaseActivity implements Player.Listener {
    private StateLayout state;
    private TextView title;
    private TextView status;
    private RecyclerView list;
    private RecyclerView sitesList;
    private RecyclerView groupsList;
    private RecyclerView categoriesList;
    private ChipAdapter siteAdapter;
    private ChipAdapter groupAdapter;
    private ChipAdapter categoryAdapter;
    private PlatformAdapters.RoomAdapter roomAdapter;
    private final Map<String, PlatformLive.Room> loadedRooms = new LinkedHashMap<>();
    private CancelScope roomRequest;
    private CancelScope playResolve;
    private boolean resumeResolve;
    private PlatformLiveFavorites favorites;
    private TextView roomSearch;
    private TextView favoritesButton;
    private String roomQuery = "";
    private boolean showingFavorites;

    private View browser;
    private View playerOverlay;
    private Bundle roomFocus;
    private int playRequest;
    private com.google.android.exoplayer2.ui.PlayerView playerView;
    private ProgressBar playerBuffering;
    private TextView playerHint;
    private TextView playerError;
    private TextView playerToggle;
    private View playerLine;
    private View playerRetry;
    private View playerControls;
    private boolean started;
    private boolean pausedByUser;
    private boolean openingControls;

    private int browseRequest;
    private List<PlatformLive.Site> sites = java.util.Collections.emptyList();
    private List<PlatformLive.Category> groups = java.util.Collections.emptyList();
    private List<PlatformLive.Category> categories = java.util.Collections.emptyList();
    private PlatformLive.Site currentSite;
    private PlatformLive.Category currentGroup;
    private PlatformLive.Category currentCategory;
    private PlatformLive.Room currentRoom;

    private int roomsPage;
    private boolean roomsHasMore;
    private boolean loadingRooms;
    private boolean roomPageFailed;

    // 播放状态
    private SimpleExoPlayer player;
    private PlatformLive.Stream stream;
    private int candidateIndex = -1;
    private int refreshCount = 0;
    private okhttp3.OkHttpClient mediaClient;
    private final Runnable bufferingTimeout = () -> {
        if (started && !pausedByUser && player != null && player.getPlaybackState() == Player.STATE_BUFFERING) {
            tryNextCandidate();
        }
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hideHint = new Runnable() {
        @Override
        public void run() {
            playerHint.setVisibility(View.GONE);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_platform_live);
        browser = findViewById(R.id.platform_browse);
        state = findViewById(R.id.platform_state);
        title = findViewById(R.id.platform_title);
        status = findViewById(R.id.platform_status);
        list = findViewById(R.id.platform_list);
        list.addItemDecoration(new GridSpacingDecoration(Math.round(10 * getResources().getDisplayMetrics().density)));
        status.setOnClickListener(view -> {
            if (!loadingRooms && roomsHasMore) loadRooms(false);
        });
        LivePageHeader.bind(this, R.string.platform_live_title, R.string.settings_back_home, R.string.platform_device_direct,
                this::finish, null);
        findViewById(R.id.live_browse_back).requestFocus();
        sitesList = findViewById(R.id.platform_sites);
        groupsList = findViewById(R.id.platform_groups);
        categoriesList = findViewById(R.id.platform_categories);
        siteAdapter = bindChips(sitesList, (chip, index) -> {
            if (currentSite == null || !chip.id.equals(currentSite.id)) selectSite(sites.get(index));
        });
        groupAdapter = bindChips(groupsList, (chip, index) -> {
            if (currentGroup == null || !chip.id.equals(currentGroup.id)) selectGroup(groups.get(index));
        });
        categoryAdapter = bindChips(categoriesList, (chip, index) -> {
            if (currentCategory == null || !chip.id.equals(currentCategory.id)) selectCategory(categories.get(index));
        });
        favorites = new PlatformLiveFavorites(this);
        roomSearch = findViewById(R.id.platform_room_search);
        favoritesButton = findViewById(R.id.platform_favorites);
        roomSearch.setOnClickListener(view -> openRoomSearch());
        favoritesButton.setOnClickListener(view -> toggleFavorites());
        roomAdapter = new PlatformAdapters.RoomAdapter(this::enterPlayer, favorites, room -> {
            if (favorites.toggle(room) && showingFavorites) {
                renderFavorites();
                favoritesButton.requestFocus();
            }
        });
        int width = getResources().getConfiguration().screenWidthDp;
        list.setLayoutManager(new GridLayoutManager(this, width >= 800 ? 4 : width >= 580 ? 3 : 2));
        list.setAdapter(roomAdapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy <= 0 || loadingRooms || !roomsHasMore || !list.isShown() || roomPageFailed) return;
                GridLayoutManager layout = (GridLayoutManager) list.getLayoutManager();
                if (layout.findLastVisibleItemPosition() >= roomAdapter.getItemCount() - 4) loadRooms(false);
            }
        });

        playerOverlay = findViewById(R.id.platform_player);
        playerView = findViewById(R.id.platform_player_view);
        playerBuffering = findViewById(R.id.platform_player_buffering);
        playerHint = findViewById(R.id.platform_player_hint);
        playerError = findViewById(R.id.platform_player_error);
        playerToggle = findViewById(R.id.platform_player_toggle);
        playerLine = findViewById(R.id.platform_player_line);
        playerRetry = findViewById(R.id.platform_player_retry);
        playerControls = findViewById(R.id.platform_controls);
        playerView.setUseController(false);
        playerView.setFocusableInTouchMode(true);
        playerView.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        findViewById(R.id.platform_video_touch).setOnClickListener(view -> setPlayerControls(!playerControls.isShown()));
        TextView back = findViewById(R.id.platform_player_back);
        TvUi.leadingIcon(back, R.drawable.tv_ic_back);
        back.setOnClickListener(view -> exitPlayer());
        playerToggle.setOnClickListener(view -> {
            if (player == null) return;
            pausedByUser = player.getPlayWhenReady();
            player.setPlayWhenReady(!pausedByUser);
            scheduleBufferingTimeout();
            playerToggle.setText(pausedByUser ? R.string.play : R.string.pause);
        });
        playerLine.setOnClickListener(view -> {
            if (stream == null || stream.candidates.size() < 2) return;
            candidateIndex = (candidateIndex + 1) % stream.candidates.size();
            playCandidate();
        });
        playerRetry.setOnClickListener(view -> startRoomPlayback());

        loadSites();
    }

    private ChipAdapter bindChips(RecyclerView row, ChipAdapter.OnChipClick onClick) {
        ChipAdapter adapter = new ChipAdapter(onClick, false);
        row.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        row.setAdapter(adapter);
        return adapter;
    }

    private void loadSites() {
        showingFavorites = false;
        favoritesButton.setText(R.string.platform_favorites);
        final int request = beginCatalogLoad();
        sitesList.setVisibility(View.GONE);
        groupsList.setVisibility(View.GONE);
        categoriesList.setVisibility(View.GONE);
        currentSite = null;
        currentGroup = null;
        currentCategory = null;
        TvBoxApp.get().platformLive().sites(result -> {
            if (!isCurrent(request)) return;
            if (!result.isSuccess() || result.data() == null || result.data().isEmpty()) {
                state.showError(getString(R.string.platform_sites_error), this::loadSites);
                return;
            }
            sites = result.data();
            List<ChipAdapter.Chip> chips = new ArrayList<>();
            for (PlatformLive.Site site : sites) chips.add(new ChipAdapter.Chip(site.id, site.name, false));
            siteAdapter.setChips(chips);
            sitesList.setVisibility(View.VISIBLE);
            selectSite(sites.get(0));
        });
    }

    private void selectSite(PlatformLive.Site site) {
        currentSite = site;
        currentGroup = null;
        currentCategory = null;
        siteAdapter.setSelected(site.id);
        groupsList.setVisibility(View.GONE);
        categoriesList.setVisibility(View.GONE);
        final int request = beginCatalogLoad();
        roomRequest = TvBoxApp.get().platformLive().categories(site.id, null, result -> {
            if (!isCurrent(request)) return;
            roomRequest = null;
            if (!result.isSuccess() || result.data() == null) {
                showBrowseError(result, () -> selectSite(site));
                return;
            }
            groups = new ArrayList<>();
            for (PlatformLive.Category category : result.data()) {
                if (category.parentId == null || category.parentId.isEmpty()) groups.add(category);
            }
            if (groups.isEmpty()) {
                showCategories(result.data());
            } else {
                setCategoryChips(groupsList, groupAdapter, groups);
                selectGroup(groups.get(0));
            }
        });
    }

    private void selectGroup(PlatformLive.Category group) {
        currentGroup = group;
        currentCategory = null;
        groupAdapter.setSelected(group.id);
        categoriesList.setVisibility(View.GONE);
        final String site = currentSite.id;
        final int request = beginCatalogLoad();
        roomRequest = TvBoxApp.get().platformLive().categories(site, group.id, result -> {
            if (!isCurrent(request)) return;
            roomRequest = null;
            if (!result.isSuccess() || result.data() == null) {
                showBrowseError(result, () -> selectGroup(group));
                return;
            }
            if (result.data().isEmpty()) selectCategory(group);
            else showCategories(result.data());
        });
    }

    private void showCategories(List<PlatformLive.Category> items) {
        categories = items;
        if (categories.isEmpty()) {
            state.showEmpty(getString(R.string.platform_empty_rooms));
            return;
        }
        setCategoryChips(categoriesList, categoryAdapter, categories);
        selectCategory(categories.get(0));
    }

    private void setCategoryChips(RecyclerView row, ChipAdapter adapter, List<PlatformLive.Category> items) {
        List<ChipAdapter.Chip> chips = new ArrayList<>();
        for (PlatformLive.Category item : items) chips.add(new ChipAdapter.Chip(item.id, item.name, false));
        adapter.setChips(chips);
        row.scrollToPosition(0);
        row.setVisibility(View.VISIBLE);
    }

    private void selectCategory(PlatformLive.Category category) {
        currentCategory = category;
        roomQuery = "";
        categoryAdapter.setSelected(category.id);
        loadRooms(true);
    }

    private int beginCatalogLoad() {
        cancelRoomRequest();
        roomsPage = 0;
        roomsHasMore = false;
        loadingRooms = false;
        list.setVisibility(View.GONE);
        status.setVisibility(View.GONE);
        roomSearch.setVisibility(View.GONE);
        loadedRooms.clear();
        roomAdapter.clear();
        title.setText(R.string.live_catalog_heading);
        state.showLoading(null);
        return ++browseRequest;
    }

    private boolean isCurrent(int request) {
        return !isFinishing() && !isActivityDestroyed() && browseRequest == request;
    }

    private void cancelRoomRequest() {
        if (roomRequest != null) roomRequest.cancel();
        roomRequest = null;
    }

    private void loadRooms(boolean reset) {
        if (showingFavorites || currentSite == null || currentCategory == null) return;
        if (reset) {
            beginCatalogLoad();
            title.setText(currentCategory.name);
            roomSearch.setVisibility(View.VISIBLE);
            updateRoomSearchLabel();
            list.scrollToPosition(0);
        }
        loadingRooms = true;
        roomPageFailed = false;
        if (!reset) status.setText(R.string.loading);
        final int page = roomsPage + 1;
        final int request = ++browseRequest;
        roomRequest = TvBoxApp.get().platformLive().rooms(currentSite.id, currentCategory.id, page, result -> {
            if (!isCurrent(request)) return;
            roomRequest = null;
            loadingRooms = false;
            if (!result.isSuccess() || result.data() == null) {
                if (reset) {
                    showBrowseError(result, () -> loadRooms(true));
                } else {
                    roomPageFailed = true;
                    status.setText(R.string.platform_rooms_retry);
                    status.setVisibility(View.VISIBLE);
                }
                return;
            }
            PlatformLive.RoomsPage response = result.data();
            List<PlatformLive.Room> added = new ArrayList<>();
            for (PlatformLive.Room room : response.rooms) {
                if (!loadedRooms.containsKey(room.dedupeKey())) added.add(room);
                loadedRooms.put(room.dedupeKey(), room);
            }
            roomsPage = page;
            roomsHasMore = response.hasMore && !response.rooms.isEmpty();
            if (loadedRooms.isEmpty() && roomQuery.isEmpty()) {
                state.showError(getString(R.string.platform_empty_rooms), () -> loadRooms(true), false);
                return;
            }
            if (roomQuery.isEmpty()) roomAdapter.appendRooms(added);
            else roomAdapter.replaceRooms(matchingRooms(), false);
            renderRoomState();
        });
    }

    private void updateRoomSearchLabel() {
        roomSearch.setText(roomQuery.isEmpty() ? getString(R.string.platform_room_search)
                : getString(R.string.platform_room_search_active, roomQuery));
    }

    private void openRoomSearch() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.platform_room_search_hint);
        input.setText(roomQuery);
        input.setSelection(input.length());
        androidx.appcompat.app.AlertDialog dialog = new androidx.appcompat.app.AlertDialog.Builder(this, R.style.TvDialog)
                .setTitle(R.string.platform_room_search)
                .setView(input)
                .setPositiveButton(android.R.string.search_go, (window, button) -> applyRoomSearch(input.getText().toString()))
                .setNeutralButton(R.string.platform_room_search_clear, (window, button) -> applyRoomSearch(""))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(window -> roomSearch.requestFocus());
        dialog.show();
        input.requestFocus();
    }

    private void applyRoomSearch(String query) {
        roomQuery = query.trim();
        updateRoomSearchLabel();
        roomAdapter.replaceRooms(matchingRooms(), false);
        list.scrollToPosition(0);
        renderRoomState();
        if (!roomQuery.isEmpty() && roomAdapter.getItemCount() == 0 && roomsHasMore && !loadingRooms) loadRooms(false);
    }

    private List<PlatformLive.Room> matchingRooms() {
        String needle = roomQuery.toLowerCase(Locale.ROOT);
        List<PlatformLive.Room> matches = new ArrayList<>();
        for (PlatformLive.Room room : loadedRooms.values()) {
            if (needle.isEmpty() || contains(room.anchorName, needle) || contains(room.title, needle)) matches.add(room);
        }
        return matches;
    }

    private static boolean contains(String label, String needle) {
        return label != null && label.toLowerCase(Locale.ROOT).contains(needle);
    }

    private void renderRoomState() {
        boolean hasRooms = roomAdapter.getItemCount() > 0;
        list.setVisibility(hasRooms ? View.VISIBLE : View.GONE);
        if (hasRooms) state.showContent();
        else if (!loadingRooms) state.showEmpty(getString(roomQuery.isEmpty()
                ? R.string.platform_empty_rooms : R.string.platform_room_no_results));
        if (!roomsHasMore && status.hasFocus()) {
            if (hasRooms) list.requestFocus();
            else roomSearch.requestFocus();
        }
        status.setText(roomPageFailed ? R.string.platform_rooms_retry : roomQuery.isEmpty()
                ? R.string.platform_load_more : R.string.platform_room_search_next);
        status.setVisibility(roomsHasMore ? View.VISIBLE : View.GONE);
    }

    private void toggleFavorites() {
        showingFavorites = !showingFavorites;
        favoritesButton.setText(showingFavorites ? R.string.platform_back_to_catalog : R.string.platform_favorites);
        if (showingFavorites) {
            ++browseRequest;
            cancelRoomRequest();
            sitesList.setVisibility(View.GONE);
            groupsList.setVisibility(View.GONE);
            categoriesList.setVisibility(View.GONE);
            roomSearch.setVisibility(View.GONE);
            status.setVisibility(View.GONE);
            list.scrollToPosition(0);
            renderFavorites();
        } else if (currentCategory == null) {
            loadSites();
        } else {
            sitesList.setVisibility(View.VISIBLE);
            groupsList.setVisibility(currentGroup == null ? View.GONE : View.VISIBLE);
            categoriesList.setVisibility(categories.isEmpty() ? View.GONE : View.VISIBLE);
            loadRooms(true);
        }
    }

    private void renderFavorites() {
        title.setText(R.string.platform_favorites);
        roomAdapter.replaceRooms(favorites.all(), true);
        boolean hasRooms = roomAdapter.getItemCount() > 0;
        list.setVisibility(hasRooms ? View.VISIBLE : View.GONE);
        if (hasRooms) state.showContent();
        else state.showEmpty(getString(R.string.platform_favorites_empty));
    }

    private void showBrowseError(Result<?> result, Runnable retry) {
        String message = result.asFailure() == null ? getString(R.string.platform_empty_rooms)
                : result.asFailure().userMessage;
        View current = getCurrentFocus();
        state.showError(message, retry::run, current == null || !current.isShown());
    }

    private void enterPlayer(PlatformLive.Room room) {
        currentRoom = room;
        roomFocus = new Bundle();
        roomFocus.putInt("list", R.id.platform_list);
        roomFocus.putLong("item", PageFocusState.stableId(room.dedupeKey()));
        browser.setVisibility(View.GONE);
        playerOverlay.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setPlayerControls(true);
        mediaClient = playbackClient(room.siteId);
        startRoomPlayback();
    }

    private void startRoomPlayback() {
        main.removeCallbacksAndMessages(null);
        cancelResolution();
        releasePlayer();
        refreshCount = 0;
        candidateIndex = -1;
        stream = null;
        pausedByUser = false;
        playerToggle.setText(R.string.pause);
        playerRetry.setVisibility(View.GONE);
        playerToggle.setVisibility(View.GONE);
        playerLine.setVisibility(View.GONE);
        playerError.setVisibility(View.GONE);
        playerBuffering.setVisibility(View.VISIBLE);
        findViewById(R.id.platform_player_back).requestFocus();
        showPlayerHint(currentRoom.title == null || currentRoom.title.isEmpty()
                ? currentRoom.roomId : currentRoom.title, true);
        resolveAndPlay();
    }

    private void resolveAndPlay() {
        cancelResolution();
        resumeResolve = false;
        final int request = ++playRequest;
        playResolve = TvBoxApp.get().platformLive().resolve(currentRoom.siteId, currentRoom.roomId, result -> {
            if (isFinishing() || isActivityDestroyed() || request != playRequest
                    || playerOverlay.getVisibility() != View.VISIBLE) return;
            playResolve = null;
            if (result.isSuccess() && result.data() != null && !result.data().candidates.isEmpty()) {
                stream = result.data();
                candidateIndex = 0;
                playCandidate();
            } else {
                String message = result.asFailure() == null ? "未获取到可播放地址，房间可能未开播"
                        : result.asFailure().userMessage;
                showPlaybackError(getString(R.string.platform_direct_failure, message));
            }
        });
    }

    private void cancelResolution() {
        ++playRequest;
        if (playResolve != null) playResolve.cancel();
        playResolve = null;
    }

    private static okhttp3.OkHttpClient playbackClient(String site) {
        return HttpClients.client().newBuilder().followRedirects(false).followSslRedirects(false)
                .cookieJar(okhttp3.CookieJar.NO_COOKIES).addInterceptor(chain -> {
                    okhttp3.Request request = chain.request();
                    if (!DeviceLiveResolver.allowedMedia(site, request.url())) {
                        throw new java.io.IOException("Unexpected platform CDN");
                    }
                    return chain.proceed(request);
                }).build();
    }

    private void showPlaybackError(String message) {
        releasePlayer();
        playerBuffering.setVisibility(View.GONE);
        playerError.setText(message);
        playerError.setVisibility(View.VISIBLE);
        playerToggle.setVisibility(View.GONE);
        playerLine.setVisibility(View.GONE);
        playerRetry.setVisibility(View.VISIBLE);
        setPlayerControls(true);
        playerRetry.requestFocus();
    }

    private void playCandidate() {
        if (stream == null || candidateIndex < 0
                || candidateIndex >= stream.candidates.size()) {
            onAllCandidatesFailed();
            return;
        }
        PlatformLive.StreamCandidate c = stream.candidates.get(candidateIndex);
        releasePlayer();
        player = new SimpleExoPlayer.Builder(this,
                com.tvbox.android44.feature.player.VideoDecoderPreference.fromStorage(
                        TvBoxApp.get().settings().videoDecoderPreference()).renderers(this)).build();
        player.addListener(this);
        playerView.setPlayer(player);
        String agent = stream.headers.get("User-Agent");
        OkHttpDataSource.Factory base = new OkHttpDataSource.Factory(mediaClient,
                agent == null || agent.isEmpty() ? HttpClients.DEFAULT_UA : agent);
        for (Map.Entry<String, String> h : stream.headers.entrySet()) {
            base.setDefaultRequestProperty(h.getKey(), h.getValue());
        }
        DataSource.Factory dsFactory = base;
        MediaItem item = MediaItem.fromUri(c.url);
        MediaSource source;
        if ("hls".equals(c.protocol)) {
            source = new HlsMediaSource.Factory(dsFactory).createMediaSource(item);
        } else {
            source = new DefaultMediaSourceFactory(dsFactory).createMediaSource(item);
        }
        player.setMediaSource(source);
        player.prepare();
        player.setPlayWhenReady(started && !pausedByUser);
        scheduleBufferingTimeout();
        playerError.setVisibility(View.GONE);
        playerToggle.setVisibility(View.VISIBLE);
        playerLine.setVisibility(stream.candidates.size() > 1 ? View.VISIBLE : View.GONE);
        playerBuffering.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        String roomTitle = currentRoom.title == null || currentRoom.title.isEmpty()
                ? currentRoom.roomId : currentRoom.title;
        showPlayerHint(roomTitle + " · " + getString(R.string.platform_line_status,
                candidateIndex + 1, stream.candidates.size()), true);
    }

    @Override
    public void onPlaybackStateChanged(int state) {
        if (player == null) {
            return;
        }
        if (state == Player.STATE_READY) {
            main.removeCallbacks(bufferingTimeout);
            playerBuffering.setVisibility(View.GONE);
        } else if (state == Player.STATE_BUFFERING) {
            playerBuffering.setVisibility(View.VISIBLE);
            scheduleBufferingTimeout();
        } else if (state == Player.STATE_ENDED) {
            // 直播流结束：切下一候选
            tryNextCandidate();
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        tryNextCandidate();
    }

    private void scheduleBufferingTimeout() {
        main.removeCallbacks(bufferingTimeout);
        if (started && !pausedByUser && player != null && player.getPlaybackState() == Player.STATE_BUFFERING) {
            main.postDelayed(bufferingTimeout, 12_000L);
        }
    }

    /** Try every current candidate, then fetch new candidates once on-device. */
    private void tryNextCandidate() {
        if (stream == null || playerOverlay.getVisibility() != View.VISIBLE) {
            return;
        }
        if (!started) {
            releasePlayer();
            resumeResolve = true;
            return;
        }
        candidateIndex++;
        if (candidateIndex < stream.candidates.size()) {
            showPlayerHint("线路中断，切换到 " + stream.candidates.get(candidateIndex).name, false);
            playCandidate();
            return;
        }
        onAllCandidatesFailed();
    }

    private void onAllCandidatesFailed() {
        releasePlayer();
        if (refreshCount == 0) {
            refreshCount++;
            stream = null;
            playerBuffering.setVisibility(View.VISIBLE);
            playerToggle.setVisibility(View.GONE);
            playerLine.setVisibility(View.GONE);
            showPlayerHint(getString(R.string.platform_direct_refresh), true);
            resolveAndPlay();
            return;
        }
        showPlaybackError(getString(R.string.platform_direct_failed));
    }

    private void showPlayerHint(String text, boolean longer) {
        playerHint.setText(text);
        playerHint.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideHint);
        main.postDelayed(hideHint, longer ? 4000 : 2500);
    }

    private void exitPlayer() {
        cancelResolution();
        resumeResolve = false;
        releasePlayer();
        mediaClient = null;
        playerOverlay.setVisibility(View.GONE);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        browser.setVisibility(View.VISIBLE);
        main.removeCallbacksAndMessages(null);
        PageFocusState.restore(list, roomFocus);
        roomFocus = null;
    }

    private void releasePlayer() {
        main.removeCallbacks(bufferingTimeout);
        if (player != null) {
            player.removeListener(this);
            player.release();
            player = null;
        }
        playerView.setPlayer(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setPlayerControls(boolean visible) {
        if (!visible && playerError.isShown()) return;
        playerControls.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) findViewById(R.id.platform_player_back).requestFocus();
        else playerView.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (playerOverlay.getVisibility() != View.VISIBLE) {
            return moveRoomFocus(event) || super.dispatchKeyEvent(event);
        }
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || (openingControls && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER))) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                openingControls = false;
                if (!event.isCanceled()) setPlayerControls(!playerControls.isShown());
            }
            return true;
        }
        if (!playerControls.isShown() && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) openingControls = true;
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean moveRoomFocus(KeyEvent event) {
        int key = event.getKeyCode();
        if (event.getAction() != KeyEvent.ACTION_DOWN
                || (key != KeyEvent.KEYCODE_DPAD_DOWN && key != KeyEvent.KEYCODE_DPAD_UP)) return false;
        View focused = getCurrentFocus();
        View room = focused == null ? null : list.findContainingItemView(focused);
        if (room == null) return false;
        View favorite = room.findViewById(R.id.room_favorite);
        if (key == KeyEvent.KEYCODE_DPAD_DOWN && focused == room) return favorite.requestFocus();
        if (key == KeyEvent.KEYCODE_DPAD_UP && focused == favorite) return room.requestFocus();
        return false;
    }

    @Override
    public void onBackPressed() {
        if (playerOverlay.getVisibility() == View.VISIBLE) exitPlayer();
        else super.onBackPressed();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (resumeResolve && currentRoom != null && playerOverlay.isShown()) resolveAndPlay();
        if (player != null) {
            player.setPlayWhenReady(!pausedByUser);
            scheduleBufferingTimeout();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        openingControls = false;
        if (playResolve != null) {
            cancelResolution();
            resumeResolve = true;
        }
        main.removeCallbacks(bufferingTimeout);
        if (player != null) player.setPlayWhenReady(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        cancelRoomRequest();
        cancelResolution();
        releasePlayer();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
