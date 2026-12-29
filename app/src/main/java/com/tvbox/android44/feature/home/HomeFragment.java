package com.tvbox.android44.feature.home;

import android.app.AlertDialog;
import android.os.Bundle;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.ui.ChipAdapter;
import com.tvbox.android44.common.ui.AspectImageView;
import com.tvbox.android44.common.ui.GridSpacingDecoration;
import com.tvbox.android44.common.ui.PosterEntry;
import com.tvbox.android44.common.ui.PosterGridAdapter;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.local.HistoryStore;
import com.tvbox.android44.data.remote.DoubanClient;
import com.tvbox.android44.data.repository.DoubanRepository;
import com.tvbox.android44.data.repository.MovieRepository;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.Category;
import com.tvbox.android44.domain.model.DoubanHotItem;
import com.tvbox.android44.domain.model.HomeFilters;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.PagedMovies;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.domain.parser.ContentFilter;
import com.tvbox.android44.domain.parser.NameNormalizer;
import com.tvbox.android44.feature.detail.DetailActivity;
import com.tvbox.android44.feature.main.MainActivity;
import com.tvbox.android44.feature.player.PlayerActivity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 首页展示当前视频源内容，并提供独立的豆瓣热播页签。
 * 「全部」= 当前来源第一页（不按分类过滤）；选择父分类后出现子分类行；
 * 滚动近底部分页追加；失败可重试。
 */
public class HomeFragment extends Fragment implements PageFocusState.Owner, HistoryStore.Listener {

    private static final String ALL_ID = "all";
    private static final String HOT_ID = "douban-hot";
    private static final int CONTINUE_WATCHING_LIMIT = 6;
    private static final long HEADER_ID = Long.MIN_VALUE;

    private StateLayout state;
    private RecyclerView tabsView;
    private RecyclerView subTabsView;
    private TextView filterButton;
    private TextView statusView;
    private TextView sourceStats;
    private TextView sectionTitle;
    private long sourceTotal;
    private RecyclerView grid;
    private View continueSection;
    private View browseHeader;
    private ViewGroup navigationHost;
    private RecyclerView continueGrid;
    private PosterGridAdapter continueAdapter;
    private PosterGridAdapter adapter;
    private ChipAdapter tabsAdapter;
    private ChipAdapter subTabsAdapter;

    private List<Category> categories = new ArrayList<Category>();
    private String selectedTab = ALL_ID;
    private String selectedSub = ALL_ID;
    private HomeFilters filters = HomeFilters.NONE;
    private final TreeSet<String> years = new TreeSet<>(java.util.Collections.reverseOrder());
    private final TreeSet<String> areas = new TreeSet<>();
    private final TreeSet<String> genres = new TreeSet<>();
    private boolean showDoubanHot;
    private int page = 1;
    private int pageCount = 1;
    private boolean loadingMore;
    private int requestId;
    private int restorePage = 1;
    private Bundle pendingFocus;
    private Bundle lastHeaderFocus;
    private ApiLine preferredApi;
    private ApiLine activeApi;
    private boolean sourceReady;
    private boolean reloadOnShow;
    private boolean categoryLoadFailed;
    private boolean pageRetry;

    private MovieRepository.Request movieRequest;
    private MovieRepository.Request categoryRequest;
    private MovieRepository.Request hotLookup;
    private DoubanRepository.RequestHandle hotRequest;
    private String homeNotice;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        View root = inflater.inflate(R.layout.fragment_home, container, false);
        bindHomeViews(root);
        return root;
    }

    private void restoreHomeState(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState == null || activeApi == null) return;
        boolean sameApi = activeApi.id.equals(savedInstanceState.getString("api"))
                && (!savedInstanceState.containsKey("source_key")
                    || activeApi.requestKey().equals(savedInstanceState.getString("source_key")));
        String savedTab = savedInstanceState.getString("tab", ALL_ID);
        if (!sameApi && !HOT_ID.equals(savedTab)) return;
        if (HOT_ID.equals(savedTab) && !showDoubanHot) return;
        selectedTab = savedTab;
        selectedSub = savedInstanceState.getString("sub", ALL_ID);
        restorePage = Math.max(1, Math.min(20, savedInstanceState.getInt("page", 1)));
        pendingFocus = savedInstanceState.getBundle("focus");
        String json = sameApi ? savedInstanceState.getString("categories") : null;
        if (json != null) {
            try { categories = new ArrayList<Category>(java.util.Arrays.asList(
                    new com.google.gson.Gson().fromJson(json, Category[].class))); }
            catch (Exception ignored) { categories.clear(); }
        }
        int available = filterSupport();
        if ((available & HomeFilters.YEAR) != 0) restoreFacets(savedInstanceState, "years", years);
        if ((available & HomeFilters.AREA) != 0) restoreFacets(savedInstanceState, "areas", areas);
        if ((available & HomeFilters.GENRE) != 0) restoreFacets(savedInstanceState, "genres", genres);
        filters = createFilters(savedFacet(savedInstanceState, "year", years),
                savedFacet(savedInstanceState, "area", areas), savedFacet(savedInstanceState, "genre", genres));
    }

    private static void restoreFacets(Bundle state, String key, Set<String> options) {
        List<String> restored = state.getStringArrayList(key);
        if (restored != null) options.addAll(restored);
    }

    private static String savedFacet(Bundle state, String key, Set<String> options) {
        String value = state.getString(key);
        return value != null && options.contains(value) ? value : null;
    }

    private void bindHomeViews(View root) {
        state = root.findViewById(R.id.home_state);
        browseHeader = getLayoutInflater().inflate(R.layout.section_home_header, null, false);
        navigationHost = browseHeader.findViewById(R.id.home_navigation_host);
        sourceStats = browseHeader.findViewById(R.id.home_source_stats);
        if (sourceStats != null && getResources().getConfiguration().screenWidthDp < 640) {
            sourceStats.setVisibility(View.GONE);
        }
        sectionTitle = browseHeader.findViewById(R.id.home_section_title);
        TextView recentLabel = browseHeader.findViewById(R.id.home_recent_limit);
        if (recentLabel != null) recentLabel.setText(getString(R.string.tv_resume_limit, CONTINUE_WATCHING_LIMIT));
        tabsView = browseHeader.findViewById(R.id.home_tabs);
        subTabsView = browseHeader.findViewById(R.id.home_sub_tabs);
        filterButton = browseHeader.findViewById(R.id.home_filters);
        filterButton.setOnClickListener(view -> showFilterMenu());
        statusView = browseHeader.findViewById(R.id.home_status);
        statusView.setOnClickListener(view -> {
            if (!pageRetry || loadingMore) return;
            pageRetry = false;
            renderStatus();
            loadNextPage();
        });
        grid = root.findViewById(R.id.home_grid);
        continueSection = browseHeader.findViewById(R.id.home_continue_section);
        continueGrid = browseHeader.findViewById(R.id.home_continue_grid);
        continueGrid.setLayoutManager(new LinearLayoutManager(getActivity(), LinearLayoutManager.HORIZONTAL, false));
        continueAdapter = new PosterGridAdapter((entry, position) -> {
            if (!(entry.payload instanceof WatchHistoryItem) || getActivity() == null) return;
            Bundle bookmark = PageFocusState.capture(continueGrid);
            if (!bookmark.isEmpty()) pendingFocus = bookmark;
            PlayerActivity.startForResultWithHistory(requireActivity(), (WatchHistoryItem) entry.payload, false);
        }, AspectImageView.RATIO_COVER, R.layout.item_home_continue);
        continueGrid.setAdapter(continueAdapter);

        tabsView.setLayoutManager(new LinearLayoutManager(
                getActivity(), LinearLayoutManager.HORIZONTAL, false));
        subTabsView.setLayoutManager(new LinearLayoutManager(
                getActivity(), LinearLayoutManager.HORIZONTAL, false));

        int columns = columnsForScale();
        GridLayoutManager layout = new GridLayoutManager(getActivity(), columns);
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) {
                return position == 0 ? layout.getSpanCount() : 1;
            }
        });
        grid.setLayoutManager(layout);
        int spacing = (int) (getResources().getDisplayMetrics().density * 10);
        grid.addItemDecoration(new GridSpacingDecoration(spacing) {
            @Override public void getItemOffsets(Rect offsets, View view, RecyclerView parent,
                                                 RecyclerView.State state) {
                if (view == browseHeader) offsets.setEmpty();
                else super.getItemOffsets(offsets, view, parent, state);
            }
        });

        adapter = new PosterGridAdapter(new PosterGridAdapter.OnPosterClick() {
            @Override
            public void onPosterClick(PosterEntry entry, int position) {
                onCardClick(entry);
            }
        }, 1.25f);
        ConcatAdapter.Config config = new ConcatAdapter.Config.Builder()
                .setStableIdMode(ConcatAdapter.Config.StableIdMode.SHARED_STABLE_IDS).build();
        grid.setAdapter(new ConcatAdapter(config, new HeaderAdapter(browseHeader), adapter));
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                maybeLoadMore();
            }
        });

        tabsAdapter = new ChipAdapter(new ChipAdapter.OnChipClick() {
            @Override
            public void onChipClick(ChipAdapter.Chip chip, int position) {
                onTabSelected(chip);
            }
        });
        tabsView.setAdapter(tabsAdapter);
        subTabsAdapter = new ChipAdapter(new ChipAdapter.OnChipClick() {
            @Override
            public void onChipClick(ChipAdapter.Chip chip, int position) {
                onSubTabSelected(chip);
            }
        });
        subTabsView.setAdapter(subTabsAdapter);
        attachNavigation();
        grid.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override public void onChildViewAttachedToWindow(@NonNull View view) {
                if (pendingFocus != null) grid.post(() -> restorePendingFocus());
            }
            @Override public void onChildViewDetachedFromWindow(@NonNull View view) {}
        });
    }

    public boolean handleDirectionKey(KeyEvent event, @Nullable View focused) {
        if (grid == null || isHidden() || focused == null
                || event.getAction() != KeyEvent.ACTION_DOWN) return false;
        int key = event.getKeyCode();
        boolean hasContinue = continueSection.getVisibility() == View.VISIBLE;
        boolean hasSubTabs = subTabsView.getVisibility() == View.VISIBLE;
        boolean statusFocusable = statusView.isShown() && statusView.isFocusable();
        boolean atLastHeaderRow = focused == statusView
                || (!statusFocusable && (hasContinue ? continueGrid.hasFocus()
                    : hasSubTabs ? subTabsView.hasFocus() : tabsView.hasFocus() || focused == filterButton));
        if (key == KeyEvent.KEYCODE_DPAD_DOWN && atLastHeaderRow && adapter.getItemCount() > 0) {
            lastHeaderFocus = PageFocusState.capture(browseHeader);
            Bundle target = new Bundle();
            target.putInt("list", R.id.home_grid);
            target.putInt("position", 1);
            target.putLong("item", adapter.getItemId(0));
            restorePageFocus(target);
            return true;
        }
        RecyclerView.ViewHolder card = grid.findContainingViewHolder(focused);
        if (key != KeyEvent.KEYCODE_DPAD_UP || card == null
                || card.getAbsoluteAdapterPosition() < 1
                || card.getAbsoluteAdapterPosition() > ((GridLayoutManager) grid.getLayoutManager()).getSpanCount()) {
            return false;
        }
        if (lastHeaderFocus != null) {
            int previousList = lastHeaderFocus.getInt("list", View.NO_ID);
            View previousView = browseHeader.findViewById(lastHeaderFocus.getInt("view", View.NO_ID));
            if ((!hasContinue && previousList == R.id.home_continue_grid)
                    || (!hasSubTabs && previousList == R.id.home_sub_tabs)
                    || (lastHeaderFocus.getLong("item", RecyclerView.NO_ID) == HEADER_ID
                        && (previousView == null || previousView.getVisibility() != View.VISIBLE
                            || !previousView.isFocusable()))) {
                lastHeaderFocus = null;
            }
        }
        Bundle target = lastHeaderFocus;
        if (target == null) {
            target = new Bundle();
            if (statusFocusable) {
                target.putInt("view", statusView.getId());
                target.putLong("item", HEADER_ID);
            } else {
                target.putInt("list", hasContinue ? R.id.home_continue_grid
                        : hasSubTabs ? R.id.home_sub_tabs : R.id.home_tabs);
                target.putInt("position", 0);
            }
        }
        restorePageFocus(target);
        return true;
    }

    private void attachNavigation() {
        if (navigationHost != null && getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).attachHomeNavigation(navigationHost);
        }
    }

    private static final class HeaderAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final View header;

        HeaderAdapter(View header) {
            this.header = header;
            setHasStableIds(true);
        }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new RecyclerView.ViewHolder(header) {};
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {}
        @Override public int getItemCount() { return 1; }
        @Override public long getItemId(int position) { return HEADER_ID; }
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        TvBoxApp.get().history().addListener(this);
        state.showLoading(null);
        TvBoxApp.get().sourceCatalog().whenCacheLoaded(() -> {
            if (getView() != view) return;
            preferredApi = TvBoxApp.get().settings().currentApi();
            activeApi = preferredApi;
            showDoubanHot = TvBoxApp.get().settings().showDoubanHot();
            restoreHomeState(savedInstanceState);
            sourceReady = true;
            buildTabs();
            reload(true);
        });
    }

    @Override public void onResume() {
        super.onResume();
        if (!isHidden()) {
            refreshHomeSource();
            restorePendingFocus();
        }
        refreshContinueWatching();
    }

    @Override public void onHistoryChanged() {
        TvBoxApp.get().executors().main(this::refreshContinueWatching);
    }

    private void refreshContinueWatching() {
        RecyclerView row = continueGrid;
        if (row == null || !isResumed() || isHidden() || getView() == null) return;
        TvBoxApp app = TvBoxApp.get();
        app.executors().disk().execute(() -> {
            List<WatchHistoryItem> recent = new ArrayList<>();
            for (WatchHistoryItem item : app.history().load()) {
                if (item.position <= 0 || item.progressPercent() >= 95
                        || ContentFilter.isBlocked(item.movieName, item.typeName, item.remarks)) continue;
                recent.add(item);
                if (recent.size() == CONTINUE_WATCHING_LIMIT) break;
            }
            app.executors().main(() -> {
                if (continueGrid == row && isResumed() && !isHidden() && getView() != null) {
                    renderContinueWatching(recent);
                }
            });
        });
    }

    private void renderContinueWatching(List<WatchHistoryItem> recent) {
        boolean wasFocused = continueGrid.hasFocus();
        List<PosterEntry> entries = new ArrayList<>();
        for (WatchHistoryItem item : recent) {
            String episode = getString(R.string.home_continue_episode, Math.max(0, item.episodeIndex) + 1);
            String title = item.movieName == null || item.movieName.isEmpty()
                    ? getString(R.string.history_playback) : item.movieName;
            String summary = getString(R.string.home_continue_subtitle, episode,
                    TvUi.watchProgress(requireContext(), item));
            entries.add(new PosterEntry(item.key(), title, null, item.posterUrl, item, summary));
        }
        continueAdapter.setEntries(entries);
        continueSection.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
        if (entries.isEmpty()) {
            if (isContinueBookmark()) pendingFocus = null;
            if (wasFocused) {
                View nav = continueGrid.getRootView().findViewById(R.id.nav_history);
                if (nav != null) nav.requestFocus();
            }
        }
        if (isContinueBookmark()) restorePendingFocus();
    }

    /** 分类表（ac=list）与内容并行加载；分类失败不阻断内容，仅无分类可点。 */
    private void loadCategoryTabs() {
        final int rid = requestId;
        final ApiLine api = activeApi;
        categoryRequest = TvBoxApp.get().movies().fetchCategories(api,
                new MovieRepository.Callback<List<Category>>() {
                    @Override
                    public void onResult(Result<List<Category>> result) {
                        if (!isCurrentRequest(rid) || result.isCancelled()) {
                            return;
                        }
                        categoryLoadFailed = !result.isSuccess() || result.data() == null;
                        if (result.isSuccess() && result.data() != null) {
                            categories.clear();
                            categories.addAll(result.data());
                            buildTabs();
                        }
                        renderStatus();
                    }
                });
    }

    private int columnsForScale() {
        float scale = com.tvbox.android44.common.FontScale.current();
        if (scale >= 1.30f) {
            return AppConstants.GRID_COLUMNS_XLARGE;
        }
        if (scale >= 1.10f) {
            return AppConstants.GRID_COLUMNS_LARGE;
        }
        return AppConstants.GRID_COLUMNS_NORMAL;
    }

    // ===== 分类行 =====

    private void buildTabs() {
        List<ChipAdapter.Chip> chips = new ArrayList<ChipAdapter.Chip>();
        chips.add(new ChipAdapter.Chip(ALL_ID, "全部", ALL_ID.equals(selectedTab)));
        if (showDoubanHot && activeApi != null) {
            chips.add(new ChipAdapter.Chip(HOT_ID, getString(R.string.home_douban_hot), isHotTab()));
        }
        for (Category c : parentCategories()) {
            // 内容过滤一致作用于分类名（解说/资讯/演员等分类不出现）
            if (ContentFilter.isBlocked(null, c.name, null)) {
                continue;
            }
            chips.add(new ChipAdapter.Chip(c.id, c.name, c.id.equals(selectedTab)));
        }
        tabsAdapter.setChips(chips);
        rebuildSubTabs();
        renderFilters();
    }

    private List<Category> parentCategories() {
        List<Category> parents = new ArrayList<Category>();
        for (Category c : categories) {
            if (c.parentId == null || c.parentId.isEmpty() || "0".equals(c.parentId)) {
                parents.add(c);
            }
        }
        return parents;
    }

    private int filterSupport() {
        if (activeApi == null) return 0;
        for (Category category : categories) {
            if (!selectedTab.equals(category.id)) continue;
            int support = HomeFilters.supportedBy(activeApi);
            String name = category.name;
            if ("电影".equals(name) || "电影片".equals(name) || "影片".equals(name)) {
                return support & (HomeFilters.YEAR | HomeFilters.AREA);
            }
            if ("连续剧".equals(name) || "电视剧".equals(name) || "剧集".equals(name)
                    || "电视剧集".equals(name)) {
                return support & (HomeFilters.YEAR | HomeFilters.GENRE);
            }
        }
        return 0;
    }

    private void observeFacets(List<Movie> movies) {
        if (filters != HomeFilters.NONE) return;
        int support = filterSupport();
        if (support == 0) return;
        for (Movie movie : movies) {
            if ((support & HomeFilters.YEAR) != 0 && movie.year != null) {
                String year = movie.year.trim();
                if (year.length() >= 4 && year.substring(0, 4).matches("(19|20)\\d{2}|2100")) {
                    years.add(year.substring(0, 4));
                }
            }
            if ((support & HomeFilters.AREA) != 0) addFacetValues(areas, movie.area, true);
            if ((support & HomeFilters.GENRE) != 0) addFacetValues(genres, movie.genre, false);
        }
        renderFilters();
    }

    private static void addFacetValues(Set<String> options, String value, boolean region) {
        if (value == null || options.size() >= 100) return;
        for (String part : value.split("[/,、，;；|｜]|\\s{2,}")) {
            String option = part.trim();
            if (option.length() < 2 || option.length() > 24
                    || "未知".equals(option) || "暂无".equals(option) || "其他".equals(option)
                    || "其它".equals(option) || "其他地区".equals(option) || "未知地区".equals(option)) continue;
            if (region && ("中国大陆".equals(option) || "中国香港".equals(option)
                    || "中国台湾".equals(option) || "中国澳门".equals(option))) option = option.substring(2);
            options.add(option);
            if (options.size() >= 100) break;
        }
    }

    private void renderFilters() {
        boolean visible = filterSupport() != 0 && !(years.isEmpty() && areas.isEmpty() && genres.isEmpty());
        filterButton.setVisibility(visible ? View.VISIBLE : View.GONE);
        int count = (filters.year == null ? 0 : 1) + (filters.area == null ? 0 : 1)
                + (filters.genre == null ? 0 : 1);
        filterButton.setText(count == 0 ? getString(R.string.home_filters)
                : getString(R.string.home_filters_active, count));
    }

    private void showFilterMenu() {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        addFilterOption(labels, actions, R.string.home_filter_genre, genres, filters.genre,
                value -> applyFilters(createFilters(filters.year, filters.area, value)));
        addFilterOption(labels, actions, R.string.home_filter_area, areas, filters.area,
                value -> applyFilters(createFilters(filters.year, value, filters.genre)));
        addFilterOption(labels, actions, R.string.home_filter_year, years, filters.year,
                value -> applyFilters(createFilters(value, filters.area, filters.genre)));
        if (filters != HomeFilters.NONE) {
            labels.add(getString(R.string.home_filters_clear));
            actions.add(() -> applyFilters(HomeFilters.NONE));
        }
        if (labels.isEmpty()) return;
        new AlertDialog.Builder(requireContext(), R.style.TvDialog)
                .setTitle(R.string.home_filters)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private interface FilterSelection { void select(String value); }

    private void addFilterOption(List<String> labels, List<Runnable> actions, int title,
                                 Set<String> values, String selected, FilterSelection selection) {
        if (values.isEmpty()) return;
        labels.add(getString(R.string.home_filter_value, getString(title),
                selected == null ? getString(R.string.home_filters_all) : selected));
        actions.add(() -> {
            List<String> options = new ArrayList<>();
            options.add(getString(R.string.home_filters_all));
            options.addAll(values);
            new AlertDialog.Builder(requireContext(), R.style.TvDialog)
                    .setTitle(title)
                    .setSingleChoiceItems(options.toArray(new String[0]),
                            selected == null ? 0 : options.indexOf(selected), (dialog, which) -> {
                                dialog.dismiss();
                                selection.select(which == 0 ? null : options.get(which));
                            })
                    .show();
        });
    }

    private static HomeFilters createFilters(String year, String area, String genre) {
        return year == null && area == null && genre == null
                ? HomeFilters.NONE : new HomeFilters(year, area, genre);
    }

    private void applyFilters(HomeFilters selection) {
        if (selection.requestKey().equals(filters.requestKey())) return;
        filters = selection;
        restorePage = 1;
        pendingFocus = null;
        renderFilters();
        reload(false);
    }

    private void clearFilters() {
        filters = HomeFilters.NONE;
        years.clear();
        areas.clear();
        genres.clear();
    }

    private void rebuildSubTabs() {
        List<ChipAdapter.Chip> subs = new ArrayList<ChipAdapter.Chip>();
        if (!ALL_ID.equals(selectedTab) && !isHotTab()) {
            for (Category c : categories) {
                if (selectedTab.equals(c.parentId)) {
                    subs.add(new ChipAdapter.Chip(c.id, c.name, c.id.equals(selectedSub)));
                }
            }
            subs.add(0, new ChipAdapter.Chip(ALL_ID, "全部", ALL_ID.equals(selectedSub)));
        }
        subTabsAdapter.setChips(subs);
        subTabsView.setVisibility(subs.size() > 1 ? View.VISIBLE : View.GONE);
    }

    /** 当前请求的分类集合：父分类“全部”展开为所有子分类，避免源只返回父级直挂数据。 */
    @Nullable
    private List<String> currentTypeIds() {
        if (ALL_ID.equals(selectedTab)) {
            return null;
        }
        if (!ALL_ID.equals(selectedSub)) {
            List<String> one = new ArrayList<String>();
            one.add(selectedSub);
            return one;
        }
        List<String> children = new ArrayList<String>();
        for (Category c : categories) {
            if (selectedTab.equals(c.parentId)) {
                children.add(c.id);
            }
        }
        if (children.isEmpty()) {
            children.add(selectedTab);
        }
        return children;
    }

    // ===== 数据加载 =====

    private void reload(boolean allowBackup) {
        grid.scrollToPosition(0);
        if (adoptLatestSource()) allowBackup = true;
        cancelRequests();
        final int rid = ++requestId;
        page = 1;
        pageCount = 1;
        sourceTotal = 0;
        loadingMore = false;
        pageRetry = false;
        categoryLoadFailed = false;
        adapter.clear();
        if (activeApi == null) {
            renderStatus();
            state.showEmpty(getString(R.string.source_none_enabled_hint));
            return;
        }
        state.showLoading(null);
        renderStatus();
        loadCategoryTabs();
        if (isHotTab()) {
            loadHotPage(rid, 1);
        } else {
            loadCategory(rid, currentTypeIds(), 1, allowBackup && ALL_ID.equals(selectedTab));
        }
    }

    private boolean isHotTab() {
        return HOT_ID.equals(selectedTab);
    }

    private void loadHotPage(int rid, int requestedPage) {
        hotRequest = TvBoxApp.get().douban().hot(DoubanClient.CATEGORY_TV, requestedPage, result -> {
            if (!isCurrentRequest(rid) || result.isCancelled()) return;
            DoubanRepository.HotPage data = result.data();
            if (data == null && requestedPage > 1) {
                restorePage = 1;
                loadingMore = false;
                pageRetry = true;
                renderStatus();
                return;
            }
            List<PosterEntry> entries = data == null ? java.util.Collections.emptyList() : hotEntries(data.items);
            if (requestedPage == 1 && entries.isEmpty()) {
                homeNotice = getString(R.string.home_douban_unavailable);
                selectedTab = ALL_ID;
                resetSource(activeApi);
                reload(true);
                return;
            }
            page = requestedPage;
            int previousCount = adapter.getItemCount();
            if (requestedPage == 1) {
                adapter.setEntries(entries);
                state.showContent();
                focusHomeIfNeeded();
            } else {
                adapter.appendEntries(entries);
            }
            pageCount = data.hasMore && adapter.getItemCount() > previousCount ? page + 1 : page;
            loadingMore = false;
            pageRetry = false;
            finishPage();
        });
    }

    private List<PosterEntry> hotEntries(List<DoubanHotItem> items) {
        List<PosterEntry> entries = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (DoubanHotItem item : items) {
            if (ContentFilter.isBlocked(item.title, item.subtitle, item.remarks)) continue;
            String key = HOT_ID + "|" + (android.text.TextUtils.isEmpty(item.id)
                    ? NameNormalizer.dedupeKey(item.title, item.year) : item.id);
            if (!keys.add(key)) continue;
            String subtitle = item.rating > 0 ? getString(R.string.home_douban_score, item.rating) : "";
            if (!android.text.TextUtils.isEmpty(item.subtitle)) {
                subtitle = subtitle.isEmpty() ? item.subtitle : subtitle + " · " + item.subtitle;
            }
            entries.add(new PosterEntry(key, item.title, subtitle, item.posterUrl, item));
        }
        return entries;
    }

    private void loadCategory(int rid, List<String> typeIds, int pageToLoad, boolean allowBackup) {
        movieRequest = TvBoxApp.get().movies().fetchByCategories(activeApi, typeIds, pageToLoad, filters, result -> {
            if (!isCurrentRequest(rid) || result.isCancelled()) return;
            PagedMovies data = result.data();
            if (data != null && (!allowBackup || !data.movies.isEmpty())) {
                applyPage(data, pageToLoad);
                return;
            }
            loadingMore = false;
            if (pageToLoad > 1) {
                restorePage = 1;
                pageRetry = true;
                renderStatus();
                return;
            }
            if (allowBackup) {
                List<ApiLine> backups = backupOrder();
                cancelRequests();
                tryBackup(++requestId, backups, 0);
                return;
            }
            String message = result.isFailure() ? result.asFailure().userMessage : getString(R.string.home_load_failed);
            showHomeError(message, () -> reload(false));
        });
    }

    private List<ApiLine> backupOrder() {
        List<ApiLine> sources = TvBoxApp.get().settings().allApis();
        int activeIndex = -1;
        for (int i = 0; i < sources.size(); i++) {
            if (activeApi.id.equals(sources.get(i).id)) {
                activeIndex = i;
                break;
            }
        }
        List<ApiLine> backups = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        seenUrls.addAll(activeApi.addresses());
        for (int offset = 1; offset <= sources.size(); offset++) {
            ApiLine candidate = sources.get((activeIndex + offset) % sources.size());
            if (!activeApi.id.equals(candidate.id) && seenUrls.addAll(candidate.addresses())) backups.add(candidate);
        }
        return backups;
    }

    private void tryBackup(int rid, List<ApiLine> backups, int index) {
        if (index == backups.size()) {
            renderStatus();
            String message = TvBoxApp.get().settings().useDefaultApis()
                    ? getString(R.string.home_sources_unavailable)
                    : getString(R.string.source_no_default_fallback, activeApi.name);
            showHomeError(message, this::retryHome);
            return;
        }
        ApiLine candidate = backups.get(index);
        setStatusText(getString(R.string.home_trying_backup, candidate.name, index + 1, backups.size()));
        movieRequest = TvBoxApp.get().movies().fetchHomepageBackup(candidate, result -> {
            if (!isCurrentRequest(rid) || result.isCancelled()) return;
            PagedMovies data = result.data();
            if (data == null || data.movies.isEmpty()) {
                tryBackup(rid, backups, index + 1);
                return;
            }
            resetSource(candidate);
            applyPage(data, 1);
            loadCategoryTabs();
        });
    }

    private void applyPage(PagedMovies data, int pageToLoad) {
        page = pageToLoad;
        pageCount = data.pageCount;
        sourceTotal = data.total;
        pageRetry = false;
        observeFacets(data.movies);
        showMovies(data.movies);
        finishPage();
    }

    private void finishPage() {
        renderStatus();
        if (page < restorePage && page < pageCount) {
            loadNextPage();
        } else {
            restorePage = 1;
            restorePendingFocus();
        }
    }

    private void retryHome() {
        preferredApi = TvBoxApp.get().settings().currentApi();
        if (!sameSource(activeApi, preferredApi)) resetSource(preferredApi);
        reload(true);
    }

    private void resetSource(ApiLine api) {
        activeApi = api;
        categories.clear();
        if (api == null || !isHotTab()) selectedTab = ALL_ID;
        selectedSub = ALL_ID;
        clearFilters();
        if (!isHotTab() && !isContinueBookmark()) pendingFocus = null;
        restorePage = 1;
        categoryLoadFailed = false;
        buildTabs();
    }

    private boolean isCurrentRequest(int rid) {
        return rid == requestId && isAdded() && getView() != null;
    }

    private boolean isConfigured(ApiLine source) {
        for (ApiLine line : TvBoxApp.get().settings().allApis()) {
            if (sameSource(source, line)) return true;
        }
        return false;
    }

    private boolean adoptLatestSource() {
        ApiLine latest = TvBoxApp.get().settings().currentApi();
        if (sameSource(preferredApi, latest)
                && (activeApi == null ? latest == null : isConfigured(activeApi))) return false;
        preferredApi = latest;
        resetSource(latest);
        return true;
    }

    private static boolean sameSource(ApiLine first, ApiLine second) {
        return first == second || (first != null && second != null && first.id.equals(second.id)
                && first.name.equals(second.name) && first.addresses().equals(second.addresses()));
    }

    private void refreshHomeSource() {
        if (!sourceReady) return;
        boolean hotEnabled = TvBoxApp.get().settings().showDoubanHot();
        boolean leaveHot = !hotEnabled && isHotTab();
        if (showDoubanHot != hotEnabled) {
            showDoubanHot = hotEnabled;
            if (leaveHot) {
                selectedTab = ALL_ID;
                selectedSub = ALL_ID;
                restorePage = 1;
                if (!isContinueBookmark()) pendingFocus = null;
            }
            buildTabs();
        }
        if (reloadOnShow) {
            reloadOnShow = false;
            homeNotice = null;
            selectedTab = ALL_ID;
            preferredApi = TvBoxApp.get().settings().currentApi();
            resetSource(preferredApi);
            reload(true);
        } else if (adoptLatestSource() || leaveHot) {
            reload(true);
        }
    }

    public void onPreferredSourceSelected() {
        reloadOnShow = true;
        ++requestId;
        cancelRequests();
        if (!isHidden() && getView() != null) refreshHomeSource();
    }

    private void renderStatus() {
        if (sectionTitle != null) sectionTitle.setText(isHotTab() ? R.string.tv_home_hot : R.string.tv_home_latest);
        if (sourceStats != null) {
            if (activeApi == null) sourceStats.setText(R.string.source_none_selected);
            else {
                String source = isHotTab() ? getString(R.string.home_douban_hot) : activeApi.name;
                sourceStats.setText(sourceTotal > 0 && !isHotTab()
                        ? getString(R.string.tv_home_count, source, sourceTotal, page)
                        : getString(R.string.tv_home_page, source, page));
            }
        }
        String text = isHotTab() || activeApi == null || preferredApi == null || activeApi.id.equals(preferredApi.id)
                ? null : getString(R.string.home_using_backup, activeApi.name);
        if (homeNotice != null) text = text == null ? homeNotice : text + "\n" + homeNotice;
        if (pageRetry || (categoryLoadFailed && ALL_ID.equals(selectedTab))) {
            String detail = getString(pageRetry ? R.string.home_page_retry : R.string.home_categories_failed);
            text = text == null ? detail : text + "\n" + detail;
        }
        setStatusText(text);
    }

    private void setStatusText(@Nullable String text) {
        statusView.setText(text);
        statusView.setFocusable(pageRetry);
        statusView.setClickable(pageRetry);
        statusView.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void showHomeError(String message, StateLayout.OnRetryListener retry) {
        View focusedCard = continueGrid.findFocus();
        state.showError(message, retry);
        if (focusedCard != null) focusedCard.requestFocus();
    }

    private void showMovies(List<Movie> movies) {
        List<PosterEntry> entries = new ArrayList<PosterEntry>();
        for (Movie m : movies) {
            entries.add(new PosterEntry(m.apiLineId + "-" + m.id,
                    m.name, TvUi.movieMetadata(m), m.posterUrl, m, m.remarks));
        }
        if (page > 1) {
            adapter.appendEntries(entries);
        } else {
            adapter.setEntries(entries);
            if (entries.isEmpty()) {
                state.showEmpty("当前分类暂无内容");
            } else {
                state.showContent();
                focusHomeIfNeeded();
            }
        }
        loadingMore = false;
    }

    private void focusHomeIfNeeded() {
        if (!isHidden() && pendingFocus == null && grid.getRootView().findFocus() == null) {
            View first = browseHeader.findViewById(R.id.nav_history);
            if (first != null) first.requestFocus();
        }
    }

    private void maybeLoadMore() {
        if (loadingMore || pageRetry || page >= pageCount || !isAdded()) {
            return;
        }
        int total = adapter.getItemCount();
        GridLayoutManager layout = (GridLayoutManager) grid.getLayoutManager();
        int lastVisible = layout.findLastVisibleItemPosition();
        if (total > 0 && lastVisible > 0 && lastVisible >= total - 5) {
            loadNextPage();
        }
    }

    private void loadNextPage() {
        loadingMore = true;
        if (isHotTab()) loadHotPage(requestId, page + 1);
        else loadCategory(requestId, currentTypeIds(), page + 1, false);
    }

    // ===== 交互 =====

    private void onTabSelected(ChipAdapter.Chip chip) {
        if (chip.id.equals(selectedTab)) {
            return;
        }
        restorePage = 1;
        pendingFocus = null;
        homeNotice = null;
        selectedTab = chip.id;
        selectedSub = ALL_ID;
        clearFilters();
        tabsAdapter.setSelected(chip.id);
        rebuildSubTabs();
        renderFilters();
        reload(ALL_ID.equals(selectedTab));
    }

    private void onSubTabSelected(ChipAdapter.Chip chip) {
        if (chip.id.equals(selectedSub)) {
            return;
        }
        restorePage = 1;
        pendingFocus = null;
        homeNotice = null;
        selectedSub = chip.id;
        clearFilters();
        subTabsAdapter.setSelected(chip.id);
        renderFilters();
        reload(false);
    }

    private void onCardClick(PosterEntry entry) {
        if (entry.payload instanceof Movie) {
            Movie m = (Movie) entry.payload;
            DetailActivity.startForResult(getActivity(), m.apiLineId, m.id);
        } else if (entry.payload instanceof DoubanHotItem && isHotTab()) {
            resolveHotCard((DoubanHotItem) entry.payload);
        }
    }

    private void resolveHotCard(DoubanHotItem item) {
        if (hotLookup != null) hotLookup.cancel();
        int rid = requestId;
        homeNotice = getString(R.string.home_douban_resolving, item.title);
        renderStatus();
        hotLookup = TvBoxApp.get().movies().findMovieByTitle(activeApi, item.title, item.year, result -> {
            if (!isCurrentRequest(rid) || isHidden() || !isHotTab()) return;
            hotLookup = null;
            Movie matched = result.data();
            homeNotice = result.isFailure() ? getString(R.string.home_douban_search_failed)
                    : matched == null ? getString(R.string.home_douban_not_found) : null;
            renderStatus();
            if (matched != null && getActivity() != null) {
                Bundle bookmark = PageFocusState.capture(grid);
                if (!bookmark.isEmpty()) pendingFocus = bookmark;
                DetailActivity.startForResult(getActivity(), matched.apiLineId, matched.id);
            }
        });
    }

    private void cancelRequests() {
        if (hotRequest != null) {
            hotRequest.cancel();
            hotRequest = null;
        }
        cancelHotLookup();
        if (movieRequest != null) {
            movieRequest.cancel();
        }
        if (categoryRequest != null) {
            categoryRequest.cancel();
        }
    }

    private boolean cancelHotLookup() {
        if (hotLookup == null) return false;
        hotLookup.cancel();
        hotLookup = null;
        homeNotice = null;
        return true;
    }

    @Override public void onPause() {
        if (cancelHotLookup()) renderStatus();
        super.onPause();
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("api", activeApi == null ? null : activeApi.id);
        if (activeApi != null) out.putString("source_key", activeApi.requestKey());
        out.putString("tab", selectedTab); out.putString("sub", selectedSub);
        out.putString("year", filters.year);
        out.putString("area", filters.area);
        out.putString("genre", filters.genre);
        out.putStringArrayList("years", new ArrayList<>(years));
        out.putStringArrayList("areas", new ArrayList<>(areas));
        out.putStringArrayList("genres", new ArrayList<>(genres));
        out.putInt("page", page);
        out.putString("categories", new com.google.gson.Gson().toJson(categories));
        Bundle focused = PageFocusState.capture(getView());
        out.putBundle("focus", focused.isEmpty() ? pendingFocus : focused);
    }

    @Override public void restorePageFocus(Bundle focused) {
        if (focused != null) {
            pendingFocus = focused;
        }
        restorePendingFocus();
    }

    private boolean isHeaderBookmark() {
        if (pendingFocus == null) return false;
        int list = pendingFocus.getInt("list", View.NO_ID);
        return list == R.id.home_continue_grid || list == R.id.home_tabs || list == R.id.home_sub_tabs
                || pendingFocus.getLong("item", RecyclerView.NO_ID) == HEADER_ID
                || (list == View.NO_ID && browseHeader.findViewById(
                        pendingFocus.getInt("view", View.NO_ID)) != null);
    }

    private boolean isContinueBookmark() {
        return pendingFocus != null && pendingFocus.getInt("list", View.NO_ID) == R.id.home_continue_grid;
    }

    private void restorePendingFocus() {
        if (grid == null || isHidden() || pendingFocus == null) return;
        if (isHeaderBookmark()) {
            if (grid.findViewHolderForAdapterPosition(0) == null) {
                grid.scrollToPosition(0);
                return;
            }
            Bundle bookmark = new Bundle(pendingFocus);
            if (bookmark.getLong("item", RecyclerView.NO_ID) == HEADER_ID) bookmark.remove("list");
            if (PageFocusState.restore(browseHeader, bookmark)) pendingFocus = null;
        } else if (restorePage <= page && adapter.getItemCount() > 0
                && PageFocusState.restore(getView(), pendingFocus)) {
            pendingFocus = null;
        }
    }

    @Override public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden && cancelHotLookup()) renderStatus();
        if (!hidden && getView() != null) {
            attachNavigation();
            refreshContinueWatching();
            refreshHomeSource();
            restorePageFocus(pendingFocus);
        }
    }

    @Override
    public void onDestroyView() {
        ++requestId;
        sourceReady = false;
        cancelRequests();
        if (navigationHost != null && getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).releaseHomeNavigation(navigationHost);
        }
        navigationHost = null;
        browseHeader = null;
        TvBoxApp.get().history().removeListener(this);
        super.onDestroyView();
        continueGrid = null;
        grid = null;
        state = null;
    }
}
