package com.tvbox.android44.feature.detail;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.common.ui.ChipAdapter;
import com.tvbox.android44.common.ui.GridSpacingDecoration;
import com.tvbox.android44.data.repository.DetailSupplement;
import com.tvbox.android44.data.repository.MovieRepository;
import com.tvbox.android44.data.local.VodCache;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.PlayEpisode;
import com.tvbox.android44.domain.model.PlaySource;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.feature.player.PlayerActivity;
import com.tvbox.android44.domain.playback.PlaybackSelection;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;

/**
 * 详情页：主详情先显示，后台渐进补线（追加不重置线路/选集/焦点）；
 * 历史恢复优先按线路名+集标题匹配。
 */
public class DetailActivity extends BaseActivity {

    public static final String EXTRA_API_ID = "apiId";
    public static final String EXTRA_MOVIE_ID = "movieId";

    private static final int REQUEST_DETAIL = 1001;
    private static final int HEADER_ITEMS = 1;

    public static void startForResult(Activity from, String apiId, String movieId) {
        Intent intent = new Intent(from, DetailActivity.class);
        intent.putExtra(EXTRA_API_ID, apiId);
        intent.putExtra(EXTRA_MOVIE_ID, movieId);
        from.startActivityForResult(intent, REQUEST_DETAIL);
    }

    public static void startForHistory(Activity from, WatchHistoryItem history) {
        Intent intent = new Intent(from, DetailActivity.class);
        intent.putExtra(EXTRA_API_ID, history.apiLineId);
        intent.putExtra(EXTRA_MOVIE_ID, history.movieId);
        intent.putExtra(PlayerActivity.EXTRA_HISTORY_ITEM, new WatchHistoryItem(history));
        from.startActivityForResult(intent, REQUEST_DETAIL);
    }

    private StateLayout state;
    private View header;
    private TextView title;
    private TextView meta;
    private TextView cast;
    private TextView desc;
    private View descriptionButton;
    private TextView status;
    private RecyclerView linesView;
    private RecyclerView episodesView;
    private TextView continueBtn;
    private TextView playBtn;
    private View poster;

    private String apiId;
    private String movieId;
    private Movie movie;
    private ChipAdapter lineAdapter;
    private EpisodeAdapter episodeAdapter;
    private MovieRepository.Request detailRequest;
    private DetailSupplement.Handle supplementHandle;
    private String selectedLineId;
    private int selectedEpisode = -1;
    private Bundle pendingFocus;
    private String restoredLine;
    private int restoredEpisode = -1;
    private WatchHistoryItem resumeHistory;
    private boolean fallbackOffered;
    private View.OnLayoutChangeListener episodeFocusListener;
    private final Runnable cacheListener = this::refreshCacheBadges;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_detail);
        apiId = getIntent().getStringExtra(EXTRA_API_ID);
        movieId = getIntent().getStringExtra(EXTRA_MOVIE_ID);
        resumeHistory = (WatchHistoryItem) getIntent().getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
        if (savedInstanceState != null) {
            restoredLine = savedInstanceState.getString("line");
            restoredEpisode = savedInstanceState.getInt("episode", -1);
            pendingFocus = savedInstanceState.getBundle("focus");
            fallbackOffered = savedInstanceState.getBoolean("fallbackOffered");
            WatchHistoryItem savedHistory = (WatchHistoryItem) savedInstanceState.getSerializable(PlayerActivity.EXTRA_HISTORY_ITEM);
            if (savedHistory != null) resumeHistory = savedHistory;
        }

        state = findViewById(R.id.detail_state);
        episodesView = findViewById(R.id.detail_episodes);
        header = getLayoutInflater().inflate(R.layout.section_detail_header, null, false);
        title = header.findViewById(R.id.detail_title);
        meta = header.findViewById(R.id.detail_meta);
        cast = header.findViewById(R.id.detail_cast);
        desc = header.findViewById(R.id.detail_desc);
        descriptionButton = header.findViewById(R.id.detail_description_button);
        status = header.findViewById(R.id.detail_status);
        poster = header.findViewById(R.id.detail_poster);
        linesView = header.findViewById(R.id.detail_lines);
        continueBtn = header.findViewById(R.id.detail_continue);
        playBtn = header.findViewById(R.id.detail_play);
        TextView back = header.findViewById(R.id.detail_back);
        TvUi.leadingIcon(back, R.drawable.tv_ic_back);
        back.setOnClickListener(view -> finish());
        playBtn.setCompoundDrawables(TvUi.icon(this, R.drawable.tv_ic_play, R.color.chip_selected_text, 18), null, null, null);

        linesView.setLayoutManager(new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false));
        lineAdapter = new ChipAdapter(new ChipAdapter.OnChipClick() {
            @Override
            public void onChipClick(ChipAdapter.Chip chip, int position) {
                selectLine(chip.id, true);
            }
        });
        linesView.setAdapter(lineAdapter);

        episodesView.addItemDecoration(new GridSpacingDecoration(
                (int) (getResources().getDisplayMetrics().density * 8)) {
            @Override public void getItemOffsets(Rect offsets, View view, RecyclerView parent,
                                                  RecyclerView.State state) {
                if (view == header) offsets.setEmpty();
                else super.getItemOffsets(offsets, view, parent, state);
            }
        });
        episodeAdapter = new EpisodeAdapter(new EpisodeAdapter.OnEpisodeClick() {
            @Override
            public void onEpisodeClick(int index) {
                playEpisode(index);
            }
        });
        EpisodeGridLayoutManager layout = new EpisodeGridLayoutManager(this, episodeAdapter);
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) {
                return position < HEADER_ITEMS ? layout.getSpanCount() : 1;
            }
        });
        episodesView.setLayoutManager(layout);
        ConcatAdapter.Config config = new ConcatAdapter.Config.Builder()
                .setStableIdMode(ConcatAdapter.Config.StableIdMode.SHARED_STABLE_IDS).build();
        episodesView.setAdapter(new ConcatAdapter(config, new HeaderAdapter(header), episodeAdapter));

        descriptionButton.setOnClickListener(anchor -> {
            AlertDialog dialog = new AlertDialog.Builder(this, R.style.TvDialog)
                    .setTitle(R.string.detail_description_title)
                    .setMessage(desc.getText())
                    .setPositiveButton(R.string.detail_description_close, null)
                    .create();
            dialog.setOnDismissListener(ignored -> {
                if (!isFinishing() && !isActivityDestroyed()) anchor.requestFocus();
            });
            dialog.show();
        });

        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playEpisode(selectedEpisode >= 0 ? selectedEpisode : 0);
            }
        });
        continueBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playFromHistory();
            }
        });
        header.findViewById(R.id.detail_cache).setOnClickListener(this::chooseEpisodesToCache);

        if (resumeHistory != null) loadDetail();
        else {
            state.showLoading(null);
            TvBoxApp.get().executors().disk().execute(new Runnable() {
                @Override public void run() {
                    final WatchHistoryItem history = TvBoxApp.get().history().find(apiId, movieId);
                    TvBoxApp.get().executors().main(new Runnable() {
                        @Override public void run() {
                            if (isFinishing() || isActivityDestroyed()) return;
                            resumeHistory = history;
                            loadDetail();
                        }
                    });
                }
            });
        }
    }

    private void loadDetail() {
        state.showLoading(null);
        TvBoxApp.get().sourceCatalog().whenCacheLoaded(() -> {
            if (!isFinishing() && !isActivityDestroyed()) requestDetail();
        });
    }

    private void requestDetail() {
        ApiLine api = findApi(apiId);
        if (api == null) {
            state.showError(getString(R.string.source_unavailable_search), this::loadDetail);
            offerHistoricalAddress();
            return;
        }
        detailRequest = TvBoxApp.get().movies().fetchDetail(api, movieId,
                new MovieRepository.Callback<Movie>() {
                    @Override
                    public void onResult(Result<Movie> result) {
                        if (!isFinishing() && !isActivityDestroyed()) {
                            onMainDetail(result);
                        }
                    }
                });
    }

    private ApiLine findApi(String id) {
        for (ApiLine l : TvBoxApp.get().settings().allApis()) {
            if (l.id.equals(id)) {
                return l;
            }
        }
        return null;
    }

    private void onMainDetail(Result<Movie> result) {
        if (result.isFailure()) {
            state.showError("影片详情加载失败，请重试或返回搜索结果。",
                    new StateLayout.OnRetryListener() {
                        @Override
                        public void onRetry() {
                            loadDetail();
                        }
                    });
            offerHistoricalAddress();
            return;
        }
        movie = result.data();
        renderDetail();
        state.showContent();
        startSupplement();
        if (movie.playSources.isEmpty()) {
            status.setText(R.string.detail_no_lines);
            status.setVisibility(View.VISIBLE);
        }
        restoreInitialFocus(pendingFocus);
        pendingFocus = null;
    }

    private void restoreInitialFocus(@Nullable Bundle bookmark) {
        if (bookmark != null && bookmark.getInt("list") == R.id.detail_episodes
                && bookmark.getInt("position") >= HEADER_ITEMS
                && PageFocusState.restore(episodesView, bookmark)) return;
        final Bundle headerFocus = bookmark == null ? new Bundle() : new Bundle(bookmark);
        if (headerFocus.getInt("list") == R.id.detail_episodes) headerFocus.remove("list");
        episodesView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                                                 int oldL, int oldT, int oldR, int oldB) {
                episodesView.removeOnLayoutChangeListener(this);
                if (!PageFocusState.restore(header, headerFocus)) playBtn.requestFocus();
            }
        });
        episodesView.scrollToPosition(0);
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
        @Override public int getItemCount() { return HEADER_ITEMS; }
        @Override public long getItemId(int position) { return Long.MIN_VALUE; }
    }

    private void offerHistoricalAddress() {
        if (fallbackOffered || resumeHistory == null || resumeHistory.episodeUrl == null
                || okhttp3.HttpUrl.parse(resumeHistory.episodeUrl) == null) return;
        fallbackOffered = true;
        TvDialogs.confirm(this, getString(R.string.history_fallback_title),
                getString(R.string.history_fallback_message), () -> {
                    if (!isFinishing() && !isActivityDestroyed()) {
                        PlayerActivity.startForResultWithHistory(this, resumeHistory, true);
                    }
                });
    }

    private void renderDetail() {
        title.setText(movie.name);
        StringBuilder m = new StringBuilder();
        if (movie.typeName != null && !movie.typeName.isEmpty()) m.append(movie.typeName).append(" · ");
        if (movie.year != null && !movie.year.isEmpty()) m.append(movie.year).append(" · ");
        if (movie.area != null && !movie.area.isEmpty()) m.append(movie.area).append(" · ");
        if (movie.language != null && !movie.language.isEmpty()) m.append(movie.language);
        meta.setText(m.toString());
        StringBuilder c = new StringBuilder();
        if (movie.director != null && !movie.director.isEmpty()) {
            c.append("导演：").append(movie.director);
        }
        if (movie.actor != null && !movie.actor.isEmpty()) {
            if (c.length() > 0) c.append(" · ");
            c.append("主演：").append(movie.actor);
        }
        cast.setText(c.toString());
        cast.setVisibility(c.length() == 0 ? View.GONE : View.VISIBLE);
        TextView remarks = header.findViewById(R.id.detail_remarks);
        remarks.setText(movie.remarks);
        remarks.setVisibility(android.text.TextUtils.isEmpty(movie.remarks) ? View.GONE : View.VISIBLE);
        updateEpisodeHeading();
        boolean hasDescription = movie.description != null && !movie.description.trim().isEmpty();
        desc.setText(hasDescription ? movie.description : getString(R.string.detail_description_empty));
        descriptionButton.setVisibility(hasDescription ? View.VISIBLE : View.GONE);
        if (movie.posterUrl != null && !movie.posterUrl.isEmpty()) {
            Glide.with(this).load(movie.posterUrl)
                    .centerCrop()
                    .into((android.widget.ImageView) poster);
        }

        // 历史恢复：同名线路 + 同标题集优先
        WatchHistoryItem h = resumeHistory;
        WatchHistoryItem preference = h;
        if (restoredLine != null || restoredEpisode >= 0) {
            preference = new WatchHistoryItem();
            preference.lineId = restoredLine;
            preference.episodeIndex = Math.max(0, restoredEpisode);
        }
        PlaybackSelection selection = PlaybackSelection.resolve(movie, preference, false);

        List<ChipAdapter.Chip> chips = new ArrayList<ChipAdapter.Chip>();
        String defaultLine = selection == null ? "" : selection.source.lineId;
        for (PlaySource ps : movie.playSources) {
            chips.add(new ChipAdapter.Chip(ps.lineId, lineLabel(ps), ps.lineId.equals(defaultLine)));
        }
        lineAdapter.setChips(chips);
        selectedLineId = defaultLine;
        selectedEpisode = selection == null ? -1 : selection.episodeIndex;
        selectLine(defaultLine, false);
        continueBtn.setVisibility(h == null ? View.GONE : View.VISIBLE);
        continueBtn.setText(h == null ? getString(R.string.play_first_episode)
                : getString(R.string.continue_episode, Math.max(0, selectedEpisode) + 1));
    }

    private String lineLabel(PlaySource ps) {
        // 线路名含 m3u8 的标注推荐
        boolean recommend = ps.lineName != null && ps.lineName.toLowerCase(java.util.Locale.ROOT).contains("m3u8");
        return ps.sourceName + "·" + ps.lineName + (recommend ? "（推荐）" : "");
    }

    /** 默认线路：优先名称含 m3u8 且有选集，否则第一个有选集线路。 */
    private String defaultLineId(String preferLineId) {
        if (preferLineId != null) {
            for (PlaySource ps : movie.playSources) {
                if (ps.lineId.equals(preferLineId) && !ps.episodes.isEmpty()) {
                    return ps.lineId;
                }
            }
        }
        for (PlaySource ps : movie.playSources) {
            if (ps.lineName != null && ps.lineName.toLowerCase(java.util.Locale.ROOT).contains("m3u8")
                    && !ps.episodes.isEmpty()) {
                return ps.lineId;
            }
        }
        for (PlaySource ps : movie.playSources) {
            if (!ps.episodes.isEmpty()) {
                return ps.lineId;
            }
        }
        return movie.playSources.isEmpty() ? "" : movie.playSources.get(0).lineId;
    }

    private PlaySource findSource(String lineId) {
        for (PlaySource ps : movie.playSources) {
            if (ps.lineId.equals(lineId)) {
                return ps;
            }
        }
        return null;
    }

    /** 选择线路：优先按当前集标题匹配新线路，无法匹配限制到合法索引。 */
    private void selectLine(String lineId, boolean fromUser) {
        PlaySource source = findSource(lineId);
        if (source == null) {
            return;
        }
        String currentTitle = null;
        PlayEpisode current = null;
        if (selectedEpisode >= 0 && selectedEpisode < source.episodes.size()) {
            current = source.episodes.get(selectedEpisode);
        }
        if (selectedLineId != null && !selectedLineId.equals(lineId)) {
            PlaySource old = findSource(selectedLineId);
            if (old != null && selectedEpisode >= 0 && selectedEpisode < old.episodes.size()) {
                currentTitle = old.episodes.get(selectedEpisode).title;
            }
        }
        selectedLineId = lineId;
        lineAdapter.setSelected(lineId);
        episodeAdapter.setEpisodes(lineId, source.episodes, selectedEpisode);
        refreshCacheBadges();
        if (fromUser && currentTitle != null) {
            for (int i = 0; i < source.episodes.size(); i++) {
                if (source.episodes.get(i).title.equals(currentTitle)) {
                    selectedEpisode = i;
                    episodeAdapter.setSelected(i);
                    updateEpisodeHeading();
                    return;
                }
            }
            if (selectedEpisode >= source.episodes.size()) {
                selectedEpisode = source.episodes.size() - 1;
                episodeAdapter.setSelected(selectedEpisode);
                Toast.makeText(this, "新线路没有当前集数，已切换到最近的集", Toast.LENGTH_SHORT).show();
            }
        }
        updateEpisodeHeading();
    }

    private void updateEpisodeHeading() {
        PlaySource source = movie == null ? null : findSource(selectedLineId);
        int count = source == null ? 0 : source.episodes.size();
        ((TextView) header.findViewById(R.id.detail_episode_title)).setText(count > 0
                ? getString(R.string.tv_episode_count, count) : getString(R.string.tv_show_all_episodes));
        ((TextView) header.findViewById(R.id.detail_episode_current)).setText(selectedEpisode >= 0 && count > 0
                ? getString(R.string.tv_selected_episode, selectedEpisode + 1) : "");
    }

    private void startSupplement() {
        supplementHandle = TvBoxApp.get().supplement().start(movie, new DetailSupplement.Listener() {
            @Override
            public void onLineAppended(Movie detail, int appendedLineCount) {
                if (isFinishing() || detail != movie) {
                    return;
                }
                // 主详情可能先以空集线路渲染；补线带来带集数的线路后重选默认线路
                PlaySource current = findSource(selectedLineId);
                if (current == null || current.episodes.isEmpty()) {
                    PlaySource better = findSource(defaultLineId(null));
                    if (better != null && !better.episodes.isEmpty()) {
                        selectLine(better.lineId, false);
                    }
                }
                List<ChipAdapter.Chip> chips = new ArrayList<ChipAdapter.Chip>();
                for (PlaySource ps : movie.playSources) {
                    chips.add(new ChipAdapter.Chip(ps.lineId, lineLabel(ps),
                            ps.lineId.equals(selectedLineId)));
                }
                lineAdapter.setChips(chips);
                status.setText(getString(R.string.detail_lines_added, movie.playSources.size(), appendedLineCount));
                status.setVisibility(View.VISIBLE);
            }

            @Override
            public void onProgress(int completedSources, int totalSources) {
                if (!isFinishing()) {
                    status.setText(getString(R.string.detail_lines_progress, movie.playSources.size(), completedSources, totalSources));
                    status.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onDone() {
                if (!isFinishing()) {
                    if (movie.playSources.size() > 1) {
                        status.setText(getString(R.string.detail_lines_total, movie.playSources.size()));
                    }
                }
            }
        });
    }

    private void playEpisode(int index) {
        if (movie == null) {
            return;
        }
        PlaySource source = findSource(selectedLineId);
        if (source == null || index < 0 || index >= source.episodes.size()) {
            Toast.makeText(this, "当前线路没有可播放的集数，请先换线路", Toast.LENGTH_SHORT).show();
            return;
        }
        selectedEpisode = index;
        episodeAdapter.setSelected(index);
        updateEpisodeHeading();
        WatchHistoryItem media = cacheMedia(source, index);
        VodCache.Task cached = TvBoxApp.get().vodCache().find(media);
        if (cached != null && cached.state == VodCache.State.COMPLETE) {
            PlayerActivity.playCached(this, media);
        } else PlayerActivity.startForResult(this, apiId, movieId, selectedLineId, index);
    }

    private WatchHistoryItem cacheMedia(PlaySource source, int index) {
        WatchHistoryItem info = new WatchHistoryItem();
        info.apiLineId = apiId; info.movieId = movieId; info.movieName = movie.name;
        info.apiLineName = source.sourceName; info.lineId = source.lineId; info.lineName = source.lineName;
        info.movieYear = movie.year; info.typeName = movie.typeName; info.remarks = movie.remarks;
        info.posterUrl = movie.posterUrl; info.episodeIndex = index;
        info.episodeTitle = source.episodes.get(index).title; info.episodeUrl = source.episodes.get(index).url;
        return info;
    }

    private void refreshCacheBadges() {
        if (movie == null || episodeAdapter == null) return;
        PlaySource source = findSource(selectedLineId);
        if (source == null) return;
        Set<String> done = new HashSet<>();
        for (int i = 0; i < source.episodes.size(); i++) {
            VodCache.Task task = TvBoxApp.get().vodCache().find(cacheMedia(source, i));
            if (task != null && task.state == VodCache.State.COMPLETE) done.add(task.media.episodeUrl);
        }
        episodeAdapter.setCachedUrls(done);
    }

    private void chooseEpisodesToCache(View anchor) {
        PlaySource source = movie == null ? null : findSource(selectedLineId);
        if (source == null || source.episodes.isEmpty()) {
            Toast.makeText(this, R.string.cache_no_address, Toast.LENGTH_SHORT).show();
            return;
        }
        List<WatchHistoryItem> candidates = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        int initial = -1;
        for (int i = 0; i < source.episodes.size(); i++) {
            WatchHistoryItem media = cacheMedia(source, i);
            if (!VodCache.supportedAddress(media.episodeUrl) || TvBoxApp.get().vodCache().find(media) != null) continue;
            if (i == selectedEpisode) initial = candidates.size();
            candidates.add(media);
            labels.add(media.episodeTitle);
        }
        if (candidates.isEmpty()) {
            startActivity(new Intent(this, com.tvbox.android44.feature.cache.VodCacheActivity.class));
            return;
        }
        boolean[] checked = new boolean[candidates.size()];
        if (initial >= 0) checked[initial] = true;
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.TvDialog)
                .setTitle(R.string.cache_select_episodes)
                .setMultiChoiceItems(labels.toArray(new String[0]), checked, (d, index, value) -> checked[index] = value)
                .setNeutralButton(R.string.cache_select_all, null)
                .setPositiveButton(R.string.cache_confirm, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(ignored -> anchor.requestFocus());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            for (int i = 0; i < checked.length; i++) {
                checked[i] = true;
                dialog.getListView().setItemChecked(i, true);
            }
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            List<WatchHistoryItem> selected = new ArrayList<>();
            for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(candidates.get(i));
            if (selected.isEmpty()) {
                Toast.makeText(this, R.string.cache_choose_episode, Toast.LENGTH_SHORT).show();
                return;
            }
            TvBoxApp.get().vodCache().enqueue(selected);
            Toast.makeText(this, R.string.cache_added, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });
    }

    @Override protected void onStart() {
        super.onStart();
        TvBoxApp.get().vodCache().addListener(cacheListener);
        refreshCacheBadges();
    }

    @Override protected void onStop() {
        TvBoxApp.get().vodCache().removeListener(cacheListener);
        super.onStop();
    }

    private void playFromHistory() {
        WatchHistoryItem h = resumeHistory;
        if (h != null) {
            PlayerActivity.startForResultWithHistory(this, h, false);
        } else {
            playEpisode(0);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PlayerActivity.REQUEST_PLAYBACK && movie != null) {
            WatchHistoryItem returned = data == null ? null
                    : (WatchHistoryItem) data.getSerializableExtra(PlayerActivity.EXTRA_HISTORY_ITEM);
            if (resultCode == RESULT_OK && returned != null
                    && apiId.equals(returned.apiLineId) && movieId.equals(returned.movieId)) {
                resumeHistory = new WatchHistoryItem(returned);
                PlaybackSelection selection = PlaybackSelection.resolve(movie, returned, false);
                if (selection != null) {
                    selectedEpisode = selection.episodeIndex;
                    selectLine(selection.source.lineId, false);
                    continueBtn.setVisibility(View.VISIBLE);
                    continueBtn.setText(getString(R.string.continue_episode, selectedEpisode + 1));
                    updateEpisodeHeading();
                }
            }
            restoreEpisodeFocus();
        }
    }

    private void restoreEpisodeFocus() {
        if (selectedEpisode < 0) return;
        if (episodeFocusListener != null) episodesView.removeOnLayoutChangeListener(episodeFocusListener);
        final int target = selectedEpisode;
        final Runnable focus = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isActivityDestroyed() || selectedEpisode != target) return;
                RecyclerView.ViewHolder holder = episodesView.findViewHolderForAdapterPosition(HEADER_ITEMS + target);
                if (holder != null) {
                    holder.itemView.requestFocus();
                    if (episodeFocusListener != null) episodesView.removeOnLayoutChangeListener(episodeFocusListener);
                    episodeFocusListener = null;
                }
            }
        };
        episodeFocusListener = new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) { focus.run(); }
        };
        episodesView.addOnLayoutChangeListener(episodeFocusListener);
        episodesView.scrollToPosition(HEADER_ITEMS + target);
        episodesView.post(focus);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("line", selectedLineId);
        out.putInt("episode", selectedEpisode);
        out.putBundle("focus", PageFocusState.capture(findViewById(android.R.id.content)));
        out.putSerializable(PlayerActivity.EXTRA_HISTORY_ITEM, resumeHistory);
        out.putBoolean("fallbackOffered", fallbackOffered);
    }

    @Override
    protected void onDestroy() {
        if (episodeFocusListener != null) episodesView.removeOnLayoutChangeListener(episodeFocusListener);
        if (detailRequest != null) {
            detailRequest.cancel();
        }
        if (supplementHandle != null) {
            supplementHandle.cancel();
        }
        super.onDestroy();
    }
}
