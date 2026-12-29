package com.tvbox.android44.feature.player;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout;
import com.google.android.exoplayer2.ui.PlayerView;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.local.VodCache;
import com.tvbox.android44.data.repository.MovieRepository;
import com.tvbox.android44.data.repository.DetailSupplement;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.LineHealth;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.domain.model.PlayEpisode;
import com.tvbox.android44.domain.model.PlaySource;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.domain.playback.AutoSwitchPolicy;
import com.tvbox.android44.domain.playback.BufferJudger;
import com.tvbox.android44.domain.playback.PlaybackSelection;
import com.tvbox.android44.domain.playback.OutroSkipPolicy;
import com.tvbox.android44.feature.cache.VodCacheActivity;

import java.util.ArrayList;
import java.util.List;

/**
 * 点播播放器：
 * - HLS/MP4（OkHttp 数据源，API19 TLS 兼容）；FIT 比例；电视保持横屏。
 * - 播放/暂停、seek ±10s、上/下一集、倍速、自动下一集、手动/自动换线。
 * - 历史节流保存；音频焦点；屏幕常亮；离开释放全部资源。
 */
public class PlayerActivity extends BaseActivity implements Player.Listener {

    public static final String EXTRA_API_ID = "apiId";
    public static final String EXTRA_MOVIE_ID = "movieId";
    public static final String EXTRA_LINE_ID = "lineId";
    public static final String EXTRA_EPISODE = "episode";
    public static final String EXTRA_RESUME_POSITION = "resumePos";
    public static final String EXTRA_FALLBACK_URL = "fallbackUrl";
    public static final String EXTRA_HISTORY_ITEM = "historyItem";
    public static final String EXTRA_USE_LAST_URL = "useLastUrl";
    public static final int REQUEST_PLAYBACK = 2001;

    private static final int MSG_SAVE_HISTORY = 1;
    private static final int MSG_UPDATE_TIME = 2;
    private static final String STATE_INTRO_PENDING = "introPending";
    private static final int[] PICTURE_LABELS = {
            R.string.player_picture_fit, R.string.player_picture_zoom, R.string.player_picture_fill
    };
    private static final int[] RESIZE_MODES = {
            AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL
    };
    private static final int[] DECODER_LABELS = {
            R.string.settings_decoder_auto, R.string.settings_decoder_hardware,
            R.string.settings_decoder_software
    };

    public static void startForResult(android.app.Activity from, String apiId, String movieId,
                                      String lineId, int episodeIndex) {
        Intent i = new Intent(from, PlayerActivity.class);
        i.putExtra(EXTRA_API_ID, apiId);
        i.putExtra(EXTRA_MOVIE_ID, movieId);
        i.putExtra(EXTRA_LINE_ID, lineId);
        i.putExtra(EXTRA_EPISODE, episodeIndex);
        from.startActivityForResult(i, REQUEST_PLAYBACK);
    }

    public static void startForResultWithHistory(android.app.Activity from, String apiId,
                                                  String movieId, String lineId, int episodeIndex,
                                                  long resumePosition, String fallbackUrl,
                                                  String episodeTitle) {
        WatchHistoryItem saved = new WatchHistoryItem();
        saved.apiLineId = apiId; saved.movieId = movieId; saved.lineId = lineId;
        saved.episodeIndex = episodeIndex; saved.position = resumePosition;
        saved.episodeUrl = fallbackUrl; saved.episodeTitle = episodeTitle;
        startForResultWithHistory(from, saved, false);
    }

    public static void startForResultWithHistory(android.app.Activity from, WatchHistoryItem saved, boolean useLastUrl) {
        Intent intent = new Intent(from, PlayerActivity.class);
        intent.putExtra(EXTRA_API_ID, saved.apiLineId);
        intent.putExtra(EXTRA_MOVIE_ID, saved.movieId);
        intent.putExtra(EXTRA_LINE_ID, saved.lineId);
        intent.putExtra(EXTRA_EPISODE, saved.episodeIndex);
        intent.putExtra(EXTRA_RESUME_POSITION, saved.position);
        intent.putExtra(EXTRA_FALLBACK_URL, saved.episodeUrl);
        intent.putExtra(EXTRA_HISTORY_ITEM, new WatchHistoryItem(saved));
        intent.putExtra(EXTRA_USE_LAST_URL, useLastUrl);
        from.startActivityForResult(intent, REQUEST_PLAYBACK);
    }

    public static void playCached(android.app.Activity from, WatchHistoryItem media) {
        WatchHistoryItem saved = new WatchHistoryItem(media);
        WatchHistoryItem previous = TvBoxApp.get().history().find(media.apiLineId, media.movieId);
        if (previous != null && VodCache.id(previous).equals(VodCache.id(media))) {
            saved.position = previous.position;
            saved.duration = previous.duration;
        }
        startForResultWithHistory(from, saved, true);
    }

    private PlayerView playerView;
    private ExoPlayer player;
    private PlayerControllerView controller;
    private TextView playbackClock;
    private android.widget.ProgressBar playbackProgress;
    private boolean showPlaybackClock;
    private boolean showPlaybackProgress;
    private long lastClockMinute = Long.MIN_VALUE;
    private final java.text.SimpleDateFormat clockFormat =
            new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA);
    private PlayerOptionsDialog optionsDialog;
    private boolean introPending;
    private boolean outroSkipIssued;
    private int outroSeconds;
    private int introSeconds;
    private ProgressBar buffering;
    private TextView hint;
    private View errorOverlay;
    private TextView errorText;

    private String apiId;
    private String movieId;
    private String lineId;
    private int episodeIndex;
    private long resumePosition;
    private String fallbackUrl;
    private WatchHistoryItem resumeHistory;
    private boolean historyPlayback;
    private DetailSupplement.Handle resumeSearch;
    private boolean resumeSearchFinished;
    private boolean waitingForResume;
    private boolean resumePlayWhenReady = true;
    private WatchHistoryItem recoveryTarget;
    private VodMediaSources mediaSources;
    private boolean mediaHls;
    private boolean mediaFallbackUsed;
    private boolean stopped;
    private boolean usingLastUrl;
    private boolean resumeWhenVisible = true;
    private boolean restoringSession;

    private Movie movie;
    private PlaySource currentSource;
    private PlayEpisode currentEpisode;

    private MovieRepository.Request detailRequest;
    private final List<String> triedLines = new ArrayList<String>();
    private BufferJudger judger;
    private boolean readyRecorded;
    private static final String STATE_SPEED_INDEX = "speed_index";
    private int speedIndex = 2; // 1.0x
    private boolean lastLineFailed;
    private AudioManager audioManager;
    private AudioManager.OnAudioFocusChangeListener audioFocusListener;
    private final BecomingNoisyReceiver noisyReceiver = new BecomingNoisyReceiver();
    private boolean noisyRegistered;
    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == MSG_SAVE_HISTORY) {
                saveHistory();
                scheduleHistorySave();
            } else if (msg.what == MSG_UPDATE_TIME) {
                updateUiTime();
                pollBuffering();
                if (!stopped && player != null) sendEmptyMessageDelayed(MSG_UPDATE_TIME, 500);
            }
        }
    };
    private long seekTargetFromDrag = -1;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);
        apiId = getIntent().getStringExtra(EXTRA_API_ID);
        movieId = getIntent().getStringExtra(EXTRA_MOVIE_ID);
        lineId = getIntent().getStringExtra(EXTRA_LINE_ID);
        episodeIndex = getIntent().getIntExtra(EXTRA_EPISODE, 0);
        resumePosition = getIntent().getLongExtra(EXTRA_RESUME_POSITION, 0);
        fallbackUrl = getIntent().getStringExtra(EXTRA_FALLBACK_URL);
        resumeHistory = (WatchHistoryItem) getIntent().getSerializableExtra(EXTRA_HISTORY_ITEM);
        historyPlayback = resumeHistory != null;
        if (savedInstanceState != null) {
            restoringSession = true;
            int restoredSpeed = savedInstanceState.getInt(STATE_SPEED_INDEX, speedIndex);
            if (restoredSpeed >= 0 && restoredSpeed < AppConstants.SPEED_SEQUENCE.length) {
                speedIndex = restoredSpeed;
            }
            WatchHistoryItem snapshot = (WatchHistoryItem) savedInstanceState.getSerializable(EXTRA_HISTORY_ITEM);
            if (snapshot != null) {
                resumeHistory = snapshot;
                lineId = resumeHistory.lineId; episodeIndex = resumeHistory.episodeIndex;
                resumePosition = resumeHistory.position;
                fallbackUrl = resumeHistory.episodeUrl;
            }
        }

        introPending = savedInstanceState == null ? resumeHistory == null && resumePosition == 0
                : savedInstanceState.getBoolean(STATE_INTRO_PENDING);

        playerView = findViewById(R.id.player_view);
        playbackClock = findViewById(R.id.player_clock);
        playbackProgress = findViewById(R.id.player_full_width_progress);
        showPlaybackClock = TvBoxApp.get().settings().showPlaybackClock();
        showPlaybackProgress = TvBoxApp.get().settings().showPlaybackProgress();
        clockFormat.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        applyPictureMode(TvBoxApp.get().settings().pictureMode());
        buffering = findViewById(R.id.player_buffering);
        hint = findViewById(R.id.player_hint);
        errorOverlay = findViewById(R.id.player_error);
        errorText = findViewById(R.id.player_error_text);
        playerView.setUseController(false);
        playerView.requestFocus();

        TextView touchBack = findViewById(R.id.player_touch_back);
        TvUi.leadingIcon(touchBack, R.drawable.tv_ic_back);
        touchBack.setOnClickListener(view -> finish());
        controller = new PlayerControllerView(findViewById(R.id.player_controller), new PlayerControllerView.Listener() {
            @Override
            public void onTogglePlay() {
                togglePlayPause();
            }

            @Override
            public void onPrevEpisode() {
                switchEpisode(episodeIndex - 1);
            }

            @Override
            public void onNextEpisode() {
                switchEpisode(episodeIndex + 1);
            }

            @Override
            public void onCycleSpeed() {
                cycleSpeed();
            }

            @Override
            public void onOpenSettings() {
                openPlaybackOptions();
            }

            @Override
            public void onSeekTo(int progressPercent) {
                if (player != null && player.getDuration() > 0) {
                    introPending = false;
                    judger.onSeekPerformed();
                    player.seekTo(player.getDuration() * progressPercent / 1000);
                }
            }
        }, TvBoxApp.get().settings().showShortcutHints());
        controller.setOnVisibilityChanged(this::renderPlaybackOverlays);

        new PlayerGestureHelper(this, new PlayerGestureHelper.Callback() {
            @Override
            public void onSingleTap() {
                if (controller.isShown()) {
                    controller.hide();
                } else {
                    controller.show();
                    controller.focusPlayToggle();
                }
            }

            @Override
            public void onDoubleTapLeft() {
                seekBy(-AppConstants.SEEK_STEP_MS);
            }

            @Override
            public void onDoubleTapCenter() {
                togglePlayPause();
            }

            @Override
            public void onDoubleTapRight() {
                seekBy(AppConstants.SEEK_STEP_MS);
            }

            @Override
            public void onLongPressSpeed() {
                if (player != null) {
                    player.setPlaybackParameters(new PlaybackParameters(2.0f));
                    showHint(getString(R.string.player_double_speed));
                }
            }

            @Override
            public void onLongPressUp() {
                applySpeed();
                hideHint();
            }

            @Override
            public void onHorizontalDrag(float deltaPx) {
                if (player == null) {
                    return;
                }
                long duration = player.getDuration();
                if (duration <= 0) {
                    return;
                }
                long pos = player.getCurrentPosition();
                long deltaMs = (long) (deltaPx * 600);
                seekTargetFromDrag = Math.max(0, Math.min(pos + deltaMs, duration));
                showHint(getString(R.string.player_seek_to, PlayerControllerView.formatTime(seekTargetFromDrag)));
            }

            @Override
            public void onHorizontalDragEnd() {
                if (seekTargetFromDrag >= 0 && player != null) {
                    introPending = false;
                    judger.onSeekPerformed();
                    player.seekTo(seekTargetFromDrag);
                    hideHint();
                }
                seekTargetFromDrag = -1;
            }

            @Override
            public void onVerticalDrag(boolean leftHalf, float deltaPx) {
                if (audioManager == null) {
                    audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                }
                int delta = (int) (-deltaPx / 8f);
                if (leftHalf) {
                    float cur = getWindow().getAttributes().screenBrightness;
                    if (cur < 0) {
                        cur = 0.5f;
                    }
                    float next = Math.max(0.05f, Math.min(1f, cur + delta / 200f));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = next;
                    getWindow().setAttributes(lp);
                    showHint(getString(R.string.player_brightness, (int) (next * 100)));
                } else {
                    int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                    int next = Math.max(0, Math.min(max, cur + delta / 20));
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
                    showHint(getString(R.string.player_volume, next, max));
                }
            }
        }).bind(playerView);

        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        SettingsRepository playbackSettings = TvBoxApp.get().settings();
        judger = new BufferJudger(BufferJudger.Mode.VOD, this::playbackTime,
                playbackSettings.vodStartupWaitSeconds() * 1000L,
                playbackSettings.vodBufferWaitSeconds() * 1000L);

        findViewById(R.id.player_error_retry).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { retryPlayback(); }
        });
        findViewById(R.id.player_error_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        if (getIntent().getBooleanExtra(EXTRA_USE_LAST_URL, false) || hasCompletedCache(resumeHistory)) tryFallbackUrl();
        else TvBoxApp.get().sourceCatalog().whenCacheLoaded(() -> {
            if (!isFinishing() && !isActivityDestroyed()) loadDetailAndPlay(historyPlayback);
        });
    }

    protected long playbackTime() { return android.os.SystemClock.elapsedRealtime(); }

    // ===== 数据与创建 =====

    private void retryPlayback() {
        errorOverlay.setVisibility(View.GONE);
        triedLines.clear();
        if (!historyPlayback && currentEpisode != null) {
            startPlayback();
            return;
        }
        if (historyPlayback) {
            WatchHistoryItem retry = recoveryTarget;
            if (retry == null) {
                retry = currentEpisode == null ? new WatchHistoryItem(resumeHistory) : buildHistoryItem();
                if (!readyRecorded) retry.position = Math.max(resumePosition, retry.position);
            }
            saveHistory();
            cancelResumeSearch();
            resumeHistory = retry;
            resumePosition = retry.position;
            fallbackUrl = retry.episodeUrl;
            lineId = retry.lineId;
            episodeIndex = retry.episodeIndex;
            restoringSession = true;
        }
        releasePlayer();
        currentSource = null;
        currentEpisode = null;
        movie = null;
        usingLastUrl = false;
        readyRecorded = false;
        if (hasCompletedCache(resumeHistory)) tryFallbackUrl();
        else loadDetailAndPlay(true);
    }

    private boolean hasCompletedCache(WatchHistoryItem item) {
        if (item == null || !VodCache.supportedAddress(item.episodeUrl)) return false;
        VodCache.Task task = TvBoxApp.get().vodCache().find(item);
        return task != null && task.state == VodCache.State.COMPLETE;
    }

    private void loadDetailAndPlay(boolean refresh) {
        buffering.setVisibility(View.VISIBLE);
        if (detailRequest != null) detailRequest.cancel();
        ApiLine api = TvBoxApp.get().settings().findEnabledApi(apiId);
        if (api == null) {
            if (resumeHistory != null) tryFallbackUrl();
            else showError(getString(R.string.source_unavailable_search));
            return;
        }
        detailRequest = TvBoxApp.get().movies().fetchDetail(api, movieId, refresh,
                new MovieRepository.Callback<Movie>() {
                    @Override
                    public void onResult(Result<Movie> result) {
                        if (isFinishing() || isActivityDestroyed() || result.isCancelled()) {
                            return;
                        }
                        if (result.isSuccess() && result.data() != null) {
                            movie = playbackCopy(result.data());
                            if (historyPlayback && resumeHistory.movieName != null
                                    && !resumeHistory.movieName.trim().isEmpty()
                                    && !DetailSupplement.sameResumeMovie(historyMovie(resumeHistory), movie)) {
                                movie = null;
                                tryFallbackUrl();
                            } else {
                                resolveLineAndEpisode();
                            }
                        } else {
                            tryFallbackUrl();
                        }
                    }
                });
    }

    private void tryFallbackUrl() {
        // 历史恢复：详情取不到时短期尝试旧地址（提示用户）
        if (fallbackUrl != null && okhttp3.HttpUrl.parse(fallbackUrl) != null
                && (hasCompletedCache(resumeHistory) || canUseOnlineLine(lineId, apiId))) {
            usingLastUrl = true;
            if (lineId == null || lineId.isEmpty()) lineId = "history";
            showHint(getString(hasCompletedCache(resumeHistory) ? R.string.cache_offline_hint : R.string.player_fallback_hint));
            Movie previousDetail = movie;
            movie = resumeHistory == null
                    ? new Movie(movieId, apiId, "", getString(R.string.history_playback))
                    : historyMovie(resumeHistory);
            if (previousDetail != null && (movie.year == null || movie.year.isEmpty())) {
                movie.year = previousDetail.year;
            }
            if (resumeHistory != null) {
                if (resumeHistory.duration > 0 && resumePosition >= resumeHistory.duration * AppConstants.HISTORY_END_RESTART_RATIO) resumePosition = 0;
            }
            currentSource = new PlaySource(lineId, resumeHistory == null ? getString(R.string.history_line) : resumeHistory.lineName,
                    resumeHistory == null ? getString(R.string.history_playback) : resumeHistory.apiLineName);
            // A one-item temporary playlist has no valid previous/next episode.
            currentEpisode = new PlayEpisode(0, resumeHistory == null ? getString(R.string.history_episode) : resumeHistory.episodeTitle, fallbackUrl);
            currentSource.episodes.add(currentEpisode);
            movie.playSources.add(currentSource);
            episodeIndex = 0;
            startPlayback();
        } else if (historyPlayback) {
            recoverHistory();
        } else {
            showError(getString(R.string.source_unavailable_search));
        }
    }

    private Movie historyMovie(WatchHistoryItem item) {
        Movie result = new Movie(movieId, apiId, item.apiLineName,
                item.movieName == null ? getString(R.string.history_playback) : item.movieName);
        result.year = item.movieYear;
        result.posterUrl = item.posterUrl;
        result.typeName = item.typeName;
        result.remarks = item.remarks;
        return result;
    }

    private static Movie playbackCopy(Movie source) {
        Movie result = new Movie(source.id, source.apiLineId, source.apiLineName, source.name);
        result.year = source.year;
        result.typeName = source.typeName;
        result.remarks = source.remarks;
        result.posterUrl = source.posterUrl;
        for (PlaySource line : source.playSources) {
            if (canUseOnlineLine(line.lineId, source.apiLineId)) result.playSources.add(line);
        }
        result.availableSourceIds.addAll(source.availableSourceIds);
        return result;
    }

    private void resolveLineAndEpisode() {
        WatchHistoryItem selection = resumeHistory;
        if (selection == null) {
            selection = new WatchHistoryItem();
            selection.lineId = lineId; selection.episodeIndex = episodeIndex;
            selection.position = resumePosition;
        }
        PlaybackSelection resolved = historyPlayback
                ? PlaybackSelection.resume(movie, selection, triedLines, !restoringSession,
                        TvBoxApp.get().settings().autoLineSwitch())
                : PlaybackSelection.resolve(movie, selection, resumeHistory != null && !restoringSession);
        if (resolved == null) {
            if (historyPlayback) tryFallbackUrl();
            else showError("没有可播放的线路");
            return;
        }
        playSelection(resolved, true);
    }

    private void playSelection(PlaybackSelection selection, boolean playWhenReady) {
        currentSource = selection.source;
        lineId = currentSource.lineId;
        episodeIndex = selection.episodeIndex;
        resumePosition = selection.position;
        currentEpisode = currentSource.episodes.get(episodeIndex);
        usingLastUrl = false;
        errorOverlay.setVisibility(View.GONE);
        startPlayback(playWhenReady);
    }

    private void recoverHistory() {
        if (stopped || isFinishing() || isActivityDestroyed()) return;
        if (TvBoxApp.get().settings().allApis().isEmpty()) {
            cancelResumeSearch();
            showError(getString(R.string.source_none_enabled_hint));
            return;
        }
        if (!TvBoxApp.get().settings().autoLineSwitch()) {
            cancelResumeSearch();
            showError(getString(R.string.player_resume_not_found));
            return;
        }
        if (recoveryTarget == null) {
            recoveryTarget = currentEpisode == null ? new WatchHistoryItem(resumeHistory) : buildHistoryItem();
            if (currentEpisode != null && !readyRecorded) {
                recoveryTarget.position = Math.max(resumePosition, recoveryTarget.position);
            }
            resumePlayWhenReady = player == null ? resumeWhenVisible : player.getPlayWhenReady();
        }
        if (movie == null) movie = historyMovie(recoveryTarget);
        waitingForResume = true;
        if (tryResumeAlternative()) return;
        saveHistory();
        releasePlayer();
        readyRecorded = false;
        if (resumeSearchFinished) {
            waitingForResume = false;
            showError(getString(R.string.player_resume_not_found));
        } else {
            showHint(getString(R.string.player_resume_searching));
            buffering.setVisibility(View.VISIBLE);
            if (resumeSearch == null) startResumeSearch();
        }
    }

    private void startResumeSearch() {
        if (recoveryTarget.movieName == null || recoveryTarget.movieName.trim().isEmpty()) {
            resumeSearchFinished = true;
            waitingForResume = false;
            showError(getString(R.string.player_resume_not_found));
            return;
        }
        resumeSearch = TvBoxApp.get().supplement().startForResume(movie, recoveryTarget,
                new DetailSupplement.Listener() {
                    @Override public void onLineAppended(Movie detail, int count) {
                        if (waitingForResume && !stopped) tryResumeAlternative();
                    }

                    @Override public void onProgress(int completed, int total) { }

                    @Override public void onDone() {
                        resumeSearch = null;
                        resumeSearchFinished = true;
                        if (waitingForResume && !stopped) {
                            waitingForResume = false;
                            showError(getString(R.string.player_resume_not_found));
                        }
                    }
                });
    }

    private boolean tryResumeAlternative() {
        PlaybackSelection selection = PlaybackSelection.resume(movie, recoveryTarget, triedLines, false);
        if (selection == null) return false;
        waitingForResume = false;
        showHint(getString(R.string.player_resume_switched, selection.source.sourceName));
        playSelection(selection, resumePlayWhenReady);
        return true;
    }

    private void cancelResumeSearch() {
        if (resumeSearch != null) resumeSearch.cancel();
        resumeSearch = null;
        resumeSearchFinished = false;
        waitingForResume = false;
        recoveryTarget = null;
    }

    private PlaySource findSource(String id) {
        for (PlaySource ps : movie.playSources) {
            if (ps.lineId.equals(id)) {
                return ps;
            }
        }
        return null;
    }

    private static boolean canUseOnlineLine(String lineId, String apiId) {
        SettingsRepository settings = TvBoxApp.get().settings();
        if (settings.useDefaultApis()) return true;
        int separator = lineId == null ? -1 : lineId.indexOf('|');
        String owner = separator > 0 ? lineId.substring(0, separator) : apiId;
        return settings.findEnabledApi(owner) != null;
    }

    private void startPlayback() {
        startPlayback(true);
    }

    private void startPlayback(boolean playWhenReady) {
        boolean controllerWasShown = controller.isShown();
        releasePlayer();
        if (currentEpisode == null) {
            showError("播放地址无效");
            return;
        }
        if (stopped) return;
        outroSkipIssued = false;
        TvBoxApp.get().settings().migrateIntroSkip(apiId, movieId, movie.name, skipYear());
        introSeconds = skipSeconds(false);
        outroSeconds = skipSeconds(true);
        WatchHistoryItem cacheMedia = buildHistoryItem();
        VodCache cache = TvBoxApp.get().vodCache();
        VodCache.Task cached = cache.find(cacheMedia);
        DataSource.Factory network = buildDataSourceFactory();
        mediaSources = new VodMediaSources(cache.playbackFactory(cacheMedia, network, false),
                cache.playbackFactory(cacheMedia, network, true), TvBoxApp.get().settings().vodAdSkip());
        mediaHls = cached != null && cached.state == VodCache.State.COMPLETE
                ? cached.hls : VodMediaSources.isHls(currentEpisode.url);
        mediaFallbackUsed = false;
        readyRecorded = false;
        judger.reset();
        judger.onPaused(!playWhenReady);
        player = createPlayer();
        player.addListener(this);
        playerView.setPlayer(player);

        MediaSource mediaSource = mediaSources.create(currentEpisode.url, mediaHls);
        player.setMediaSource(mediaSource, resumePosition > 0 ? resumePosition : 0);
        controller.setPlaying(false);
        controller.setPlayIntent(playWhenReady);
        player.setPlayWhenReady(playWhenReady);
        player.prepare();
        applySpeed();
        requestAudioFocus();
        registerNoisy();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        buffering.setVisibility(View.VISIBLE);
        int displayEpisode = usingLastUrl && resumeHistory != null ? resumeHistory.episodeIndex : episodeIndex;
        controller.setTitles(getString(R.string.tv_player_title, movie.name, displayEpisode + 1),
                getString(R.string.tv_player_line, currentSource.sourceName));
        updateIntroLabel();
        if (optionsDialog == null) {
            controller.show();
            if (controllerWasShown) controller.focusCurrentControl();
            else controller.focusPlayToggle();
        }
        handler.removeMessages(MSG_UPDATE_TIME);
        handler.sendEmptyMessage(MSG_UPDATE_TIME);
    }

    private DataSource.Factory buildDataSourceFactory() {
        OkHttpDataSource.Factory base = new OkHttpDataSource.Factory(
                HttpClients.client(), HttpClients.DEFAULT_UA);
        return new DefaultDataSourceFactory(this, base);
    }

    protected ExoPlayer createPlayer() {
        return new SimpleExoPlayer.Builder(this, VideoDecoderPreference.fromStorage(
                TvBoxApp.get().settings().videoDecoderPreference()).renderers(this))
                .setTrackSelector(new DefaultTrackSelector(this)).build();
    }

    private void pollBuffering() {
        if (player == null || stopped || errorOverlay.getVisibility() == View.VISIBLE) return;
        judger.onPaused(!player.getPlayWhenReady());
        if (player.getPlaybackState() == Player.STATE_BUFFERING) onBufferingChanged(true);
    }

    // ===== 播放器事件 =====

    @Override
    public void onPlaybackStateChanged(int state) {
        if (player == null) {
            return;
        }
        switch (state) {
            case Player.STATE_READY:
                judger.onReady();
                buffering.setVisibility(View.GONE);
                if (!readyRecorded) {
                    readyRecorded = true;
                    if (!waitingForResume) recoveryTarget = null;
                    applyIntroOnce();
                    recordSuccessOnce();
                    scheduleHistorySave();
                    if (resumePosition > 0) {
                        showHint(getString(R.string.player_resume_hint, PlayerControllerView.formatTime(resumePosition)));
                        resumePosition = 0;
                    }
                }
                break;
            case Player.STATE_BUFFERING:
                buffering.setVisibility(View.VISIBLE);
                judger.onPaused(!player.getPlayWhenReady());
                onBufferingChanged(true);
                break;
            case Player.STATE_IDLE:
                buffering.setVisibility(View.GONE);
                judger.reset();
                break;
            case Player.STATE_ENDED:
                buffering.setVisibility(View.GONE);
                judger.reset();
                if (historyPlayback && !readyRecorded) {
                    if (TvBoxApp.get().settings().autoLineSwitch()) {
                        autoSwitchLine(getString(R.string.player_resume_searching));
                    } else {
                        showError(getString(R.string.player_resume_not_found));
                    }
                } else {
                    onEpisodeEnded();
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        controller.setPlaying(isPlaying);
        if (isPlaying) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
        controller.setPlayIntent(playWhenReady);
        judger.onPaused(!playWhenReady);
        if (!playWhenReady) saveHistory();
    }

    private void onBufferingChanged(boolean nowBuffering) {
        BufferJudger.Verdict v = judger.onBufferingChanged(nowBuffering);
        if (v != BufferJudger.Verdict.NONE) {
            handleBufferVerdict(v);
        }
    }

    private void handleBufferVerdict(BufferJudger.Verdict verdict) {
        recordSlowForCurrentLine();
        if (TvBoxApp.get().settings().autoLineSwitch()) {
            autoSwitchLine("当前线路卡顿（" + verdictName(verdict) + "），已自动换线");
        } else {
            showHint(getString(R.string.player_slow_hint));
        }
    }

    private static String verdictName(BufferJudger.Verdict v) {
        switch (v) {
            case STARTUP:
                return "首次加载超时";
            case CONTINUOUS:
                return "连续缓冲";
            case FREQUENT:
                return "频繁缓冲";
            case CUMULATIVE:
                return "累计缓冲";
            default:
                return "播放停滞";
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        if (player == null || stopped) return;
        if (currentEpisode != null && hasCompletedCache(buildHistoryItem())) {
            showError("离线缓存无法播放，请在缓存管理中重新下载");
            return;
        }
        if (!mediaFallbackUsed && mediaSources.shouldFallback(error, mediaHls)) {
            mediaFallbackUsed = true;
            mediaHls = !mediaHls;
            long position = Math.max(0, Math.max(resumePosition, player.getCurrentPosition()));
            judger.reset();
            player.setMediaSource(mediaSources.create(currentEpisode.url, mediaHls), position);
            player.prepare();
            showHint(getString(R.string.media_type_retry));
            return;
        }
        buffering.setVisibility(View.GONE);
        recordFailForCurrentLine();
        if (TvBoxApp.get().settings().autoLineSwitch()) {
            autoSwitchLine("当前线路播放失败，已自动换线");
        } else {
            showError("播放失败，可重试或返回详情手动换线");
        }
    }

    // ===== 换线/换集 =====

    private void autoSwitchLine(String message) {
        if (movie == null || currentSource == null) {
            showError("播放失败");
            return;
        }
        if (!triedLines.contains(lineId)) {
            triedLines.add(lineId);
        }
        final long now = System.currentTimeMillis();
        List<PlaySource> matchingLines = new ArrayList<>();
        for (PlaySource source : movie.playSources) {
            if (canUseOnlineLine(source.lineId, movie.apiLineId) && matchingEpisodeIndex(source) >= 0) {
                matchingLines.add(source);
            }
        }
        PlaySource next = AutoSwitchPolicy.pickNext(matchingLines, lineId, triedLines,
                new AutoSwitchPolicy.HealthLookup() {
                    @Override
                    public LineHealth lookup(String id) {
                        return TvBoxApp.get().health().get(healthKey(id));
                    }
                }, now, -1);
        if (next == null) {
            if (historyPlayback) recoverHistory();
            else showError(getString(R.string.player_no_matching_line));
            return;
        }
        switchToLine(next, message);
    }

    private int matchingEpisodeIndex(PlaySource source) {
        if (currentEpisode == null) return -1;
        if (historyPlayback) {
            WatchHistoryItem episode = new WatchHistoryItem();
            episode.episodeTitle = currentEpisode.title;
            episode.episodeUrl = currentEpisode.url;
            return PlaybackSelection.matchingResumeEpisode(source, episode);
        }
        String url = currentEpisode.url;
        String title = currentEpisode.title == null ? "" : currentEpisode.title.trim();
        int titleMatch = -1;
        int titleMatches = 0;
        for (int i = 0; i < source.episodes.size(); i++) {
            PlayEpisode candidate = source.episodes.get(i);
            if (url != null && !url.isEmpty() && url.equals(candidate.url)) return i;
            if (!title.isEmpty() && candidate.title != null && title.equals(candidate.title.trim())) {
                titleMatch = i;
                titleMatches++;
            }
        }
        if (titleMatches != 1 || currentSource == null) return -1;
        int originalTitleMatches = 0;
        for (PlayEpisode episode : currentSource.episodes) {
            if (episode.title != null && title.equals(episode.title.trim())) originalTitleMatches++;
        }
        return originalTitleMatches == 1 ? titleMatch : -1;
    }

    private void switchToLine(PlaySource next, String message) {
        if (next.episodes.isEmpty()) { showHint(getString(R.string.line_no_episodes)); return; }
        boolean playWhenReady = player == null ? resumeWhenVisible : player.getPlayWhenReady();
        long position = player == null ? resumePosition : Math.max(resumePosition, player.getCurrentPosition());
        int matchedIndex = matchingEpisodeIndex(next);
        saveHistory();
        lineId = next.lineId;
        currentSource = next;
        usingLastUrl = false;
        episodeIndex = matchedIndex >= 0 ? matchedIndex : Math.max(0, Math.min(episodeIndex, next.episodes.size() - 1));
        currentEpisode = next.episodes.get(episodeIndex);
        resumePosition = matchedIndex >= 0 ? Math.max(0, position) : 0;
        triedLines.add(next.lineId);
        startPlayback(playWhenReady);
        showHint(matchedIndex >= 0 ? message : getString(R.string.player_line_episode_unmatched,
                next.sourceName + "·" + next.lineName, currentEpisode.title));
    }

    private void applyIntroOnce() {
        if (!introPending) return;
        introPending = false;
        long skipTo = introSeconds * 1000L;
        if (skipTo > 0 && player.isCurrentWindowSeekable()
                && player.getDuration() > skipTo && player.getCurrentPosition() < skipTo) {
            judger.onSeekPerformed();
            player.seekTo(skipTo);
            showHint(getString(R.string.player_intro_skipped, PlayerControllerView.formatTime(skipTo)));
        }
    }

    private void switchEpisode(int newIndex) {
        if (currentSource == null) {
            return;
        }
        if (newIndex < 0) {
            showHint(getString(R.string.player_first_episode));
            return;
        }
        if (newIndex >= currentSource.episodes.size()) {
            showHint(getString(R.string.player_last_episode));
            return;
        }
        if (player == null || player.getPlaybackState() != Player.STATE_ENDED) saveHistory();
        cancelResumeSearch();
        episodeIndex = newIndex;
        currentEpisode = currentSource.episodes.get(newIndex);
        resumePosition = 0;
        introPending = true;
        triedLines.clear();
        startPlayback();
    }

    private void onEpisodeEnded() {
        // 片尾自然结束：进入下一集
        if (currentSource != null && episodeIndex + 1 < currentSource.episodes.size()) {
            saveHistoryForEnded();
            switchEpisode(episodeIndex + 1);
        } else {
            saveHistoryForEnded();
            showHint(getString(R.string.player_finished));
            controller.show();
        }
    }

    private void applyPictureMode(int mode) {
        playerView.setResizeMode(RESIZE_MODES[mode]);
    }

    private void openPlaybackOptions() {
        if (movie == null || currentSource == null || optionsDialog != null) return;
        PlayerOptionsDialog dialog = new PlayerOptionsDialog(this);
        optionsDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (optionsDialog != dialog) return;
            optionsDialog = null;
            if (!stopped && !isFinishing() && errorOverlay.getVisibility() != View.VISIBLE) {
                controller.show();
                controller.focusSettings();
            }
        });
        controller.hide();
        showPlaybackOptions(dialog, 0);
        dialog.show();
    }

    private void updateIntroLabel() {
        int seconds = skipSeconds(false);
        controller.setIntroLabel(getString(R.string.tv_player_intro, PlayerOptionsDialog.introLabel(this, seconds)));
    }

    private String skipYear() {
        if (movie == null) return "";
        String year = SettingsRepository.normalizeSkipYear(movie.year);
        if (year.isEmpty() && resumeHistory != null
                && SettingsRepository.normalizeSkipTitle(movie.name)
                .equals(SettingsRepository.normalizeSkipTitle(resumeHistory.movieName))) {
            return SettingsRepository.normalizeSkipYear(resumeHistory.movieYear);
        }
        return year;
    }

    private int skipSeconds(boolean outro) {
        return TvBoxApp.get().settings().playbackSkipSeconds(outro, apiId, movieId,
                movie == null ? null : movie.name, skipYear());
    }

    private PlayerOptionsDialog.Option skipOption(PlayerOptionsDialog dialog, boolean outro, int row) {
        int current = skipSeconds(outro);
        return new PlayerOptionsDialog.Option(getText(outro ? R.string.player_outro : R.string.player_intro),
                PlayerOptionsDialog.introLabel(this, current),
                () -> dialog.editSkip(outro, current, seconds -> {
                    TvBoxApp.get().settings().setPlaybackSkipSeconds(outro, apiId, movieId, movie.name, skipYear(), seconds);
                    if (outro) outroSeconds = skipSeconds(true);
                    else {
                        introSeconds = skipSeconds(false);
                        updateIntroLabel();
                    }
                    showPlaybackOptions(dialog, row);
                }, () -> showPlaybackOptions(dialog, row)));
    }

    private void showPlaybackOptions(PlayerOptionsDialog dialog, int selected) {
        SettingsRepository settings = TvBoxApp.get().settings();
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.player_picture),
                getText(PICTURE_LABELS[settings.pictureMode()]), () -> showPictureOptions(dialog)));
        rows.add(skipOption(dialog, false, 1));
        rows.add(skipOption(dialog, true, 2));
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.player_episodes),
                currentEpisode.title, () -> showEpisodeOptions(dialog)));
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.player_lines),
                lineLabel(currentSource), () -> showLineOptions(dialog)));
        VideoDecoderPreference decoder = VideoDecoderPreference.fromStorage(settings.videoDecoderPreference());
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.settings_decoder_mode),
                getText(DECODER_LABELS[decoder.ordinal()]), () -> showDecoderOptions(dialog)));
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.cache_playback_speed),
                speedLabel(speedIndex), () -> showSpeedOptions(dialog)));
        VodCache cache = TvBoxApp.get().vodCache();
        WatchHistoryItem media = currentEpisode == null ? null : buildHistoryItem();
        VodCache.Task task = media == null ? null : cache.find(media);
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.cache_current),
                task == null ? getText(R.string.cache_download_now) : task.state == VodCache.State.COMPLETE
                        ? getText(R.string.cache_complete) : getText(R.string.cache_manager), () -> {
            if (media == null || !VodCache.supportedAddress(media.episodeUrl)) {
                showHint(getString(R.string.cache_no_address));
                return;
            }
            if (task == null) {
                cache.enqueue(java.util.Collections.singletonList(media));
                showPlaybackOptions(dialog, 7);
                showHint(getString(R.string.cache_added));
            } else {
                dialog.dismiss();
                startActivity(new Intent(this, VodCacheActivity.class));
            }
        }));
        rows.add(new PlayerOptionsDialog.Option(getText(R.string.cache_manager), null, () -> {
            dialog.dismiss();
            startActivity(new Intent(this, VodCacheActivity.class));
        }));
        dialog.showPage(getText(R.string.player_settings_title), rows, selected, null);
    }

    private void showDecoderOptions(PlayerOptionsDialog dialog) {
        SettingsRepository settings = TvBoxApp.get().settings();
        VideoDecoderPreference current = VideoDecoderPreference.fromStorage(settings.videoDecoderPreference());
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        for (VideoDecoderPreference mode : VideoDecoderPreference.values()) {
            rows.add(new PlayerOptionsDialog.Option(getText(DECODER_LABELS[mode.ordinal()]),
                    currentOption(current == mode), () -> {
                if (current != mode) {
                    settings.setVideoDecoderPreference(mode.name());
                    boolean playing = player == null || player.getPlayWhenReady();
                    if (player != null) resumePosition = Math.max(0, player.getCurrentPosition());
                    startPlayback(playing);
                }
                showPlaybackOptions(dialog, 5);
            }));
        }
        dialog.showPage(getText(R.string.settings_decoder_mode), rows, current.ordinal(),
                () -> showPlaybackOptions(dialog, 5));
    }

    private String speedLabel(int index) {
        return String.format(java.util.Locale.US, "%.2fx", AppConstants.SPEED_SEQUENCE[index]);
    }

    private void showSpeedOptions(PlayerOptionsDialog dialog) {
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        for (int i = 0; i < AppConstants.SPEED_SEQUENCE.length; i++) {
            final int choice = i;
            rows.add(new PlayerOptionsDialog.Option(speedLabel(i), currentOption(speedIndex == i), () -> {
                speedIndex = choice;
                applySpeed();
                showPlaybackOptions(dialog, 6);
            }));
        }
        dialog.showPage(getText(R.string.cache_playback_speed), rows, speedIndex,
                () -> showPlaybackOptions(dialog, 6));
    }

    private void showPictureOptions(PlayerOptionsDialog dialog) {
        SettingsRepository settings = TvBoxApp.get().settings();
        int currentMode = settings.pictureMode();
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        for (int i = 0; i < PICTURE_LABELS.length; i++) {
            final int mode = i;
            rows.add(new PlayerOptionsDialog.Option(getText(PICTURE_LABELS[i]), currentOption(i == currentMode), () -> {
                settings.setPictureMode(mode);
                applyPictureMode(mode);
                showPlaybackOptions(dialog, 0);
            }));
        }
        dialog.showPage(getText(R.string.player_picture), rows, currentMode, () -> showPlaybackOptions(dialog, 0));
    }

    private void showEpisodeOptions(PlayerOptionsDialog dialog) {
        PlaySource shownSource = currentSource;
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        for (int i = 0; i < shownSource.episodes.size(); i++) {
            final int index = i;
            rows.add(new PlayerOptionsDialog.Option(shownSource.episodes.get(i).title,
                    currentOption(i == episodeIndex), () -> {
                        dialog.dismiss();
                        if (shownSource == currentSource && index != episodeIndex) switchEpisode(index);
                    }));
        }
        dialog.showPage(getText(R.string.player_episodes), rows, episodeIndex, () -> showPlaybackOptions(dialog, 3));
    }

    private void showLineOptions(PlayerOptionsDialog dialog) {
        Movie shownMovie = movie;
        int selected = indexOfLine(lineId);
        List<PlayerOptionsDialog.Option> rows = new ArrayList<>();
        for (PlaySource source : movie.playSources) {
            CharSequence value = source == currentSource ? currentOption(true)
                    : matchingEpisodeIndex(source) < 0 ? getText(R.string.player_line_restarts) : null;
            rows.add(new PlayerOptionsDialog.Option(lineLabel(source), value, () -> {
                dialog.dismiss();
                if (shownMovie == movie && source != currentSource) {
                    cancelResumeSearch();
                    switchToLine(source, getString(R.string.player_line_selected, lineLabel(source)));
                }
            }));
        }
        dialog.showPage(getText(R.string.player_lines), rows, selected, () -> showPlaybackOptions(dialog, 4));
    }

    private CharSequence currentOption(boolean selected) {
        return selected ? getText(R.string.player_option_current) : null;
    }

    private static String lineLabel(PlaySource source) {
        return source.sourceName + " · " + source.lineName;
    }

    // ===== 控制操作 =====

    private void togglePlayPause() {
        if (player == null) {
            return;
        }
        if (player.getPlayWhenReady()) {
            player.setPlayWhenReady(false);
            controller.show();
        } else {
            player.setPlayWhenReady(true);
        }
    }

    private void seekBy(long delta) {
        if (player == null || player.getDuration() <= 0) {
            return;
        }
        long target = Math.max(0, Math.min(player.getCurrentPosition() + delta,
                player.getDuration() - 500));
        introPending = false;
        judger.onSeekPerformed();
        player.seekTo(target);
        showHint(getString(delta > 0 ? R.string.player_seek_forward : R.string.player_seek_backward,
                AppConstants.SEEK_STEP_MS / 1000));
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % AppConstants.SPEED_SEQUENCE.length;
        applySpeed();
        showHint(getString(R.string.player_speed, String.format(java.util.Locale.US, "%.2f",
                AppConstants.SPEED_SEQUENCE[speedIndex])));
    }

    private void applySpeed() {
        float speed = AppConstants.SPEED_SEQUENCE[speedIndex];
        if (player != null) {
            player.setPlaybackParameters(new PlaybackParameters(speed));
        }
        controller.setSpeedLabel(speed);
    }

    // ===== 遥控器按键 =====

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (controller == null || !isPlayerRemoteKey(code)) return super.dispatchKeyEvent(event);
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) finish();
            return true;
        }
        // Own both halves of a remote press. A late key-up must not click a new focus target.
        if (event.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (event.getRepeatCount() > 0 && !isDirectionKey(code)) return true;
        if (errorOverlay.getVisibility() == View.VISIBLE) {
            View retry = findViewById(R.id.player_error_retry);
            View back = findViewById(R.id.player_error_back);
            View focused = errorOverlay.findFocus();
            if (focused != retry && focused != back) { retry.requestFocus(); focused = retry; }
            if (isConfirmKey(code)) focused.performClick();
            else if (code == KeyEvent.KEYCODE_DPAD_LEFT) retry.requestFocus();
            else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) back.requestFocus();
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (controller.isShown()) controller.activateFocusedControl();
                else {
                    togglePlayPause();
                    controller.show();
                    controller.focusPlayToggle();
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                togglePlayPause();
                controller.show();
                controller.focusCurrentControl();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!controller.isShown()) {
                    controller.show();
                    controller.focusPlayToggle();
                } else if (controller.isSeekFocused()
                        && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    seekBy(code == KeyEvent.KEYCODE_DPAD_LEFT
                            ? -AppConstants.SEEK_STEP_MS : AppConstants.SEEK_STEP_MS);
                    controller.scheduleHide();
                } else {
                    int direction = code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                            : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                            : code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP : View.FOCUS_DOWN;
                    controller.moveFocus(direction);
                }
                return true;
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                switchEpisode(episodeIndex - 1);
                return true;
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                switchEpisode(episodeIndex + 1);
                return true;
            case KeyEvent.KEYCODE_MENU:
                cycleSpeed();
                return true;
            default:
                break;
        }
        return super.dispatchKeyEvent(event);
    }

    private static boolean isConfirmKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isDirectionKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
    }

    private static boolean isPlayerRemoteKey(int code) {
        if (isConfirmKey(code) || isDirectionKey(code)) return true;
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_BACK:
                return true;
            default:
                return false;
        }
    }

    // ===== 健康与历史 =====

    private String healthKey(String id) {
        return apiId + "|" + movieId + "|" + id;
    }

    private void recordSuccessOnce() {
        TvBoxApp.get().health().recordSuccess(healthKey(lineId), System.currentTimeMillis());
    }

    private void recordFailForCurrentLine() {
        TvBoxApp.get().health().recordFail(healthKey(lineId), System.currentTimeMillis());
    }

    private void recordSlowForCurrentLine() {
        TvBoxApp.get().health().recordSlow(healthKey(lineId), System.currentTimeMillis());
    }

    private void scheduleHistorySave() {
        handler.removeMessages(MSG_SAVE_HISTORY);
        handler.sendEmptyMessageDelayed(MSG_SAVE_HISTORY, AppConstants.HISTORY_SAVE_INTERVAL_MS);
    }

    private void saveHistoryForEnded() {
        WatchHistoryItem item = buildHistoryItem();
        item.position = 0;
        persistHistory(item);
    }

    private void saveHistory() {
        if (movie == null || currentEpisode == null || player == null || !readyRecorded) {
            return;
        }
        persistHistory(buildHistoryItem());
    }

    private void persistHistory(final WatchHistoryItem item) {
        TvBoxApp.get().executors().disk().execute(new Runnable() {
            public void run() {
                if (!TvBoxApp.get().history().addOrUpdate(item)) {
                    android.util.Log.w("TVBOX_HISTORY", "历史记录保存失败");
                }
            }
        });
    }

    private WatchHistoryItem buildHistoryItem() {
        WatchHistoryItem item = new WatchHistoryItem();
        item.movieId = movieId;
        item.apiLineId = apiId;
        item.apiLineName = currentSource != null ? currentSource.sourceName : "";
        item.movieName = movie.name;
        item.movieYear = movie.year == null && resumeHistory != null ? resumeHistory.movieYear : movie.year;
        item.posterUrl = movie.posterUrl == null ? "" : movie.posterUrl;
        item.typeName = movie.typeName == null ? "" : movie.typeName;
        item.remarks = movie.remarks == null ? "" : movie.remarks;
        item.lineIndex = indexOfLine(lineId);
        item.lineId = lineId;
        item.lineName = currentSource != null ? currentSource.lineName : "";
        item.episodeIndex = episodeIndex;
        item.episodeTitle = currentEpisode != null ? currentEpisode.title : "";
        item.episodeUrl = currentEpisode != null ? currentEpisode.url : "";
        long pos = player != null ? player.getCurrentPosition() : resumePosition;
        long dur = player != null ? player.getDuration() : 0;
        item.position = player != null && player.getPlaybackState() == Player.STATE_ENDED ? 0 : Math.max(0, pos);
        item.duration = dur > 0 ? dur : 0;
        item.updatedAt = System.currentTimeMillis();
        if (usingLastUrl && resumeHistory != null) {
            item.episodeIndex = resumeHistory.episodeIndex;
            item.lineIndex = resumeHistory.lineIndex;
        }
        return item;
    }

    private int indexOfLine(String id) {
        if (movie == null) {
            return 0;
        }
        for (int i = 0; i < movie.playSources.size(); i++) {
            if (movie.playSources.get(i).lineId.equals(id)) {
                return i;
            }
        }
        return 0;
    }

    private void updateUiTime() {
        if (player != null) {
            long position = player.getCurrentPosition();
            long duration = player.getDuration();
            if (!stopped && !outroSkipIssued && outroSeconds > 0 && player.isPlaying()
                    && player.isCurrentMediaItemSeekable() && !player.isCurrentMediaItemLive()
                    && !player.isCurrentMediaItemDynamic() && !controller.isScrubbing()
                    && seekTargetFromDrag < 0 && OutroSkipPolicy.reached(position, duration, outroSeconds, introSeconds)) {
                outroSkipIssued = true;
                judger.onSeekPerformed();
                showHint(getString(R.string.player_outro_skipped));
                player.seekTo(duration); // Reuse STATE_ENDED for history and natural next-episode behavior.
                return;
            }
            if (player.isPlaying() && player.isCurrentMediaItemSeekable() && !controller.isScrubbing()
                    && seekTargetFromDrag < 0 && mediaSources != null) {
                long skipTo = mediaSources.adSkipTarget(position, duration, playbackTime());
                if (skipTo >= 0) {
                    judger.onSeekPerformed();
                    player.seekTo(skipTo);
                    showHint(getString(R.string.player_ad_skipped));
                    position = skipTo;
                }
            }
            controller.updateTime(position, duration);
            renderPlaybackOverlays(position, duration);
        }
    }

    private void renderPlaybackOverlays() {
        renderPlaybackOverlays(player == null ? 0 : player.getCurrentPosition(),
                player == null ? 0 : player.getDuration());
    }

    private void renderPlaybackOverlays(long position, long duration) {
        if (!showPlaybackClock && !showPlaybackProgress) return;
        boolean visible = !stopped && player != null && !controller.isShown()
                && errorOverlay.getVisibility() != View.VISIBLE;
        playbackClock.setVisibility(visible && showPlaybackClock ? View.VISIBLE : View.GONE);
        if (visible && showPlaybackClock) {
            long now = System.currentTimeMillis();
            if (lastClockMinute != now / 60_000L) {
                lastClockMinute = now / 60_000L;
                playbackClock.setText(clockFormat.format(new java.util.Date(now)));
            }
        }
        boolean progressVisible = visible && showPlaybackProgress && duration > 0
                && player.isCurrentMediaItemSeekable() && !player.isCurrentMediaItemLive();
        playbackProgress.setVisibility(progressVisible ? View.VISIBLE : View.GONE);
        if (progressVisible) {
            playbackProgress.setProgress((int) (1000d * Math.max(0, Math.min(position, duration)) / duration));
        }
    }

    // ===== 音频焦点 / 广播 =====

    private void requestAudioFocus() {
        if (audioManager == null || audioFocusListener != null) {
            return;
        }
        audioFocusListener = new AudioManager.OnAudioFocusChangeListener() {
            @Override
            public void onAudioFocusChange(int focusChange) {
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                    if (player != null && player.getPlayWhenReady()) {
                        player.setPlayWhenReady(false);
                        controller.show();
                    }
                } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    if (player != null) {
                        player.setPlayWhenReady(false);
                    }
                }
            }
        };
        audioManager.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN);
    }

    private void abandonAudioFocus() {
        if (audioManager != null && audioFocusListener != null) {
            audioManager.abandonAudioFocus(audioFocusListener);
            audioFocusListener = null;
        }
    }

    private class BecomingNoisyReceiver extends android.content.BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (player != null && player.getPlayWhenReady()) {
                player.setPlayWhenReady(false);
                controller.show();
            }
        }
    }

    private void registerNoisy() {
        if (!noisyRegistered) {
            registerReceiver(noisyReceiver,
                    new android.content.IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyRegistered = true;
        }
    }

    private void unregisterNoisy() {
        if (noisyRegistered) {
            unregisterReceiver(noisyReceiver);
            noisyRegistered = false;
        }
    }

    // ===== 提示 =====

    private void showHint(String text) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                hint.setVisibility(View.GONE);
            }
        }, 2500);
    }

    private void hideHint() {
        hint.setVisibility(View.GONE);
    }

    private void showError(String text) {
        buffering.setVisibility(View.GONE);
        errorText.setText(text);
        errorOverlay.setVisibility(View.VISIBLE);
        renderPlaybackOverlays();
        findViewById(R.id.player_error_retry).requestFocus();
    }

    // ===== 生命周期 =====

    @Override public void finish() {
        WatchHistoryItem snapshot = sessionSnapshot();
        if (snapshot != null) setResult(RESULT_OK, new Intent().putExtra(EXTRA_HISTORY_ITEM, snapshot));
        super.finish();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(STATE_INTRO_PENDING, introPending);
        out.putInt(STATE_SPEED_INDEX, speedIndex);
        WatchHistoryItem snapshot = sessionSnapshot();
        if (snapshot != null) out.putSerializable(EXTRA_HISTORY_ITEM, snapshot);
    }

    private WatchHistoryItem sessionSnapshot() {
        if (recoveryTarget != null) return new WatchHistoryItem(recoveryTarget);
        if (historyPlayback && !readyRecorded && player != null) return new WatchHistoryItem(resumeHistory);
        return movie != null && currentEpisode != null ? buildHistoryItem() : resumeHistory;
    }

    @Override protected void onStart() {
        super.onStart();
        boolean wasStopped = stopped;
        stopped = false;
        if (wasStopped && waitingForResume) {
            recoverHistory();
        } else if (player != null) {
            handler.removeMessages(MSG_UPDATE_TIME);
            handler.sendEmptyMessage(MSG_UPDATE_TIME);
        } else if (currentEpisode != null && errorOverlay.getVisibility() != View.VISIBLE) {
            startPlayback(resumeWhenVisible);
        }
    }

    @Override
    protected void onStop() {
        saveHistory();
        stopped = true;
        if (optionsDialog != null) optionsDialog.dismiss();
        if (resumeSearch != null) resumeSearch.cancel();
        resumeSearch = null;
        handler.removeMessages(MSG_UPDATE_TIME);
        handler.removeMessages(MSG_SAVE_HISTORY);
        if (player != null) {
            resumeWhenVisible = player.getPlayWhenReady();
            resumePosition = Math.max(0, player.getCurrentPosition());
            if (player.getPlaybackState() == Player.STATE_ENDED) resumePosition = 0;
        }
        releasePlayer();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        cancelResumeSearch();
        handler.removeCallbacksAndMessages(null);
        controller.destroy();
        releasePlayer();
        if (detailRequest != null) {
            detailRequest.cancel();
        }
        super.onDestroy();
    }

    private void releasePlayer() {
        if (player != null) {
            player.removeListener(this);
            player.release();
            player = null;
        }
        playerView.setPlayer(null);
        abandonAudioFocus();
        unregisterNoisy();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeMessages(MSG_SAVE_HISTORY);
        handler.removeMessages(MSG_UPDATE_TIME);
    }
}
