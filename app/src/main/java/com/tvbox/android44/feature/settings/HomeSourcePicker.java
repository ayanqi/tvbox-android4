package com.tvbox.android44.feature.settings;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.repository.HomeSourceBenchmark;
import com.tvbox.android44.data.repository.HomeSourceBenchmark.Probe;
import com.tvbox.android44.domain.model.ApiLine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Shared selection dialog for the first visit and the video interface settings. */
public final class HomeSourcePicker {
    public interface Listener {
        void onClosed(ApiLine selected);
    }

    private final Activity activity;
    private final List<ApiLine> sources;
    private final ApiLine current;
    private final Listener listener;
    private final AlertDialog dialog;
    private final ListView list;
    private final TextView summary;
    private final View scanButton;
    private final ProgressBar progress;
    private final View back;
    private final SourceAdapter adapter = new SourceAdapter();
    private final Map<String, Probe> probes = new HashMap<>();
    private final HomeSourceBenchmark benchmark;
    private boolean testing;
    private boolean notify = true;
    private ApiLine selected;
    private String recommended;
    private CancelScope scan;
    private int availableCount;

    public HomeSourcePicker(Activity activity, List<ApiLine> sources, ApiLine current,
                            boolean onboarding, Listener listener) {
        this.activity = activity;
        this.sources = new ArrayList<>(sources);
        this.current = current;
        this.listener = listener;
        TvBoxApp app = TvBoxApp.get();
        benchmark = new HomeSourceBenchmark(app.executors().sourceRequests(), app.executors()::main);

        View content = LayoutInflater.from(activity).inflate(R.layout.dialog_home_source_picker, null);
        list = content.findViewById(R.id.source_picker_list);
        summary = content.findViewById(R.id.source_picker_summary);
        progress = content.findViewById(R.id.source_picker_progress);
        scanButton = content.findViewById(R.id.source_picker_scan);
        back = content.findViewById(R.id.source_picker_back);
        ((TextView) back).setText(onboarding ? R.string.source_picker_skip : R.string.source_picker_back);
        adapter.entries.addAll(this.sources);
        list.setAdapter(adapter);
        list.setOnKeyListener((view, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                (code == KeyEvent.KEYCODE_DPAD_LEFT ? scanButton : back).requestFocus();
            }
            return true;
        });
        list.setOnItemClickListener((parent, row, position, id) -> {
            if (testing) return;
            selected = adapter.entries.get(position);
            dialogDismiss();
        });
        progress.setMax(Math.max(1, sources.size()));
        scanButton.setOnClickListener(view -> startScan());
        back.setOnClickListener(view -> dialogDismiss());
        dialog = new AlertDialog.Builder(activity, R.style.TvDialog).setView(content).create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(ignored -> {
            if (scan != null) scan.cancel();
            if (notify) listener.onClosed(selected);
        });
        renderSummary();
    }

    public void show(boolean autoScan) {
        dialog.show();
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int width = Math.min((int) (metrics.widthPixels * 0.91f), Math.round(620 * metrics.density));
        list.getLayoutParams().height = Math.min((int) (metrics.heightPixels * 0.45f),
                Math.round(300 * metrics.density));
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (autoScan) startScan();
        else if (sources.isEmpty()) back.requestFocus();
        else focusSource(current == null ? null : current.id);
    }

    public void close() {
        notify = false;
        if (scan != null) scan.cancel();
        dialogDismiss();
    }

    private void dialogDismiss() { dialog.dismiss(); }

    private void startScan() {
        if (testing || sources.isEmpty()) return;
        testing = true;
        probes.clear();
        recommended = null;
        availableCount = 0;
        progress.setProgress(0);
        progress.setVisibility(View.VISIBLE);
        list.setEnabled(false);
        list.setFocusable(false);
        scanButton.setEnabled(false);
        scanButton.setFocusable(false);
        back.requestFocus();
        adapter.notifyDataSetChanged();
        renderSummary();
        scan = benchmark.scan(sources, new HomeSourceBenchmark.Listener() {
            @Override public void onProgress(Probe result) {
                if (!dialog.isShowing()) return;
                probes.put(result.source.id, result);
                if (result.status == HomeSourceBenchmark.Status.AVAILABLE) availableCount++;
                progress.setProgress(probes.size());
                adapter.notifyDataSetChanged();
                renderSummary();
            }

            @Override public void onComplete(List<Probe> ranked) {
                if (!dialog.isShowing()) return;
                testing = false;
                adapter.entries.clear();
                for (Probe result : ranked) adapter.entries.add(result.source);
                if (availableCount > 0) recommended = ranked.get(0).source.id;
                adapter.notifyDataSetChanged();
                progress.setVisibility(View.GONE);
                list.setEnabled(true);
                list.setFocusableInTouchMode(true);
                scanButton.setEnabled(true);
                scanButton.setFocusable(true);
                renderSummary();
                if (recommended != null) focusSource(recommended);
                else scanButton.requestFocus();
            }
        });
    }

    private void focusSource(String id) {
        int position = 0;
        for (int i = 0; i < adapter.entries.size(); i++) {
            if (adapter.entries.get(i).id.equals(id)) {
                position = i;
                break;
            }
        }
        list.requestFocus();
        list.setSelection(position);
    }

    private void renderSummary() {
        String caption = current == null ? activity.getString(R.string.source_none_enabled_hint)
                : activity.getString(R.string.source_picker_current, current.name);
        if (testing || !probes.isEmpty()) {
            caption += "\n" + activity.getString(R.string.source_picker_progress, probes.size(), sources.size(), availableCount);
            if (!testing && availableCount == 0) caption += "\n" + activity.getString(R.string.source_picker_no_available);
        }
        summary.setText(caption);
    }

    private final class SourceAdapter extends BaseAdapter {
        final List<ApiLine> entries = new ArrayList<>();

        @Override public int getCount() { return entries.size(); }
        @Override public ApiLine getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView == null ? LayoutInflater.from(activity)
                    .inflate(R.layout.item_source_picker, parent, false) : convertView;
            TextView name = row.findViewById(R.id.source_picker_name);
            TextView status = row.findViewById(R.id.source_picker_status);
            ApiLine source = getItem(position);
            String label = source.builtIn ? source.name : activity.getString(R.string.source_picker_custom, source.name);
            if (current != null && source.id.equals(current.id)) {
                label = activity.getString(R.string.source_picker_selected, label);
            }
            name.setText(label);
            Probe probe = probes.get(source.id);
            String statusText = probeLabel(probe);
            if (source.id.equals(recommended)) {
                statusText = activity.getString(R.string.source_picker_recommended, statusText);
            }
            status.setText(statusText);
            return row;
        }

        private String probeLabel(Probe probe) {
            if (probe == null) return testing ? activity.getString(R.string.source_picker_waiting) : "";
            switch (probe.status) {
                case AVAILABLE: return activity.getString(R.string.source_picker_millis, probe.elapsedMs);
                case EMPTY: return activity.getString(R.string.source_picker_empty);
                case TIMEOUT: return activity.getString(R.string.source_picker_timeout);
                default: return activity.getString(R.string.source_picker_failed);
            }
        }
    }
}
