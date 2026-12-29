package com.tvbox.android44.feature.settings;

import android.content.Context;
import android.content.Intent;

import com.tvbox.android44.R;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.repository.UpdateRepository;
import com.tvbox.android44.domain.model.AppUpdate;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

/** Process-wide OTA state. Access and callbacks are on the main thread. */
public final class UpdateDownload {
    private final Context context;
    private final UpdateRepository repository;
    private final Set<Runnable> listeners = new LinkedHashSet<>();
    private AppUpdate active;
    private UpdateRepository.CheckHandle handle;
    private File apk;
    private boolean installPromptPending;
    private String message;
    private int percent = -1;

    public UpdateDownload(Context context, UpdateRepository repository) {
        this.context = context.getApplicationContext();
        this.repository = repository;
    }

    public boolean isActive() { return active != null; }
    public int percent() { return percent; }
    public String message() { return message; }
    public File apk() { return apk != null && apk.isFile() ? apk : null; }
    public boolean hasPendingInstallPrompt() { return installPromptPending && apk() != null; }
    public void markInstallPromptShown() { installPromptPending = false; }
    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }

    public void start(AppUpdate update) {
        if (active != null) return;
        active = update;
        apk = null;
        installPromptPending = false;
        message = null;
        percent = -1;
        try {
            if (context.startService(serviceIntent()) == null) {
                serviceUnavailable();
                return;
            }
        } catch (IllegalStateException | SecurityException error) {
            serviceUnavailable();
            return;
        }
        notifyListeners();
    }

    void startTransfer() {
        final AppUpdate update = active;
        if (update == null || handle != null) return;
        handle = repository.download(update, new UpdateRepository.DownloadCallback() {
            @Override public void onProgress(long downloaded, long total) {
                int next = total <= 0 ? -1 : (int) Math.min(100, 100.0 * downloaded / total);
                if (percent == next) return;
                percent = next;
                notifyListeners();
            }

            @Override public void onDone(Result<File> result) {
                apk = result.isSuccess() ? result.data() : null;
                installPromptPending = apk() != null;
                if (installPromptPending) finish(null);
                else finish(result.isFailure() ? result.asFailure().userMessage
                        : context.getString(R.string.ota_download_failed));
            }
        });
    }

    public void cancel() {
        if (active == null) return;
        finish(context.getString(R.string.ota_download_cancelled));
    }

    void serviceUnavailable() {
        finish(context.getString(R.string.ota_background_unavailable));
    }

    private void finish(String detail) {
        if (handle != null) handle.cancel();
        handle = null;
        active = null;
        message = detail;
        percent = -1;
        context.stopService(serviceIntent());
        notifyListeners();
    }

    private Intent serviceIntent() { return new Intent(context, UpdateDownloadService.class); }

    private void notifyListeners() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }
}
