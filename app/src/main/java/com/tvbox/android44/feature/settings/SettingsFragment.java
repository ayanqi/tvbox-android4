package com.tvbox.android44.feature.settings;

import android.app.Activity;
import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Build;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.tvbox.android44.BuildConfig;
import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.feature.player.PlayerOptionsDialog;
import com.tvbox.android44.feature.player.VideoDecoderPreference;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.FocusUtils;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.common.ui.LanQrDialog;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.repository.UpdateRepository;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.AiProvider;
import com.tvbox.android44.domain.model.AppUpdate;
import com.tvbox.android44.domain.model.LineHealth;
import com.tvbox.android44.feature.main.MainActivity;

import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * 设置页（文档 09 §1/§6/§9）：
 * - 主题/字体重建后全局生效；切换视频源时刷新首页。
 * - 自定义接口：名称/URL 校验 + 轻量列表请求测试，测试失败需二次确认才保存。
 * - API Key 只显示掩码，明文仅经扫码会话写入。
 * - 扫码会话只在弹窗期间运行，关闭/停止即释放端口；关闭后焦点回到入口按钮。
 * - OTA：手动检查 → 确认 → 下载进度 → 大小/SHA-256 校验（仓库内）→ FileProvider 安装；
 *   API 26+ 先检查未知来源安装权限。
 */
public class SettingsFragment extends Fragment {

    private static final int REQUEST_SAVE_APK_STORAGE = 4107;
    private static final int[] LEFT_ROWS = {
            R.id.settings_font, R.id.settings_shortcut_hints, R.id.settings_auto_line,
            R.id.settings_intro_skip, R.id.settings_outro_skip, R.id.settings_vod_wait, R.id.settings_vod_ad_skip,
            R.id.settings_decoder_mode, R.id.settings_playback_clock, R.id.settings_playback_progress,
            R.id.settings_cache_manager, R.id.settings_stats, R.id.settings_stats_clear
    };
    private static final int[] RIGHT_ROWS = {
            R.id.settings_api, R.id.settings_default_apis, R.id.settings_api_manage, R.id.settings_api_qr,
            R.id.settings_douban_hot,
            R.id.settings_ai_provider, R.id.settings_ai_key, R.id.settings_ai_qr,
            R.id.settings_check_toggle, R.id.settings_update_action
    };
    private SettingsTvWorkspace workspace;

    private SettingsRow btnFont;
    private SettingsRow btnApi;
    private SettingsRow btnAiProvider;
    private SettingsRow btnAiKey;
    private SettingsRow btnAiQr;
    private SettingsRow btnAutoLine;
    private SettingsRow btnIntroSkip;
    private SettingsRow btnVodWait;
    private SettingsRow btnVodAdSkip;
    private android.app.Dialog playbackSettingsDialog;
    private SettingsRow btnCheckToggle;
    private SettingsRow btnUpdateAction;
    private TextView otaStatus;
    private ProgressBar otaProgress;
    private TextView btnIptv;

    private ConfigHttpServer configServer;
    private AlertDialog qrDialog;
    private HomeSourcePicker sourcePicker;
    private View qrReturnTo;
    private UpdateRepository.CheckHandle updateHandle;
    private File downloadedApk;
    private final Runnable updateProgressListener = this::renderUpdateDownload;
    private boolean savingApk;
    private AppUpdate pendingStartupUpdate;
    private int viewGeneration;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        final int generation = ++viewGeneration;
        ScrollView settingsScroll = (ScrollView) inflater.inflate(R.layout.fragment_settings, container, false);
        Configuration config = getResources().getConfiguration();
        boolean tv = (config.uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                || config.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH;
        if (tv || (config.orientation == Configuration.ORIENTATION_LANDSCAPE
                && getResources().getBoolean(R.bool.settings_two_columns))) {
            workspace = new SettingsTvWorkspace(inflater, container, settingsScroll,
                    savedInstanceState == null ? 0 : savedInstanceState.getInt("settingsCategory"));
        }
        View root = workspace == null ? settingsScroll : workspace.root();
        TextView back = root.findViewById(R.id.settings_back_home);
        TvUi.leadingIcon(back, R.drawable.tv_ic_back);
        back.setContentDescription(getString(R.string.settings_back_home));
        back.setOnClickListener(view -> requireActivity().onBackPressed());
        ((TextView) root.findViewById(R.id.settings_header_version))
                .setText(getString(R.string.tv_release_version, BuildConfig.VERSION_NAME));
        btnFont = root.findViewById(R.id.settings_font);
        btnFont.setStepper(
                getString(R.string.font_size_sp, TvBoxApp.get().settings().fontSizeSp()),
                v -> adjustFontSize(-SettingsRepository.FONT_SIZE_STEP_SP),
                v -> adjustFontSize(SettingsRepository.FONT_SIZE_STEP_SP));
        btnApi = root.findViewById(R.id.settings_api);
        btnAiProvider = root.findViewById(R.id.settings_ai_provider);
        btnAiKey = root.findViewById(R.id.settings_ai_key);
        btnAiQr = root.findViewById(R.id.settings_ai_qr);
        btnAutoLine = root.findViewById(R.id.settings_auto_line);
        btnIntroSkip = root.findViewById(R.id.settings_intro_skip);
        btnIntroSkip.setOnClickListener(v -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            playbackSettingsDialog = PlayerOptionsDialog.editDefaultIntro(requireActivity(), settings.defaultIntroSeconds(), seconds -> {
                settings.setDefaultIntroSeconds(seconds);
                if (getView() != null) refresh();
            });
            playbackSettingsDialog.setOnDismissListener(dialog -> playbackSettingsDialog = null);
        });
        root.findViewById(R.id.settings_outro_skip).setOnClickListener(v -> {
            SettingsRepository repo = TvBoxApp.get().settings();
            playbackSettingsDialog = PlayerOptionsDialog.editDefaultSkip(requireActivity(), true,
                    repo.defaultOutroSeconds(), seconds -> {
                        repo.setDefaultOutroSeconds(seconds);
                        if (getView() != null) refresh();
                    });
        });
        btnVodWait = root.findViewById(R.id.settings_vod_wait);
        btnVodWait.setOnClickListener(v -> editVodWait());
        btnVodAdSkip = root.findViewById(R.id.settings_vod_ad_skip);
        btnVodAdSkip.setOnClickListener(v -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setVodAdSkip(!settings.vodAdSkip());
            refresh();
        });
        btnCheckToggle = root.findViewById(R.id.settings_check_toggle);
        root.findViewById(R.id.settings_decoder_mode).setOnClickListener(view -> pickDecoder());
        root.findViewById(R.id.settings_playback_clock).setOnClickListener(view -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setShowPlaybackClock(!settings.showPlaybackClock());
            refresh();
        });
        root.findViewById(R.id.settings_cache_manager).setOnClickListener(view ->
                startActivity(new Intent(requireContext(), com.tvbox.android44.feature.cache.VodCacheActivity.class)));
        root.findViewById(R.id.settings_playback_progress).setOnClickListener(view -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setShowPlaybackProgress(!settings.showPlaybackProgress());
            refresh();
        });
        root.findViewById(R.id.settings_shortcut_hints).setOnClickListener(view -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setShowShortcutHints(!settings.showShortcutHints());
            if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).refreshShortcutHints();
            refresh();
        });
        root.findViewById(R.id.settings_douban_hot).setOnClickListener(view -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setShowDoubanHot(!settings.showDoubanHot());
            refresh();
        });
        btnUpdateAction = root.findViewById(R.id.settings_update_action);
        otaStatus = root.findViewById(R.id.settings_ota_status);
        otaProgress = root.findViewById(R.id.settings_ota_progress);
        btnIptv = root.findViewById(R.id.settings_iptv);

        btnApi.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickApi();
            }
        });
        root.findViewById(R.id.settings_default_apis).setOnClickListener(view -> {
            SettingsRepository settings = TvBoxApp.get().settings();
            settings.setUseDefaultApis(!settings.useDefaultApis());
            onVodSourcesChanged();
        });
        root.findViewById(R.id.settings_api_manage).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                manageCustomApis();
            }
        });
        root.findViewById(R.id.settings_api_qr).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showQrDialog(ConfigHttpServer.Mode.API, v);
            }
        });
        btnAiProvider.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickAiProvider();
            }
        });
        btnAiKey.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showKeyInfo();
            }
        });
        btnAiQr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showQrDialog(ConfigHttpServer.Mode.AI, v);
            }
        });
        btnAutoLine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsRepository s = TvBoxApp.get().settings();
                s.setAutoLineSwitch(!s.autoLineSwitch());
                refresh();
            }
        });
        root.findViewById(R.id.settings_stats).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showStats();
            }
        });
        root.findViewById(R.id.settings_stats_clear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TvDialogs.confirm(getActivity(), "清空线路统计",
                        "确定清空全部线路健康统计吗？清空后播放管家需要重新积累数据。",
                        new TvDialogs.ConfirmListener() {
                            @Override
                            public void onConfirm() {
                                TvBoxApp.get().health().clearAll(new com.tvbox.android44.data.local.HealthStore.Callback() {
                                    @Override public void onComplete(boolean success) {
                                        if (isAdded() && getView() != null && !isHidden() && generation == viewGeneration) toast(getString(success
                                                ? R.string.health_cleared : R.string.health_clear_failed));
                                    }
                                });
                            }
                        });
            }
        });
        btnCheckToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsRepository s = TvBoxApp.get().settings();
                s.setCheckUpdateOnStart(!s.checkUpdateOnStart());
                refresh();
            }
        });
        btnUpdateAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onUpdateActionClicked();
            }
        });
        btnIptv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editUrl("IPTV 地址", TvBoxApp.get().settings().iptvUrl(),
                        new OnUrlSaved() {
                            @Override
                            public void onSaved(String url) {
                                TvBoxApp.get().settings().setIptvUrl(url);
                                refresh();
                            }
                        });
            }
        });
        root.findViewById(R.id.settings_iptv_test).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                testIptv();
            }
        });

        btnUpdateAction.setValue(getString(R.string.current_version, BuildConfig.VERSION_NAME));
        refresh();

        // 遥控器兜底：进入设置页时若无焦点则落到第一个可操作控件
        root.post(new Runnable() {
            @Override
            public void run() {
                View root = getView();
                if (root != null && root.isShown() && root.findFocus() == null) {
                    View first = FocusUtils.firstFocusable(root);
                    if (first != null) {
                        first.requestFocus();
                    }
                }
            }
        });
        return root;
    }

    /** Vertical moves are deterministic within a column; only horizontal moves cross columns. */
    public boolean handleDirectionKey(KeyEvent event, View focused) {
        View root = getView();
        if (event.getAction() != KeyEvent.ACTION_DOWN || focused == null || root == null
                || isHidden() || root.getVisibility() != View.VISIBLE) return false;
        int code = event.getKeyCode();
        boolean vertical = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        if (!vertical && code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;

        if (focused.getId() == R.id.nav_settings && code == KeyEvent.KEYCODE_DPAD_DOWN) {
            requestRemoteFocus(root, R.id.settings_back_home);
            return true;
        }
        int step = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
        int id = focused.getId();
        if (id == R.id.settings_back_home) {
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                View nav = root.getRootView().findViewById(R.id.nav_settings);
                if (nav != null) nav.requestFocus();
            } else if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                requestRemoteFocus(root, workspace == null ? LEFT_ROWS[0] : workspace.entry());
            }
            return true;
        }
        if (workspace != null) return workspace.move(id, code);
        if (id == R.id.settings_font_minus && code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            requestRemoteFocus(root, R.id.settings_font_plus);
            return true;
        }
        if (id == R.id.settings_font_plus && code == KeyEvent.KEYCODE_DPAD_LEFT) {
            requestRemoteFocus(root, R.id.settings_font_minus);
            return true;
        }
        int rowId = navigationRowId(id);
        int index = indexOf(LEFT_ROWS, rowId);
        boolean left = index >= 0;
        if (!left) index = indexOf(RIGHT_ROWS, rowId);
        if (index < 0) return false;
        int[] rows = left ? LEFT_ROWS : RIGHT_ROWS;
        if (vertical) {
            for (int i = index + step; i >= 0 && i < rows.length; i += step) {
                if (requestRemoteFocus(root, rows[i])) return true;
            }
            if (left && step > 0) {
                for (int target : RIGHT_ROWS) if (requestRemoteFocus(root, target)) return true;
            } else if (!left && step < 0) {
                for (int i = LEFT_ROWS.length - 1; i >= 0; i--) {
                    if (requestRemoteFocus(root, LEFT_ROWS[i])) return true;
                }
            }
            if (step < 0) requestRemoteFocus(root, R.id.settings_back_home);
        }
        return true;
    }

    private static int indexOf(int[] rows, int id) {
        for (int i = 0; i < rows.length; i++) if (rows[i] == id) return i;
        return -1;
    }

    static int navigationRowId(int id) {
        return id == R.id.settings_font_minus || id == R.id.settings_font_plus
                ? R.id.settings_font : id;
    }

    public int entryFocusId() {
        return workspace == null ? R.id.settings_api : workspace.entry();
    }

    public void revealRow(int id) {
        if (workspace != null) workspace.revealRow(id);
    }

    @Override public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (workspace != null) outState.putInt("settingsCategory", workspace.category());
    }

    private boolean requestRemoteFocus(View root, int id) {
        View button = root.findViewById(id);
        if (id == R.id.settings_font && button instanceof SettingsRow) {
            return ((SettingsRow) button).focusPrimaryControl();
        }
        return button != null && button.getVisibility() == View.VISIBLE
                && button.isEnabled() && button.requestFocus();
    }

    private void editVodWait() {
        SettingsRepository settings = TvBoxApp.get().settings();
        View form = getLayoutInflater().inflate(R.layout.dialog_vod_buffer_wait, null);
        android.widget.EditText startup = form.findViewById(R.id.vod_startup_seconds);
        android.widget.EditText buffer = form.findViewById(R.id.vod_buffer_seconds);
        startup.setText(String.valueOf(settings.vodStartupWaitSeconds()));
        buffer.setText(String.valueOf(settings.vodBufferWaitSeconds()));
        AlertDialog dialog = new AlertDialog.Builder(requireContext(), R.style.TvDialog)
                .setTitle(R.string.settings_vod_wait)
                .setView(form)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm, null)
                .create();
        playbackSettingsDialog = dialog;
        dialog.setOnDismissListener(v -> playbackSettingsDialog = null);
        dialog.show();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int startupSeconds = readWaitSeconds(startup, AppConstants.VOD_STARTUP_WAIT_MIN_SECONDS);
            if (startupSeconds < 0) return;
            int bufferSeconds = readWaitSeconds(buffer, AppConstants.VOD_BUFFER_WAIT_MIN_SECONDS);
            if (bufferSeconds < 0) return;
            settings.setVodWaitSeconds(startupSeconds, bufferSeconds);
            dialog.dismiss();
            refresh();
        });
    }

    private int readWaitSeconds(android.widget.EditText input, int minimum) {
        int seconds;
        try {
            seconds = Integer.parseInt(input.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            seconds = -1;
        }
        if (seconds >= minimum && seconds <= AppConstants.VOD_WAIT_MAX_SECONDS) return seconds;
        input.setError(getString(R.string.settings_vod_wait_range, minimum, AppConstants.VOD_WAIT_MAX_SECONDS));
        input.requestFocus();
        return -1;
    }

    private void refresh() {
        SettingsRepository s = TvBoxApp.get().settings();
        int fontSizeSp = s.fontSizeSp();
        boolean canDecrease = fontSizeSp > SettingsRepository.FONT_SIZE_MIN_SP;
        boolean canIncrease = fontSizeSp < SettingsRepository.FONT_SIZE_MAX_SP;
        View root = btnFont.getRootView();
        View focused = root.findFocus();
        btnFont.setValue(getString(R.string.font_size_sp, fontSizeSp));
        btnFont.setStepperEnabled(canDecrease, canIncrease);
        ApiLine currentApi = s.currentApi();
        btnApi.setValue(currentApi == null ? getString(R.string.source_none_selected) : currentApi.name);
        AiProvider provider = s.aiProvider();
        btnAiProvider.setValue(provider == null ? getString(R.string.not_selected) : provider.name);
        btnAiKey.setValue(SettingsRepository.maskKey(s.aiApiKey()));
        btnAutoLine.setValue(getString(s.autoLineSwitch() ? R.string.enabled : R.string.disabled));
        btnIntroSkip.setValue(PlayerOptionsDialog.introLabel(requireContext(), s.defaultIntroSeconds()));
        btnVodWait.setValue(getString(R.string.settings_vod_wait_value,
                s.vodStartupWaitSeconds(), s.vodBufferWaitSeconds()));
        btnVodAdSkip.setValue(getString(s.vodAdSkip() ? R.string.enabled : R.string.disabled));
        btnCheckToggle.setValue(getString(s.checkUpdateOnStart() ? R.string.enabled : R.string.disabled));
        btnIptv.setText(getString(R.string.iptv_url_label, s.iptvUrl()));
        if (!canDecrease && focused != null && focused.getId() == R.id.settings_font_minus) {
            requestRemoteFocus(root, R.id.settings_font_plus);
        } else if (!canIncrease && focused != null && focused.getId() == R.id.settings_font_plus) {
            requestRemoteFocus(root, R.id.settings_font_minus);
        }
        ((SettingsRow) root.findViewById(R.id.settings_outro_skip)).setValue(
                PlayerOptionsDialog.introLabel(requireContext(), s.defaultOutroSeconds()));
        ((SettingsRow) root.findViewById(R.id.settings_default_apis)).setToggleState(s.useDefaultApis());
        ((SettingsRow) root.findViewById(R.id.settings_decoder_mode)).setValue(
                getString(DECODER_LABELS[VideoDecoderPreference.fromStorage(s.videoDecoderPreference()).ordinal()]));
        showOptionState(root, R.id.settings_playback_clock, s.showPlaybackClock());
        showOptionState(root, R.id.settings_playback_progress, s.showPlaybackProgress());
        showOptionState(root, R.id.settings_shortcut_hints, s.showShortcutHints());
        showOptionState(root, R.id.settings_douban_hot, s.showDoubanHot());
    }

    private static final int[] DECODER_LABELS = {
            R.string.settings_decoder_auto, R.string.settings_decoder_hardware, R.string.settings_decoder_software
    };

    private void showOptionState(View root, int id, boolean value) {
        ((SettingsRow) root.findViewById(id)).setValue(getString(value ? R.string.enabled : R.string.disabled));
    }

    private void pickDecoder() {
        SettingsRepository settings = TvBoxApp.get().settings();
        List<String> labels = new ArrayList<>();
        for (int label : DECODER_LABELS) labels.add(getString(label));
        playbackSettingsDialog = TvDialogs.singleChoice(requireActivity(), getString(R.string.settings_decoder_mode),
                labels, VideoDecoderPreference.fromStorage(settings.videoDecoderPreference()).ordinal(), index -> {
                    settings.setVideoDecoderPreference(VideoDecoderPreference.values()[index].name());
                    refresh();
                });
        playbackSettingsDialog.setOnDismissListener(dialog -> playbackSettingsDialog = null);
    }

    // ===== 外观 =====

    /** +/- 立即写入并重建页面，让新字号在所有页面生效；设置分类和按钮焦点会被恢复。 */
    private void adjustFontSize(int deltaSp) {
        SettingsRepository settings = TvBoxApp.get().settings();
        int before = settings.fontSizeSp();
        int after = settings.adjustFontSize(deltaSp);
        if (after == before) return;
        refresh();
        recreateActivity();
    }

    /** 字体经 attachBaseContext 生效，需重建 Activity；设置页所在页签会被恢复。 */
    private void recreateActivity() {
        Activity activity = getActivity();
        if (activity != null) {
            activity.recreate();
        }
    }

    // ===== 视频源 =====

    private void pickApi() {
        if (sourcePicker != null) return;
        refresh();
        SettingsRepository settings = TvBoxApp.get().settings();
        List<ApiLine> sources = settings.allApis();
        if (sources.isEmpty()) {
            toast(getString(R.string.source_none_enabled_hint));
            return;
        }
        sourcePicker = new HomeSourcePicker(requireActivity(), sources, settings.currentApi(), false, selected -> {
            sourcePicker = null;
            if (getView() == null || isHidden() || !(getActivity() instanceof MainActivity)) return;
            if (selected != null) ((MainActivity) requireActivity()).chooseHomeSource(selected);
            refresh();
            btnApi.requestFocus();
        });
        sourcePicker.show(false);
    }

    private void closeSourcePicker() {
        HomeSourcePicker picker = sourcePicker;
        sourcePicker = null;
        if (picker != null) picker.close();
    }

    private void manageCustomApis() {
        final List<ApiLine> customs = TvBoxApp.get().settings().customApis();
        if (customs.isEmpty()) {
            toast("暂无自定义接口，请先扫码添加接口");
            return;
        }
        List<String> names = new ArrayList<String>();
        for (ApiLine a : customs) {
            names.add(a.name + "\n" + a.baseUrl);
        }
        TvDialogs.singleChoice(getActivity(), getString(R.string.manage_custom_sources), names, -1,
                new TvDialogs.ChoiceListener() {
                    @Override
                    public void onChoice(int index) {
                        final ApiLine target = customs.get(index);
                        showCustomApiActions(target);
                    }
                });
    }

    private void showCustomApiActions(ApiLine target) {
        ApiLine current = TvBoxApp.get().settings().currentApi();
        boolean wasCurrent = current != null && target.id.equals(current.id);
        AlertDialog.Builder dialog = new AlertDialog.Builder(requireActivity(), R.style.TvDialog)
                .setTitle(target.name)
                .setMessage(wasCurrent ? getString(R.string.settings_home_source) : target.baseUrl)
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.settings_delete_custom_source, (d, which) ->
                        TvDialogs.confirm(requireActivity(), getString(R.string.settings_delete_custom_source),
                                "确定删除「" + target.name + "」吗？"
                                        + (wasCurrent ? "\n" + getString(R.string.source_remove_current_hint) : ""),
                                () -> {
                                    TvBoxApp.get().settings().removeCustomApi(target.id);
                                    onVodSourcesChanged();
                                }));
        if (!wasCurrent) dialog.setPositiveButton(R.string.settings_set_as_home_source, (d, which) -> {
            if (getActivity() instanceof MainActivity) ((MainActivity) requireActivity()).chooseHomeSource(target);
            if (getView() != null) refresh();
        });
        AlertDialog shown = dialog.show();
        shown.getButton(wasCurrent ? AlertDialog.BUTTON_NEGATIVE : AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    private void onVodSourcesChanged() {
        if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).onVodSourcesChanged();
        if (getView() != null) refresh();
        if (TvBoxApp.get().settings().currentApi() == null) toast(getString(R.string.source_none_enabled_hint));
    }

    // ===== AI =====

    private void pickAiProvider() {
        final List<AiProvider> providers = SettingsRepository.AI_PROVIDERS;
        List<String> names = new ArrayList<String>();
        int checked = -1;
        String currentId = TvBoxApp.get().settings().aiProviderId();
        for (int i = 0; i < providers.size(); i++) {
            names.add(providers.get(i).name);
            if (providers.get(i).id.equals(currentId)) {
                checked = i;
            }
        }
        names.add(getString(R.string.ai_custom_provider));
        if (AiProvider.CUSTOM_ID.equals(currentId)) checked = providers.size();
        final int finalChecked = Math.max(0, checked);
        TvDialogs.singleChoice(getActivity(), "AI 提供方", names, finalChecked,
                new TvDialogs.ChoiceListener() {
                    @Override
                    public void onChoice(int index) {
                        SettingsRepository s = TvBoxApp.get().settings();
                        if (index == providers.size()) {
                            if (s.customAiProvider() != null) {
                                s.setAiProvider(AiProvider.CUSTOM_ID);
                                refresh();
                            } else {
                                showQrDialog(ConfigHttpServer.Mode.AI, btnAiProvider);
                            }
                            return;
                        }
                        AiProvider picked = providers.get(index);
                        s.setAiProvider(picked.id);
                        if (s.aiModel().isEmpty()) {
                            s.setAiModel(picked.defaultModel);
                        }
                        refresh();
                    }
                });
    }

    private void showKeyInfo() {
        String masked = SettingsRepository.maskKey(TvBoxApp.get().settings().aiApiKey());
        new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle("API Key")
                .setMessage("当前：" + masked + "\n\n出于安全考虑，电视端不提供明文输入和展示，"
                        + "请使用「扫码配置 AI」在手机端填写。")
                .setPositiveButton("知道了", null)
                .setNeutralButton("扫码配置", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (isAdded() && btnAiQr != null) {
                            showQrDialog(ConfigHttpServer.Mode.AI, btnAiQr);
                        }
                    }
                })
                .show();
    }

    // ===== 播放管家 =====

    private void showStats() {
        final int generation = viewGeneration;
        TvBoxApp.get().health().readStats(new com.tvbox.android44.data.local.HealthStore.StatsCallback() {
            @Override public void onStats(List<LineHealth> stats) {
                if (isAdded() && getView() != null && !isHidden() && generation == viewGeneration) renderStats(stats);
            }
        });
    }

    private void renderStats(List<LineHealth> stats) {
        StringBuilder sb = new StringBuilder();
        if (stats.isEmpty()) {
            sb.append("暂无线路统计，播放后自动积累。");
        } else {
            for (LineHealth h : stats) {
                sb.append(h.key).append('\n');
                sb.append("  成功 ").append(h.successCount)
                        .append(" · 失败 ").append(h.failCount)
                        .append(" · 卡顿 ").append(h.slowCount);
                double rate = h.successRate();
                if (rate >= 0) {
                    sb.append(" · 成功率 ").append((int) Math.round(rate * 100)).append('%');
                }
                if (h.cooldownUntil > System.currentTimeMillis()) {
                    sb.append("（冷却中）");
                }
                sb.append('\n');
            }
        }
        TextView text = new TextView(getActivity());
        text.setText(sb.toString().trim());
        text.setTextColor(0xFFF4F5F7);
        text.setTextSize(12);
        int pad = (int) (getResources().getDisplayMetrics().density * 16);
        text.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(getActivity());
        scroll.addView(text);
        new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle("线路统计（最近 30 天，最多 300 条）")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }

    // ===== OTA =====

    public void offerStartupUpdate(AppUpdate update) {
        if (TvBoxApp.get().updateDownload().isActive() || TvBoxApp.get().updateDownload().apk() != null) return;
        pendingStartupUpdate = update;
        if (isAdded() && getView() != null && !isHidden()) {
            pendingStartupUpdate = null;
            revealRow(R.id.settings_update_action);
            confirmUpdate(update);
        }
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        TvBoxApp.get().sourceCatalog().whenCacheLoaded(() -> {
            if (getView() == view) refresh();
        });
        if (pendingStartupUpdate != null) offerStartupUpdate(pendingStartupUpdate);
    }

    private void onUpdateActionClicked() {
        UpdateDownload download = TvBoxApp.get().updateDownload();
        if (download.isActive()) {
            TvDialogs.confirm(requireActivity(), getString(R.string.ota_cancel_download),
                    getString(R.string.ota_cancel_download_question), download::cancel);
            return;
        }
        downloadedApk = download.apk();
        if (downloadedApk != null) {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) requireActivity()).showDownloadedUpdateOptions();
            }
            return;
        }
        checkUpdate();
    }

    private void checkUpdate() {
        if (updateHandle != null) updateHandle.cancel();
        setOtaStatus("正在检查更新…", true);
        btnUpdateAction.setLabel(R.string.checking_update);
        updateHandle = TvBoxApp.get().updates().check(new UpdateRepository.CheckCallback() {
            @Override
            public void onResult(Result<AppUpdate> result) {
                updateHandle = null;
                if (!isAdded() || getView() == null) {
                    return;
                }
                if (result.isSuccess() && result.data() != null) {
                    setOtaStatus(null, false);
                    btnUpdateAction.setLabel(R.string.check_update);
                    confirmUpdate(result.data());
                    return;
                }
                btnUpdateAction.setLabel(R.string.check_update);
                String message = result.asFailure() != null
                        ? result.asFailure().userMessage : "检查失败";
                // 手动检查失败显示明确错误（含“已是最新版本”提示），无需常驻状态行
                setOtaStatus(null, false);
                toast(message);
            }
        });
    }

    private void confirmUpdate(final AppUpdate update) {
        StringBuilder message = new StringBuilder();
        message.append("发现新版本 v").append(update.versionName)
                .append('\n');
        if (update.apkSize > 0) {
            message.append("大小：").append(Formatter.formatFileSize(getActivity(),
                    update.apkSize)).append('\n');
        }
        if (!update.changelog.isEmpty()) {
            message.append("更新内容：\n");
            for (String line : update.changelog) {
                message.append("· ").append(line).append('\n');
            }
        }
        message.append('\n').append(getString(R.string.ota_confirm_download));
        TvDialogs.confirm(getActivity(), "版本更新", message.toString(),
                new TvDialogs.ConfirmListener() {
                    @Override
                    public void onConfirm() {
                        downloadUpdate(update);
                    }
                });
    }

    private void downloadUpdate(final AppUpdate update) {
        TvBoxApp.get().updateDownload().start(update);
    }

    private void renderUpdateDownload() {
        if (!isAdded() || getView() == null || isHidden() || savingApk || updateHandle != null) return;
        UpdateDownload download = TvBoxApp.get().updateDownload();
        downloadedApk = download.apk();
        boolean active = download.isActive();
        otaProgress.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            int percent = download.percent();
            otaProgress.setIndeterminate(percent < 0);
            otaProgress.setProgress(Math.max(0, percent));
            btnUpdateAction.setLabel(R.string.ota_cancel_download);
            setOtaStatus(percent < 0 ? getString(R.string.downloading_update)
                    : getString(R.string.ota_download_progress, percent), true);
        } else {
            btnUpdateAction.setLabel(downloadedApk == null ? R.string.check_update : R.string.install_update);
            setOtaStatus(downloadedApk == null ? download.message()
                    : getString(R.string.ota_ready_to_install), false);
        }
    }

    public void useDownloadedUpdate(boolean install) {
        downloadedApk = TvBoxApp.get().updateDownload().apk();
        if (install) installApk();
        else saveDownloadedApk();
    }

    private void installApk() {
        if (downloadedApk == null || !downloadedApk.exists()) {
            downloadedApk = null;
            btnUpdateAction.setLabel(R.string.check_update);
            toast("安装包不存在，请重新检查更新");
            return;
        }
        UpdateRepository updates = TvBoxApp.get().updates();
        if (!updates.canRequestInstalls()) {
            showInstallPermissionOptions(updates);
            return;
        }
        try {
            updates.openInstaller(downloadedApk, this::startActivity);
        } catch (ActivityNotFoundException e) {
            android.util.Log.w("TVBOX_OTA", "Package installer unavailable", e);
            offerSaveAfterInstallFailure(R.string.ota_installer_unavailable);
        } catch (SecurityException e) {
            android.util.Log.w("TVBOX_OTA", "Package installer access blocked", e);
            offerSaveAfterInstallFailure(R.string.ota_installer_blocked);
        }
    }

    private void offerSaveAfterInstallFailure(int reason) {
        AlertDialog fallback = new AlertDialog.Builder(requireActivity(), R.style.TvDialog)
                .setTitle(R.string.ota_install_failed_title)
                .setMessage(reason)
                .setPositiveButton(R.string.save_apk, (dialog, which) -> saveDownloadedApk())
                .setNegativeButton(R.string.cancel, null)
                .show();
        fallback.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    private void showInstallPermissionOptions(final UpdateRepository updates) {
        AlertDialog dialog = new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle(R.string.install_permission_required_title)
                .setMessage(R.string.install_permission_required_message)
                .setPositiveButton(R.string.save_apk, (d, which) -> saveDownloadedApk())
                .setNeutralButton(R.string.open_install_permission_settings,
                        (d, which) -> openInstallPermissionSettings(updates))
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.show();
        if (dialog.getButton(AlertDialog.BUTTON_POSITIVE) != null) {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
        }
    }

    private void openInstallPermissionSettings(UpdateRepository updates) {
        Intent intent = updates.buildInstallsPermissionIntent();
        if (intent == null) {
            return;
        }
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast("无法打开系统设置，请手动前往应用详情授权");
        }
    }

    private void saveDownloadedApk() {
        if (!isAdded() || getContext() == null) {
            return;
        }
        if (downloadedApk == null || !downloadedApk.isFile()) {
            toast("安装包不存在，请重新检查更新");
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(getContext(),
                Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_SAVE_APK_STORAGE);
            return;
        }
        saveDownloadedApkInBackground();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_SAVE_APK_STORAGE) {
            return;
        }
        if (!isAdded() || getView() == null) {
            return;
        }
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            saveDownloadedApkInBackground();
        } else {
            toast(getString(R.string.save_apk_storage_permission_denied));
        }
    }

    private void saveDownloadedApkInBackground() {
        if (savingApk || downloadedApk == null || !downloadedApk.isFile()) {
            return;
        }
        savingApk = true;
        final File apk = downloadedApk;
        final int generation = viewGeneration;
        btnUpdateAction.setEnabled(false);
        setOtaStatus(getString(R.string.saving_apk), true);
        TvBoxApp.get().executors().disk().execute(new Runnable() {
            @Override
            public void run() {
                String savedPath = null;
                String failure = null;
                try {
                    savedPath = TvBoxApp.get().updates().saveApkToDownloads(apk);
                } catch (Exception e) {
                    failure = e.getMessage() == null ? "未知错误" : e.getMessage();
                }
                final String resultPath = savedPath;
                final String error = failure;
                TvBoxApp.get().executors().main(new Runnable() {
                    @Override
                    public void run() {
                        savingApk = false;
                        if (!isAdded() || getView() == null || generation != viewGeneration) {
                            return;
                        }
                        btnUpdateAction.setEnabled(true);
                        if (error != null) {
                            setOtaStatus(getString(R.string.save_apk_failed, error), false);
                            toast("保存安装包失败");
                            return;
                        }
                        setOtaStatus(getString(R.string.saved_apk_to_downloads, resultPath), false);
                        toast("安装包已保存到下载目录");
                    }
                });
            }
        });
    }

    private void setOtaStatus(String text, boolean ongoing) {
        if (text == null) {
            otaStatus.setVisibility(View.GONE);
            return;
        }
        otaStatus.setText(text);
        otaStatus.setVisibility(View.VISIBLE);
    }

    // ===== 扩展地址 =====

    private interface OnUrlSaved {
        void onSaved(String url);
    }

    private void editUrl(String title, String current, final OnUrlSaved saver) {
        showInput(title, "http:// 或 https:// 开头", current, null, null,
                new OnInputSubmit() {
                    @Override
                    public void onSubmit(String value, String unused) {
                        if (!SettingsRepository.isValidBaseUrl(value)) {
                            toast("地址不合法：必须以 http:// 或 https:// 开头");
                            return;
                        }
                        saver.onSaved(value.trim());
                        toast("已保存");
                    }
                });
    }

    private void testIptv() {
        toast("正在测试 IPTV 地址…");
        TvBoxApp.get().live().load(true, new com.tvbox.android44.data.repository.LiveRepository.Callback() {
            @Override
            public void onResult(Result<List<com.tvbox.android44.domain.model.LiveChannelGroup>> result,
                                 boolean refreshing) {
                if (refreshing || !isAdded() || getView() == null) {
                    return;
                }
                if (result.isSuccess() && result.data() != null) {
                    int channels = 0;
                    for (com.tvbox.android44.domain.model.LiveChannelGroup g : result.data()) {
                        channels += g.channels.size();
                    }
                    toast("IPTV 地址可用：" + result.data().size() + " 个分组 / "
                            + channels + " 个频道");
                } else {
                    toast("测试失败：" + (result.asFailure() != null
                            ? result.asFailure().userMessage : "未知错误"));
                }
            }
        });
    }

    // ===== 扫码配置（文档 09 §5） =====

    private void showQrDialog(final ConfigHttpServer.Mode mode, final View returnTo) {
        stopConfigServer();
        final List<String> ips = LanQrDialog.localIpv4s();
        if (ips.isEmpty()) { toast(getString(R.string.qr_no_lan)); return; }
        if (ips.size() == 1) showQrAtAddress(mode, returnTo, ips.get(0));
        else TvDialogs.singleChoice(getActivity(), getString(R.string.qr_choose_network), ips, 0,
                new TvDialogs.ChoiceListener() {
                    @Override public void onChoice(int index) { showQrAtAddress(mode, returnTo, ips.get(index)); }
                });
    }

    private void showQrAtAddress(final ConfigHttpServer.Mode mode, View returnTo, String ip) {
        if (!isAdded() || getView() == null || isHidden()) return;
        stopConfigServer();
        qrReturnTo = returnTo;
        try {
            configServer = new ConfigHttpServer(mode, InetAddress.getByName(ip),
                    new ConfigHttpServer.SubmitListener() {
                        @Override public boolean onSubmit(ConfigHttpServer session, java.util.Map<String, String> fields) {
                            return onConfigSubmitted(session, fields);
                        }
                    }, new ConfigHttpServer.CloseListener() {
                        @Override public void onClosed(ConfigHttpServer session, ConfigHttpServer.CloseReason reason) {
                            if (configServer != session) return;
                            if (qrDialog != null && qrDialog.isShowing()) qrDialog.dismiss();
                            stopConfigServer();
                            if (isAdded() && getView() != null && !isHidden()) {
                                if (reason == ConfigHttpServer.CloseReason.EXPIRED) toast(getString(R.string.qr_expired));
                                else if (reason == ConfigHttpServer.CloseReason.FAILURES) toast(getString(R.string.qr_failures));
                            }
                        }
                    });
        } catch (java.net.UnknownHostException | IllegalArgumentException error) {
            toast(getString(R.string.qr_no_lan));
            return;
        }
        if (!configServer.start()) {
            toast(getString(R.string.qr_start_failed));
            configServer = null;
            return;
        }
        String url = "http://" + ip + ":" + configServer.port() + "/" + configServer.token();
        qrDialog = LanQrDialog.create(getActivity(),
                mode == ConfigHttpServer.Mode.AI ? R.string.qr_ai_title : R.string.qr_api_title,
                R.string.qr_session_hint, url);
        qrDialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface dialog) {
                stopConfigServer();
                if (qrReturnTo != null && androidx.core.view.ViewCompat.isAttachedToWindow(qrReturnTo)) {
                    qrReturnTo.requestFocus();
                }
                qrReturnTo = null;
            }
        });
        qrDialog.show();
    }

    /** 手机端提交回调（主线程）：保存后关会话；返回 false 会向手机端提示保存失败。 */
    private boolean onConfigSubmitted(ConfigHttpServer session, java.util.Map<String, String> fields) {
        if (configServer != session || !session.isRunning() || !isAdded() || getView() == null || isHidden()) return false;
        SettingsRepository s = TvBoxApp.get().settings();
        boolean saved;
        if (session.mode() == ConfigHttpServer.Mode.AI) {
            saved = s.saveAiConfiguration(orEmpty(fields.get("provider")),
                    orEmpty(fields.get("apiBase")), orEmpty(fields.get("model")), orEmpty(fields.get("apiKey")));
        } else {
            String name = orEmpty(fields.get("name"));
            String url = orEmpty(fields.get("baseUrl"));
            if (name.isEmpty() || !SettingsRepository.isValidBaseUrl(url)) {
                return false;
            }
            ApiLine before = s.currentApi();
            s.addCustomApi(name, url);
            if (before == null) onVodSourcesChanged();
            else if (getActivity() instanceof MainActivity) ((MainActivity) requireActivity()).onVodSourceAdded();
            saved = true;
        }
        if (saved) {
            refresh();
            toast("配置已保存");
            // The server responds to the phone before its close callback dismisses the dialog.
        }
        return saved;
    }

    private void stopConfigServer() {
        if (configServer != null) {
            configServer.stop();
            configServer = null;
        }
    }

    // ===== 通用输入弹窗 =====

    private interface OnInputSubmit {
        void onSubmit(String value1, String value2);
    }

    private void showInput(String title, String hint1, String init1,
                           @Nullable String hint2, @Nullable String init2,
                           final OnInputSubmit listener) {
        View view = LayoutInflater.from(getActivity()).inflate(R.layout.dialog_input, null);
        final EditText field1 = view.findViewById(R.id.dialog_input1);
        final EditText field2 = view.findViewById(R.id.dialog_input2);
        field1.setHint(hint1);
        if (init1 != null) {
            field1.setText(init1);
        }
        boolean twoFields = hint2 != null;
        if (twoFields) {
            field2.setHint(hint2);
            field2.setVisibility(View.VISIBLE);
            if (init2 != null) {
                field2.setText(init2);
            }
        }
        final AlertDialog dialog = new AlertDialog.Builder(getActivity(), R.style.TvDialog)
                .setTitle(title)
                .setView(view)
                .create();
        view.findViewById(R.id.dialog_input_ok).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String v1 = field1.getText().toString().trim();
                String v2 = field2.getVisibility() == View.VISIBLE
                        ? field2.getText().toString().trim() : null;
                dialog.dismiss();
                listener.onSubmit(v1, v2);
            }
        });
        view.findViewById(R.id.dialog_input_cancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        dialog.show();
        field1.requestFocus();
    }

    // ===== 小工具 =====

    private static List<String> listOf(String... values) {
        List<String> list = new ArrayList<String>();
        for (String v : values) {
            list.add(v);
        }
        return list;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private void toast(String message) {
        if (isAdded()) {
            Toast.makeText(getActivity(), message, Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onStart() {
        super.onStart();
        TvBoxApp.get().updateDownload().addListener(updateProgressListener);
        renderUpdateDownload();
    }

    @Override public void onStop() {
        TvBoxApp.get().updateDownload().removeListener(updateProgressListener);
        if (playbackSettingsDialog != null) playbackSettingsDialog.dismiss();
        closeSourcePicker();
        // Activity 不可见时必须释放配置会话（文档 09 §5）
        stopConfigServer();
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
        }
        cancelUpdateCheck();
        super.onStop();
    }

    @Override public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden && playbackSettingsDialog != null) playbackSettingsDialog.dismiss();
        if (!hidden && getView() != null) {
            refresh();
            renderUpdateDownload();
        }
        if (hidden) {
            closeSourcePicker();
            stopConfigServer();
            if (qrDialog != null && qrDialog.isShowing()) qrDialog.dismiss();
            cancelUpdateCheck();
        } else if (pendingStartupUpdate != null) offerStartupUpdate(pendingStartupUpdate);
    }

    private void cancelUpdateCheck() {
        if (updateHandle != null) updateHandle.cancel();
        updateHandle = null;
    }

    @Override
    public void onDestroyView() {
        if (playbackSettingsDialog != null) playbackSettingsDialog.dismiss();
        closeSourcePicker();
        ++viewGeneration;
        cancelUpdateCheck();
        workspace = null;
        super.onDestroyView();
    }
}
