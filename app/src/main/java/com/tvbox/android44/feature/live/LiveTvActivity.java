package com.tvbox.android44.feature.live;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.source.DefaultMediaSourceFactory;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.data.local.LiveLinePreferences;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.remote.HttpClients;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.domain.model.LiveChannel;
import com.tvbox.android44.domain.model.LiveChannelGroup;
import com.tvbox.android44.domain.model.LiveChannelLine;
import com.tvbox.android44.domain.playback.BufferJudger;
import com.tvbox.android44.domain.playback.IptvMediaTypeDetector;
import com.tvbox.android44.feature.player.OkHttpDataSource;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 电视直播：全屏播放 + 可隐藏频道列表。
 * 左右切台、上下切线（首尾循环）、确认显隐列表、数字选台（短延迟提交）。
 * 故障恢复：错误/结束/连续或频繁或累计缓冲/4 秒无进度 → 换本频道下一条未尝试线路；
 * 全部线路失败后停止自动循环；手动重试清空尝试集合。
 */
public class LiveTvActivity extends BaseActivity implements Player.Listener {

    private static final int MSG_HIDE_HINT = 1;
    private static final int MSG_POSITION_POLL = 2;
    private static final int MSG_COMMIT_DIGITS = 3;
    private static final long STABLE_LINE_MS = 10_000L;

    private ExoPlayer player;
    private LiveLinePreferences linePreferences;
    private long stablePlaybackSince = -1;
    private long lastPlaybackPosition = -1;
    private boolean savedCurrentLine;
    private ProgressBar buffering;
    private TextView hint;
    private TextView digitView;
    private View catalog;
    private View channelPanel;
    private View playbackError;
    private LinearLayout groupRows;
    private TextView notice;
    private RecyclerView channelList;
    private StateLayout channelState;
    private int channelRequest;
    private String loadingSource;
    private String channelSource;
    private CancelScope channelLoad;
    private List<LiveChannelGroup> groups;
    private List<LiveChannelGroup> pendingCatalog;
    private int shownGroup = -1;
    private int channelPosition;
    private int pendingChannelFocus = RecyclerView.NO_POSITION;
    private boolean openingListWithConfirm;
    private boolean started;

    private final List<LiveChannel> flatChannels = new ArrayList<LiveChannel>();
    private ChannelAdapter adapter;

    private int channelIndex = -1;
    private int lineIndex = 0;
    private final Set<String> failedLinesThisSession = new HashSet<String>();
    private BufferJudger judger;
    private boolean recovering;
    private final StringBuilder digits = new StringBuilder();
    private final Runnable refreshCustomChannels = () -> loadChannels(false);

    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            switch (msg.what) {
                case MSG_HIDE_HINT:
                    hint.setVisibility(View.GONE);
                    break;
                case MSG_POSITION_POLL:
                    pollPosition();
                    if (started && player != null && !hasMessages(MSG_POSITION_POLL)) {
                        sendEmptyMessageDelayed(MSG_POSITION_POLL, 1000);
                    }
                    break;
                case MSG_COMMIT_DIGITS:
                    commitDigits();
                    break;
                default:
                    break;
            }
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live_tv);
        linePreferences = new LiveLinePreferences(this);
        buffering = findViewById(R.id.live_buffering);
        hint = findViewById(R.id.live_hint);
        digitView = findViewById(R.id.live_digit);
        catalog = findViewById(R.id.live_catalog);
        channelPanel = findViewById(R.id.live_channel_panel);
        playbackError = findViewById(R.id.live_playback_error);
        groupRows = findViewById(R.id.live_group_rows);
        notice = findViewById(R.id.live_drawer_notice);
        channelList = findViewById(R.id.live_channel_list);
        channelState = findViewById(R.id.live_channel_state);
        LivePageHeader.bind(this, R.string.nav_live_tv, R.string.settings_back_home, R.string.live_source_address,
                this::finish, this::editChannelSource);
        findViewById(R.id.live_browse_back).requestFocus();

        com.google.android.exoplayer2.ui.PlayerView pv = findViewById(R.id.live_player_view);
        pv.setUseController(false);

        channelList.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ChannelAdapter(position -> {
            int index = flatChannels.indexOf(adapter.channelAt(position));
            if (index < 0) return;
            toggleChannelList(false);
            if (index != channelIndex || player == null) manualSwitchChannel(index);
            focusPlayback();
        });
        channelList.setAdapter(adapter);
        channelList.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> applyChannelFocus());

        judger = new BufferJudger(BufferJudger.Mode.LIVE, SystemClock::elapsedRealtime);

        findViewById(R.id.live_video_touch).setOnClickListener(view -> toggleChannelList(!channelPanel.isShown()));
        findViewById(R.id.live_retry_play).setOnClickListener(view -> retryChannel());
        findViewById(R.id.live_select_channel).setOnClickListener(view -> toggleChannelList(true));

    }

    private void editChannelSource() {
        SettingsRepository settings = TvBoxApp.get().settings();
        LivePageHeader.editAddress(this, R.string.live_source_address, settings.iptvUrl(), address -> {
            settings.setIptvUrl(address);
            loadChannels(true);
        });
    }

    private void loadChannels(boolean forceRefresh) {
        String source = TvBoxApp.get().settings().iptvUrl();
        if (source.equals(loadingSource)) return;
        handler.removeCallbacks(refreshCustomChannels);
        if (channelLoad != null) channelLoad.cancel();
        loadingSource = source;
        int request = ++channelRequest;
        if (flatChannels.isEmpty()) channelState.showLoading(null);
        else if (forceRefresh) setRefreshNotice(R.string.live_refreshing_channels);
        channelLoad = TvBoxApp.get().live().load(forceRefresh, (result, refreshing) -> {
            if (request != channelRequest || isFinishing() || isActivityDestroyed()) return;
            if (!refreshing) {
                loadingSource = null;
                channelLoad = null;
                scheduleCustomRefresh(source);
            }
            if (result.isSuccess() && result.data() != null && !result.data().isEmpty()) {
                setChannels(source, result.data(), !forceRefresh);
            } else if (flatChannels.isEmpty()) {
                channelState.showError(getString(R.string.live_channels_error), () -> loadChannels(true));
            } else if (forceRefresh) {
                setRefreshNotice(R.string.live_refresh_failed);
            }
        });
    }

    private void scheduleCustomRefresh(String source) {
        if (!started || !TvBoxApp.get().settings().hasCustomIptvUrl()) return;
        handler.removeCallbacks(refreshCustomChannels);
        long delay = TvBoxApp.get().live().nextCustomRefreshDelay(source);
        handler.postDelayed(refreshCustomChannels, Math.max(1000L, delay));
    }

    private void setRefreshNotice(int message) {
        notice.setText(message);
        notice.setVisibility(View.VISIBLE);
        if (!channelPanel.isShown()) showHint(getString(message));
    }

    private void setChannels(String source, List<LiveChannelGroup> data, boolean automatic) {
        if (source.equals(channelSource) && (data == groups || data == pendingCatalog)) {
            notice.setVisibility(View.GONE);
            return;
        }
        List<LiveChannel> channels = flatten(data);
        if (channels.isEmpty()) {
            if (flatChannels.isEmpty()) {
                channelState.showError(getString(R.string.live_channels_empty), () -> loadChannels(true));
            } else {
                setRefreshNotice(R.string.live_refresh_failed);
            }
            return;
        }
        LiveChannel playing = source.equals(channelSource) && player != null && channelIndex >= 0
                ? flatChannels.get(channelIndex) : null;
        int retainedChannel = channelPosition(channels, playing);
        int retainedLine = retainedChannel < 0 ? -1
                : linePosition(channels.get(retainedChannel), playing.lines.get(lineIndex).url);
        if (automatic && playing != null && (retainedLine < 0 || channelPanel.isShown())) {
            // Keep an in-use stream and the current drawer focus intact. Use the new list on the next tune.
            pendingCatalog = data;
            return;
        }
        replaceCatalog(source, data, channels);
        notice.setVisibility(View.GONE);
        catalog.setVisibility(View.GONE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (automatic && retainedLine >= 0) {
            LiveChannel updated = flatChannels.get(retainedChannel);
            Set<String> retainedFailures = new HashSet<>();
            for (int i = 0; i < playing.lines.size(); i++) {
                if (!failedLinesThisSession.contains(String.valueOf(i))) continue;
                int index = linePosition(updated, playing.lines.get(i).url);
                if (index >= 0) retainedFailures.add(String.valueOf(index));
            }
            failedLinesThisSession.clear();
            failedLinesThisSession.addAll(retainedFailures);
            channelIndex = retainedChannel;
            lineIndex = retainedLine;
            buildGroupRows();
            if (channelPanel.isShown()) showCurrentGroup();
            return;
        }
        SharedPreferences prefs = getPreferences(MODE_PRIVATE);
        String lastGroup = prefs.getString("lastGroup", null);
        String lastName = prefs.getString("lastName", null);
        int selected = 0;
        for (int i = 0; i < flatChannels.size(); i++) {
            LiveChannel channel = flatChannels.get(i);
            if (channel.groupName.equals(lastGroup) && channel.name.equals(lastName)) {
                selected = i;
                break;
            }
        }
        manualSwitchChannel(selected);
        buildGroupRows();
        if (channelPanel.isShown()) showCurrentGroup();
        else focusPlayback();
    }

    private void replaceCatalog(String source, List<LiveChannelGroup> data, List<LiveChannel> channels) {
        channelSource = source;
        groups = data;
        pendingCatalog = null;
        flatChannels.clear();
        flatChannels.addAll(channels);
    }

    private static List<LiveChannel> flatten(List<LiveChannelGroup> groups) {
        List<LiveChannel> channels = new ArrayList<>();
        for (LiveChannelGroup group : groups) channels.addAll(group.channels);
        return channels;
    }

    private static int channelPosition(List<LiveChannel> channels, LiveChannel channel) {
        if (channel == null) return -1;
        for (int i = 0; i < channels.size(); i++) {
            LiveChannel candidate = channels.get(i);
            if (channel.groupName.equals(candidate.groupName) && channel.name.equals(candidate.name)) return i;
        }
        return -1;
    }

    private static int linePosition(LiveChannel channel, String url) {
        for (int i = 0; i < channel.lines.size(); i++) if (url.equals(channel.lines.get(i).url)) return i;
        return -1;
    }

    private void buildGroupRows() {
        pendingChannelFocus = RecyclerView.NO_POSITION;
        groupRows.removeAllViews();
        shownGroup = -1;
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int index = 0; index < groups.size(); index++) {
            final int groupIndex = index;
            TextView row = (TextView) inflater.inflate(R.layout.item_channel, groupRows, false);
            row.setId(View.NO_ID);
            row.setText(groups.get(index).name);
            row.setOnFocusChangeListener((view, focused) -> {
                if (focused) selectGroup(groupIndex);
            });
            row.setOnClickListener(view -> selectGroup(groupIndex));
            groupRows.addView(row);
        }
    }

    private void showCurrentGroup() {
        LiveChannel current = flatChannels.get(channelIndex);
        for (int index = 0; index < groups.size(); index++) {
            if (groups.get(index).name.equals(current.groupName)) {
                showGroup(index);
                focusChannel();
                return;
            }
        }
    }

    private void selectGroup(int index) {
        pendingChannelFocus = RecyclerView.NO_POSITION;
        if (index != shownGroup) showGroup(index);
    }

    private void showGroup(int index) {
        if (shownGroup >= 0) groupRows.getChildAt(shownGroup).setSelected(false);
        shownGroup = index;
        groupRows.getChildAt(index).setSelected(true);
        LiveChannelGroup group = groups.get(index);
        int playingPosition = group.channels.indexOf(flatChannels.get(channelIndex));
        adapter.setChannels(group.channels, playingPosition);
        channelPosition = Math.max(0, playingPosition);
        channelList.scrollToPosition(channelPosition);
    }

    private void focusChannel() {
        if (adapter.getItemCount() == 0) return;
        pendingChannelFocus = channelPosition;
        if (!applyChannelFocus()) channelList.scrollToPosition(channelPosition);
    }

    private boolean applyChannelFocus() {
        if (pendingChannelFocus == RecyclerView.NO_POSITION || !channelPanel.isShown()) return false;
        RecyclerView.ViewHolder holder = channelList.findViewHolderForAdapterPosition(pendingChannelFocus);
        if (holder == null || !holder.itemView.requestFocus()) return false;
        pendingChannelFocus = RecyclerView.NO_POSITION;
        return true;
    }

    private boolean dispatchPickerDirection(int key, boolean down) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (down && !groupRows.hasFocus()) {
                    int focusedPosition = focusedChannelPosition();
                    if (focusedPosition != RecyclerView.NO_POSITION) channelPosition = focusedPosition;
                    pendingChannelFocus = RecyclerView.NO_POSITION;
                    groupRows.getChildAt(shownGroup).requestFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && !channelList.hasFocus()) focusChannel();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                int step = key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
                if (groupRows.hasFocus()) {
                    View next = groupRows.getChildAt(shownGroup + step);
                    if (down && next != null) next.requestFocus();
                    return true;
                }
                if (down && pendingChannelFocus == RecyclerView.NO_POSITION) {
                    int position = focusedChannelPosition();
                    int nextChannel = position + step;
                    if (position != RecyclerView.NO_POSITION && nextChannel >= 0 && nextChannel < adapter.getItemCount()) {
                        channelPosition = nextChannel;
                        focusChannel();
                    }
                }
                return true;
            default:
                return false;
        }
    }

    private int focusedChannelPosition() {
        View focused = channelList.getFocusedChild();
        return focused == null ? RecyclerView.NO_POSITION : channelList.getChildAdapterPosition(focused);
    }

    private void showOptions() {
        TvDialogs.singleChoice(this, getString(R.string.live_tv_controls), java.util.Arrays.asList(
                getString(R.string.live_channels_button), getString(R.string.platform_switch_line),
                getString(R.string.live_refresh_channels), getString(R.string.live_source_address),
                getString(R.string.settings_back_home)), -1, option -> {
            switch (option) {
                case 0: toggleChannelList(true); break;
                case 1: switchLine(1); break;
                case 2: loadChannels(true); break;
                case 3: editChannelSource(); break;
                case 4: finish(); break;
                default: break;
            }
        });
    }

    private void focusPlayback() {
        findViewById(playbackError.isShown() ? R.id.live_retry_play : R.id.live_player_view).requestFocus();
    }

    private void retryChannel() {
        if (channelIndex < 0) return;
        playChannel(channelIndex, true);
        focusPlayback();
    }

    // ===== 播放控制 =====

    private void playChannel(int channelIdx, boolean retryCurrentLine) {
        if (channelIdx < 0 || channelIdx >= flatChannels.size()) {
            return;
        }
        this.channelIndex = channelIdx;
        LiveChannel channel = flatChannels.get(channelIdx);
        if (channel.lines.isEmpty()) {
            showHint("频道无可用线路");
            return;
        }
        if (!retryCurrentLine) {
            lineIndex = linePreferences.preferredIndex(SettingsRepository.iptvLineHistoryKey(channelSource), channel);
        }
        failedLinesThisSession.clear();
        playCurrentLine();
        rememberChannel(channel);
    }

    private void playCurrentLine() {
        LiveChannel channel = flatChannels.get(channelIndex);
        LiveChannelLine line = channel.lines.get(lineIndex);
        playbackError.setVisibility(View.GONE);
        releasePlayer();
        judger.reset();
        savedCurrentLine = false;
        player = createPlayer();
        player.addListener(this);
        ((com.google.android.exoplayer2.ui.PlayerView) findViewById(R.id.live_player_view))
                .setPlayer(player);
        DataSource.Factory dsFactory = new DefaultDataSourceFactory(this,
                new OkHttpDataSource.Factory(HttpClients.client(), HttpClients.DEFAULT_UA));
        MediaItem item = MediaItem.fromUri(line.url);
        com.google.android.exoplayer2.source.MediaSource source;
        if (IptvMediaTypeDetector.isHlsUrl(line.url)) {
            source = new HlsMediaSource.Factory(dsFactory).createMediaSource(item);
        } else {
            source = new DefaultMediaSourceFactory(dsFactory).createMediaSource(item);
        }
        player.setMediaSource(source);
        player.prepare();
        player.setPlayWhenReady(started);
        buffering.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showHint(channel.number + " " + channel.name + " · 线路"
                + (lineIndex + 1) + "/" + channel.lines.size()
                + (channel.lines.size() > 1 ? "（上/下键换线）" : ""));
        if (started) handler.sendEmptyMessage(MSG_POSITION_POLL);
    }

    protected ExoPlayer createPlayer() {
        return new SimpleExoPlayer.Builder(this,
                com.tvbox.android44.feature.player.VideoDecoderPreference.fromStorage(
                        TvBoxApp.get().settings().videoDecoderPreference()).renderers(this)).build();
    }

    private void rememberChannel(LiveChannel channel) {
        getPreferences(MODE_PRIVATE).edit()
                .putString("lastGroup", channel.groupName)
                .putString("lastName", channel.name)
                .apply();
    }

    // ===== 切台 / 切线 / 数字选台 =====

    /** 手动切台：重置当前频道的自动恢复计数。 */
    private void manualSwitchChannel(int idx) {
        if (pendingCatalog != null) {
            List<LiveChannel> channels = flatten(pendingCatalog);
            LiveChannel chosen = idx >= 0 && idx < flatChannels.size() ? flatChannels.get(idx) : null;
            int index = channelPosition(channels, chosen);
            replaceCatalog(channelSource, pendingCatalog, channels);
            playChannel(index < 0 ? Math.max(0, Math.min(idx, channels.size() - 1)) : index, false);
            buildGroupRows();
            return;
        }
        playChannel(idx, false);
    }

    private void switchChannel(int delta) {
        if (flatChannels.isEmpty()) {
            return;
        }
        int next = (channelIndex + delta + flatChannels.size()) % flatChannels.size();
        manualSwitchChannel(next);
    }

    private void switchLine(int delta) {
        if (channelIndex < 0 || channelIndex >= flatChannels.size()) return;
        LiveChannel channel = flatChannels.get(channelIndex);
        if (channel.lines.size() <= 1) {
            showHint("当前频道只有一条线路");
            return;
        }
        int next = (lineIndex + delta + channel.lines.size()) % channel.lines.size();
        lineIndex = next;
        playCurrentLine();
    }

    private void appendDigit(int d) {
        if (digits.length() >= Math.max(4, String.valueOf(flatChannels.size()).length())) {
            digits.setLength(0);
        }
        digits.append(d);
        digitView.setText(digits.toString());
        digitView.setVisibility(View.VISIBLE);
        handler.removeMessages(MSG_COMMIT_DIGITS);
        handler.sendEmptyMessageDelayed(MSG_COMMIT_DIGITS, AppConstants.LIVE_DIGIT_COMMIT_DELAY_MS);
    }

    private void commitDigits() {
        String s = digits.toString();
        digits.setLength(0);
        digitView.setVisibility(View.GONE);
        if (s.isEmpty()) {
            return;
        }
        try {
            int num = Integer.parseInt(s);
            if (num >= 1 && num <= flatChannels.size()) {
                manualSwitchChannel(num - 1);
            } else {
                showHint("频道号 " + num + " 不存在（1-" + flatChannels.size() + "）");
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private void toggleChannelList(boolean show) {
        if (catalog.isShown() || channelIndex < 0) return;
        if (show && pendingCatalog != null && !channelPanel.isShown()) {
            List<LiveChannelGroup> deferred = pendingCatalog;
            pendingCatalog = null;
            setChannels(channelSource, deferred, true);
        }
        channelPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        View playerSurface = findViewById(R.id.live_player_view);
        playerSurface.setFocusableInTouchMode(!show);
        playerSurface.setFocusable(!show);
        ((ViewGroup) playbackError).setDescendantFocusability(
                show ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (show) {
            handler.removeMessages(MSG_COMMIT_DIGITS);
            digits.setLength(0);
            digitView.setVisibility(View.GONE);
            hint.setVisibility(View.GONE);
            showCurrentGroup();
        } else {
            pendingChannelFocus = RecyclerView.NO_POSITION;
            focusPlayback();
        }
    }

    // ===== 播放器事件与故障恢复 =====

    @Override
    public void onPlaybackStateChanged(int state) {
        if (player == null) {
            return;
        }
        if (state == Player.STATE_READY) {
            buffering.setVisibility(View.GONE);
        } else if (state == Player.STATE_BUFFERING) {
            buffering.setVisibility(View.VISIBLE);
        } else if (state == Player.STATE_ENDED) {
            // 直播流结束：尝试下一条线路
            recoverToNextLine("直播流结束");
            return;
        }
        BufferJudger.Verdict v = judger.onBufferingChanged(state == Player.STATE_BUFFERING);
        if (v != BufferJudger.Verdict.NONE) {
            recoverToNextLine(lineLabel(v));
        }
    }

    @Override
    public void onPlayerError(PlaybackException error) {
        if (player != null) recoverToNextLine("播放错误");
    }

    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
        if (!isPlaying) resetStablePlayback();
    }

    private void pollPosition() {
        if (!started || player == null) return;
        boolean isBuffering = player.getPlaybackState() == Player.STATE_BUFFERING;
        long position = player.getCurrentPosition();
        BufferJudger.Verdict verdict = isBuffering
                ? judger.onBufferingChanged(true) : judger.onPositionPoll(position);
        if (verdict != BufferJudger.Verdict.NONE) {
            recoverToNextLine(lineLabel(verdict));
            return;
        }
        rememberStablePlayback(position);
    }

    private void rememberStablePlayback(long position) {
        if (savedCurrentLine) return;
        if (!player.isPlaying() || position < 0) {
            resetStablePlayback();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (stablePlaybackSince < 0 || position <= lastPlaybackPosition) {
            stablePlaybackSince = now;
        }
        lastPlaybackPosition = position;
        if (now - stablePlaybackSince < STABLE_LINE_MS) return;
        LiveChannel channel = flatChannels.get(channelIndex);
        linePreferences.recordStableLine(SettingsRepository.iptvLineHistoryKey(channelSource),
                channel, channel.lines.get(lineIndex).url);
        savedCurrentLine = true;
    }

    private void resetStablePlayback() {
        stablePlaybackSince = -1;
        lastPlaybackPosition = -1;
    }

    private static String lineLabel(BufferJudger.Verdict v) {
        switch (v) {
            case CONTINUOUS:
                return "连续缓冲";
            case FREQUENT:
                return "频繁缓冲";
            case CUMULATIVE:
                return "累计缓冲";
            case NO_PROGRESS:
                return "画面停滞";
            default:
                return "播放停滞";
        }
    }

    /**
     * 恢复顺序：标记当前线路本会话已失败 → 尝试下一条未尝试线路；
     * 全部失败后停止自动循环（不弹阻断对话框，只显示状态）。
     */
    private void recoverToNextLine(String reason) {
        if (recovering || channelIndex < 0 || flatChannels.isEmpty()) {
            return;
        }
        LiveChannel channel = flatChannels.get(channelIndex);
        failedLinesThisSession.add(lineIndex + "");
        int next = -1;
        for (int i = 0; i < channel.lines.size(); i++) {
            if (!failedLinesThisSession.contains(i + "")) {
                next = i;
                break;
            }
        }
        if (next < 0) {
            recovering = false;
            buffering.setVisibility(View.GONE);
            releasePlayer();
            playbackError.setVisibility(View.VISIBLE);
            if (!channelPanel.isShown()) focusPlayback();
            return;
        }
        recovering = true;
        lineIndex = next;
        showHint(reason + "，自动切换线路" + (lineIndex + 1));
        playCurrentLine();
        recovering = false;
    }

    private void showHint(String text) {
        hint.setText(text);
        hint.setVisibility(View.VISIBLE);
        handler.removeMessages(MSG_HIDE_HINT);
        handler.sendEmptyMessageDelayed(MSG_HIDE_HINT, 3000);
    }

    // ===== 按键 =====

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (catalog.isShown()) return super.dispatchKeyEvent(event);
        if (key == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) showOptions();
            return true;
        }
        if (openingListWithConfirm && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER)) {
            if (!down) openingListWithConfirm = false;
            return true;
        }
        if (channelPanel.isShown()) {
            return dispatchPickerDirection(key, down) || super.dispatchKeyEvent(event);
        }
        if (playbackError.isShown() && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            return super.dispatchKeyEvent(event);
        }
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (down && event.getRepeatCount() == 0) {
                    if (digits.length() > 0) {
                        handler.removeMessages(MSG_COMMIT_DIGITS);
                        commitDigits();
                    } else {
                        openingListWithConfirm = true;
                        toggleChannelList(true);
                    }
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (down && event.getRepeatCount() == 0) toggleChannelList(true);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down && event.getRepeatCount() == 0) switchChannel(key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down && event.getRepeatCount() == 0) switchLine(key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                return true;
            default:
                int digit = digitFromKey(key);
                if (digit < 0) return super.dispatchKeyEvent(event);
                if (down && event.getRepeatCount() == 0) appendDigit(digit);
                return true;
        }
    }

    @Override
    public void onBackPressed() {
        if (digits.length() > 0) {
            handler.removeMessages(MSG_COMMIT_DIGITS);
            digits.setLength(0);
            digitView.setVisibility(View.GONE);
        } else if (channelPanel.isShown()) {
            toggleChannelList(false);
        } else {
            finish();
        }
    }

    private static int digitFromKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_0:
            case KeyEvent.KEYCODE_NUMPAD_0:
                return 0;
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
                return 1;
            case KeyEvent.KEYCODE_2:
            case KeyEvent.KEYCODE_NUMPAD_2:
                return 2;
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
                return 3;
            case KeyEvent.KEYCODE_4:
            case KeyEvent.KEYCODE_NUMPAD_4:
                return 4;
            case KeyEvent.KEYCODE_5:
            case KeyEvent.KEYCODE_NUMPAD_5:
                return 5;
            case KeyEvent.KEYCODE_6:
            case KeyEvent.KEYCODE_NUMPAD_6:
                return 6;
            case KeyEvent.KEYCODE_7:
            case KeyEvent.KEYCODE_NUMPAD_7:
                return 7;
            case KeyEvent.KEYCODE_8:
            case KeyEvent.KEYCODE_NUMPAD_8:
                return 8;
            case KeyEvent.KEYCODE_9:
            case KeyEvent.KEYCODE_NUMPAD_9:
                return 9;
            default:
                return -1;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        judger.onPaused(false);
        if (player != null) {
            judger.reset();
            player.setPlayWhenReady(true);
            handler.sendEmptyMessage(MSG_POSITION_POLL);
        }
        if (flatChannels.isEmpty() || TvBoxApp.get().settings().hasCustomIptvUrl()
                || !TvBoxApp.get().settings().iptvUrl().equals(channelSource)) {
            loadChannels(false);
        }
    }

    @Override
    protected void onStop() {
        started = false;
        handler.removeCallbacks(refreshCustomChannels);
        ++channelRequest;
        if (channelLoad != null) channelLoad.cancel();
        channelLoad = null;
        loadingSource = null;
        judger.onPaused(true);
        openingListWithConfirm = false;
        handler.removeMessages(MSG_POSITION_POLL);
        resetStablePlayback();
        // 页面退到后台时暂停直播
        if (player != null) {
            player.setPlayWhenReady(false);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        releasePlayer();
        super.onDestroy();
    }

    private void releasePlayer() {
        resetStablePlayback();
        if (player != null) {
            player.removeListener(this);
            player.release();
            player = null;
        }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeMessages(MSG_POSITION_POLL);
    }

    // ===== 频道列表适配器 =====

    static final class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.ChannelHolder> {

        interface OnChannelPick {
            void onChannelPicked(int position);
        }

        private final List<LiveChannel> channels = new ArrayList<LiveChannel>();
        private final OnChannelPick pick;
        private int playingPosition = RecyclerView.NO_POSITION;

        ChannelAdapter(OnChannelPick pick) {
            this.pick = pick;
        }

        void setChannels(List<LiveChannel> list, int playingPosition) {
            channels.clear();
            channels.addAll(list);
            this.playingPosition = playingPosition;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ChannelHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_channel, parent, false);
            return new ChannelHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull ChannelHolder holder, int position) {
            LiveChannel channel = channels.get(position);
            holder.row.setText(channel.number + "  " + channel.name);
            holder.row.setSelected(position == playingPosition);
            holder.row.setOnClickListener(view -> {
                int index = holder.getAdapterPosition();
                if (index != RecyclerView.NO_POSITION) pick.onChannelPicked(index);
            });
        }

        LiveChannel channelAt(int position) {
            return channels.get(position);
        }

        @Override
        public int getItemCount() {
            return channels.size();
        }

        static final class ChannelHolder extends RecyclerView.ViewHolder {
            final TextView row;

            ChannelHolder(View itemView) {
                super(itemView);
                row = itemView.findViewById(R.id.channel_row);
            }
        }
    }
}
