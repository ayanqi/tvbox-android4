package com.tvbox.android44.feature.cache;

import android.os.Bundle;
import android.text.format.Formatter;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.bumptech.glide.Glide;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.data.local.VodCache;
import com.tvbox.android44.domain.model.WatchHistoryItem;
import com.tvbox.android44.feature.player.PlayerActivity;
import com.tvbox.android44.feature.settings.SettingsRow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Full screen management page shared by settings and VOD. */
public final class VodCacheActivity extends BaseActivity {
    private final int[] filterIds = {R.id.cache_filter_all, R.id.cache_filter_active,
            R.id.cache_filter_complete, R.id.cache_filter_failed};
    private final int[] filterNames = {R.string.cache_all, R.string.cache_downloading,
            R.string.cache_complete, R.string.cache_failed};
    private final Map<String, View> rows = new LinkedHashMap<>();
    private final Runnable listener = this::render;
    private VodCache cache;
    private LinearLayout tasksView;
    private int filter;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_vod_cache);
        cache = TvBoxApp.get().vodCache();
        filter = state == null ? 0 : state.getInt("filter", 0);
        tasksView = findViewById(R.id.cache_tasks);
        TextView back = findViewById(R.id.cache_back);
        TvUi.leadingIcon(back, R.drawable.tv_ic_back);
        back.setOnClickListener(view -> finish());
        for (int i = 0; i < filterIds.length; i++) {
            final int index = i;
            findViewById(filterIds[i]).setOnClickListener(view -> {
                filter = index;
                render();
            });
        }
        findViewById(R.id.cache_limit).setOnClickListener(view -> chooseLimit());
        findViewById(R.id.cache_wifi).setOnClickListener(view -> cache.setWifiOnly(!cache.wifiOnly()));
        render();
        back.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        cache.addListener(listener);
        render();
    }

    @Override protected void onStop() {
        cache.removeListener(listener);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("filter", filter);
    }

    private String size(long bytes) { return Formatter.formatFileSize(this, Math.max(0, bytes)); }

    private void render() {
        if (isFinishing() || isActivityDestroyed()) return;
        List<VodCache.Task> tasks = cache.snapshot();
        int[] counts = new int[4];
        List<VodCache.Task> visible = new ArrayList<>();
        for (VodCache.Task task : tasks) {
            int category = task.state == VodCache.State.COMPLETE ? 2 : task.state == VodCache.State.FAILED ? 3 : 1;
            counts[category]++;
            if (filter == 0 || filter == category) visible.add(task);
        }
        counts[0] = tasks.size();
        for (int i = 0; i < filterIds.length; i++) {
            TextView button = findViewById(filterIds[i]);
            button.setText(i == 0 ? getString(filterNames[i])
                    : getString(R.string.cache_filter_count, getString(filterNames[i]), counts[i]));
            button.setSelected(i == filter);
        }
        long used = cache.usedBytes();
        ((TextView) findViewById(R.id.cache_space)).setText(getString(R.string.cache_used, size(used), size(cache.limit())));
        ((ProgressBar) findViewById(R.id.cache_space_progress)).setProgress((int) Math.min(100, used * 100 / cache.limit()));
        ((SettingsRow) findViewById(R.id.cache_limit)).setValue(size(cache.limit()));
        ((SettingsRow) findViewById(R.id.cache_wifi)).setValue(cache.wifiOnly() ? "开启" : "关闭");
        findViewById(R.id.cache_empty).setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);

        // Keep row views while progress changes, preserving the remote's focused action.
        List<String> ids = new ArrayList<>();
        for (VodCache.Task task : visible) ids.add(task.id);
        for (String oldId : new ArrayList<>(rows.keySet())) if (!ids.contains(oldId)) {
            View old = rows.remove(oldId);
            boolean focused = old.hasFocus();
            tasksView.removeView(old);
            if (focused) findViewById(filterIds[filter]).requestFocus();
        }
        for (int i = 0; i < visible.size(); i++) {
            VodCache.Task task = visible.get(i);
            View row = rows.get(task.id);
            if (row == null) {
                row = getLayoutInflater().inflate(R.layout.item_vod_cache, tasksView, false);
                rows.put(task.id, row);
                tasksView.addView(row, i);
                ImageView poster = row.findViewById(R.id.cache_poster);
                Glide.with(this).load(task.media.posterUrl).into(poster);
            }
            bind(row, task);
        }
    }

    private void bind(View row, VodCache.Task task) {
        ((TextView) row.findViewById(R.id.cache_title)).setText(task.media.movieName + " · " + task.media.episodeTitle);
        int stateLabel;
        int actionLabel;
        Runnable action;
        switch (task.state) {
            case COMPLETE:
                stateLabel = R.string.cache_complete; actionLabel = R.string.cache_play;
                action = () -> PlayerActivity.playCached(this, task.media);
                break;
            case PAUSED:
                stateLabel = R.string.cache_paused; actionLabel = R.string.cache_resume;
                action = () -> cache.resume(task.id);
                break;
            case FAILED:
                stateLabel = R.string.cache_failed; actionLabel = R.string.cache_retry;
                action = () -> cache.resume(task.id);
                break;
            case REMOVING:
                stateLabel = R.string.cache_removing; actionLabel = R.string.cache_pause;
                action = null;
                break;
            default:
                stateLabel = task.state == VodCache.State.QUEUED ? R.string.cache_queue : R.string.cache_downloading;
                actionLabel = R.string.cache_pause;
                action = () -> cache.pause(task.id);
        }
        String status = getString(stateLabel);
        if (task.state == VodCache.State.DOWNLOADING && task.percent >= 0)
            status = getString(R.string.cache_status_progress, status, task.percent);
        if (task.message != null) status += " · " + task.message;
        ((TextView) row.findViewById(R.id.cache_state)).setText(status);
        ProgressBar progress = row.findViewById(R.id.cache_progress);
        progress.setVisibility(task.state == VodCache.State.COMPLETE ? View.GONE : View.VISIBLE);
        progress.setProgress(Math.max(0, task.percent));
        ((TextView) row.findViewById(R.id.cache_size)).setText(task.total > 0 && task.state != VodCache.State.COMPLETE
                ? getString(R.string.cache_size_progress, size(task.bytes), size(task.total)) : size(task.bytes));
        TextView button = row.findViewById(R.id.cache_task_action);
        button.setText(actionLabel);
        button.setVisibility(action == null ? View.GONE : View.VISIBLE);
        button.setOnClickListener(action == null ? null : view -> action.run());
        View delete = row.findViewById(R.id.cache_task_delete);
        delete.setVisibility(action == null ? View.GONE : View.VISIBLE);
        delete.setOnClickListener(view -> TvDialogs.confirm(this, getString(R.string.cache_delete_title),
                getString(R.string.cache_delete_message), () -> cache.remove(task.id)));
    }

    private void chooseLimit() {
        List<String> choices = new ArrayList<>();
        int selected = 1;
        for (int i = 0; i < VodCache.LIMITS.length; i++) {
            choices.add(size(VodCache.LIMITS[i]));
            if (cache.limit() == VodCache.LIMITS[i]) selected = i;
        }
        TvDialogs.singleChoice(this, getString(R.string.cache_limit), choices, selected,
                position -> cache.setLimit(VodCache.LIMITS[position]));
    }
}
