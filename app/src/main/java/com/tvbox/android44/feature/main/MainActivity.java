package com.tvbox.android44.feature.main;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SparseBooleanArray;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.BuildConfig;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.data.repository.UpdateRepository;
import com.tvbox.android44.domain.model.AppUpdate;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.common.FocusUtils;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.feature.history.HistoryFragment;
import com.tvbox.android44.feature.home.HomeFragment;
import com.tvbox.android44.feature.live.LiveTvActivity;
import com.tvbox.android44.feature.platformlive.PlatformLiveActivity;
import com.tvbox.android44.feature.recommend.RecommendFragment;
import com.tvbox.android44.feature.search.SearchFragment;
import com.tvbox.android44.feature.settings.SettingsFragment;
import com.tvbox.android44.feature.settings.UpdateDownload;
import com.tvbox.android44.feature.settings.UpdateDownloadService;
import com.tvbox.android44.feature.settings.HomeSourcePicker;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 主导航容器：顶部可用入口 + 内容区。
 * 默认内容为首页（热播/分类/海报网格）；数字键 1~6 快速导航；
 * 返回键逐级回退到首页；show/hide 保留各页状态与焦点。
 */
public class MainActivity extends BaseActivity {

    /** 内容页：HOME 为默认首页内容，其余对应顶部六个入口。 */
    public enum Tab {
        HOME, HISTORY, SEARCH, RECOMMEND, LIVE_TV, PLATFORM_LIVE, SETTINGS
    }

    private static final String STATE_TAB = "main_tab";
    private static final String STATE_SEARCH_FROM_RECOMMEND = "search_from_recommend";

    private final Map<Tab, Fragment> fragments = new HashMap<Tab, Fragment>();
    private final Map<Tab, Bundle> focusStates = new HashMap<Tab, Bundle>();
    private Tab current = Tab.HOME;
    private boolean searchFromRecommend;
    private boolean searchMenuDown;
    private final SparseBooleanArray handledShortcuts = new SparseBooleanArray();
    private long lastBackAt;
    private UpdateRepository.CheckHandle startupCheck;
    private long startupToken;
    private androidx.appcompat.app.AlertDialog startupPrompt;
    private AlertDialog downloadedUpdatePrompt;
    private final Runnable updateReadyListener = this::maybeShowDownloadedUpdate;
    private AppUpdate deferredStartupUpdate;
    private HomeSourcePicker onboardingPicker;
    private boolean catalogCheckedForOnboarding;
    private boolean foreground;
    private View navigation;
    private ViewGroup navigationParent;
    private ViewGroup.LayoutParams navigationParams;
    private int navigationSidePadding;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        navigation = findViewById(R.id.nav_bar);
        navigationParent = (ViewGroup) navigation.getParent();
        navigationParams = navigation.getLayoutParams();
        navigationSidePadding = navigation.getPaddingLeft();

        bindNav(R.id.nav_history, Tab.HISTORY);
        bindNav(R.id.nav_search, Tab.SEARCH);
        bindNav(R.id.search_tab_title, Tab.SEARCH);
        bindNav(R.id.search_tab_ai, Tab.RECOMMEND);
        bindNav(R.id.nav_live_tv, Tab.LIVE_TV);
        bindNav(R.id.nav_platform_live, Tab.PLATFORM_LIVE);
        bindNav(R.id.nav_settings, Tab.SETTINGS);
        refreshShortcutHints();
        TextView logo = findViewById(R.id.nav_logo);
        logo.setCompoundDrawables(TvUi.icon(this, R.drawable.tv_ic_play, R.color.chip_selected_text, 24), null, null, null);
        TextView searchBack = findViewById(R.id.search_workspace_back);
        TvUi.leadingIcon(searchBack, R.drawable.tv_ic_back);
        searchBack.setOnClickListener(view -> selectTab(Tab.HOME, true));
        TvUi.leadingIcon(findViewById(R.id.search_workspace_title), R.drawable.tv_ic_play);
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(
                new android.view.ViewTreeObserver.OnGlobalFocusChangeListener() {
                    public void onGlobalFocusChanged(View oldFocus, View newFocus) {
                        Fragment page = fragments.get(current);
                        if (page != null && page.getView() != null && page.getView().findFocus() == newFocus) {
                            Bundle bookmark = PageFocusState.capture(page.getView(), newFocus);
                            if (!bookmark.isEmpty()) focusStates.put(current, bookmark);
                        }
                    }
                });

        Tab restore = Tab.HOME;
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_TAB)) {
            for (Tab tab : Tab.values()) {
                Bundle bookmark = savedInstanceState.getBundle("focus_" + tab.name());
                if (bookmark != null) focusStates.put(tab, bookmark);
            }
            try {
                restore = Tab.valueOf(savedInstanceState.getString(STATE_TAB));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (UpdateDownloadService.OPEN_UPDATE.equals(getIntent().getAction())) {
            restore = Tab.SETTINGS;
            selectTab(restore, false, R.id.settings_update_action);
        } else {
            selectTab(restore, false);
        }
        searchFromRecommend = restore == Tab.SEARCH && savedInstanceState != null
                && savedInstanceState.getBoolean(STATE_SEARCH_FROM_RECOMMEND);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (UpdateDownloadService.OPEN_UPDATE.equals(intent.getAction())) {
            selectTab(Tab.SETTINGS, false, R.id.settings_update_action);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        final TvBoxApp app = TvBoxApp.get();
        app.updateDownload().addListener(updateReadyListener);
        if (BuildConfig.SOURCE_CATALOG_SYNC && app.settings().useDefaultApis()) {
            if (app.settings().isHomeSourcePromptHandled()) app.sourceCatalog().checkForUpdates();
            else app.sourceCatalog().checkForUpdates(() -> {
                if (isFinishing() || isActivityDestroyed()) return;
                catalogCheckedForOnboarding = true;
                maybeOfferHomeSourcePicker();
            });
        }
        final long token = app.startupUpdates().begin(app.settings().checkUpdateOnStart(),
                app.updates().manifestUrl(), android.os.SystemClock.elapsedRealtime());
        if (token == 0) return;
        startupToken = token;
        startupCheck = app.updates().check(new UpdateRepository.CheckCallback() {
            @Override public void onResult(Result<AppUpdate> result) {
                if (startupToken != token || isFinishing() || isActivityDestroyed()) return;
                app.startupUpdates().complete(token, android.os.SystemClock.elapsedRealtime());
                startupToken = 0;
                startupCheck = null;
                final AppUpdate update = result.data();
                if (!result.isSuccess() || update == null || update.versionCode <= BuildConfig.VERSION_CODE
                        || !app.startupUpdates().claimPrompt(update.versionCode)) return;
                deferredStartupUpdate = update;
                showStartupUpdateIfReady();
            }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        maybeShowDownloadedUpdate();
        showStartupUpdateIfReady();
        maybeOfferHomeSourcePicker();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) maybeShowDownloadedUpdate();
    }

    private void maybeShowDownloadedUpdate() {
        if (!foreground || !hasWindowFocus() || startupPrompt != null || onboardingPicker != null
                || isFinishing() || isActivityDestroyed()) return;
        if (TvBoxApp.get().updateDownload().hasPendingInstallPrompt()) showDownloadedUpdateOptions();
    }

    public void showDownloadedUpdateOptions() {
        if (!foreground || downloadedUpdatePrompt != null || isFinishing() || isActivityDestroyed()) return;
        UpdateDownload download = TvBoxApp.get().updateDownload();
        if (download.apk() == null) return;
        AlertDialog prompt = new AlertDialog.Builder(this, R.style.TvDialog)
                .setTitle(R.string.ota_ready_to_install)
                .setPositiveButton(R.string.install_update, (dialog, which) -> openDownloadedUpdateAction(true))
                .setNeutralButton(R.string.save_apk, (dialog, which) -> openDownloadedUpdateAction(false))
                .setNegativeButton(R.string.cancel, null)
                .create();
        downloadedUpdatePrompt = prompt;
        prompt.setOnDismissListener(dialog -> downloadedUpdatePrompt = null);
        prompt.show();
        download.markInstallPromptShown();
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).requestFocus();
    }

    private void openDownloadedUpdateAction(boolean install) {
        selectTab(Tab.SETTINGS, false, R.id.settings_update_action);
        getSupportFragmentManager().executePendingTransactions();
        Fragment page = fragments.get(Tab.SETTINGS);
        if (page instanceof SettingsFragment) ((SettingsFragment) page).useDownloadedUpdate(install);
    }

    @Override protected void onPause() {
        foreground = false;
        closeOnboardingPicker();
        super.onPause();
    }

    private void showStartupUpdateIfReady() {
        if (!foreground || deferredStartupUpdate == null || onboardingPicker != null || startupPrompt != null
                || isFinishing() || isActivityDestroyed()) return;
        AppUpdate update = deferredStartupUpdate;
        deferredStartupUpdate = null;
        if (TvBoxApp.get().updateDownload().isActive() || TvBoxApp.get().updateDownload().apk() != null) return;
        startupPrompt = TvDialogs.confirm(this, getString(R.string.update_available_title),
                getString(R.string.startup_update_message, update.versionName), () -> {
                    selectTab(Tab.SETTINGS, false, R.id.settings_update_action);
                    getSupportFragmentManager().executePendingTransactions();
                    Fragment page = fragments.get(Tab.SETTINGS);
                    if (page instanceof SettingsFragment) ((SettingsFragment) page).offerStartupUpdate(update);
                });
        startupPrompt.setOnDismissListener(ignored -> {
            startupPrompt = null;
            maybeOfferHomeSourcePicker();
        });
    }

    private void maybeOfferHomeSourcePicker() {
        if (!foreground || !catalogCheckedForOnboarding || current != Tab.HOME
                || isFinishing() || isActivityDestroyed() || onboardingPicker != null || startupPrompt != null
                || downloadedUpdatePrompt != null || TvBoxApp.get().updateDownload().hasPendingInstallPrompt()
                || TvBoxApp.get().settings().isHomeSourcePromptHandled()) return;
        List<ApiLine> sources = TvBoxApp.get().settings().allApis();
        if (sources.isEmpty()) return;
        onboardingPicker = new HomeSourcePicker(this, sources,
                TvBoxApp.get().settings().currentApi(), true, selected -> {
            onboardingPicker = null;
            TvBoxApp.get().settings().markHomeSourcePromptHandled();
            if (selected != null) chooseHomeSource(selected);
            showStartupUpdateIfReady();
        });
        onboardingPicker.show(true);
    }

    private void closeOnboardingPicker() {
        HomeSourcePicker picker = onboardingPicker;
        onboardingPicker = null;
        if (picker != null) picker.close();
    }

    public void chooseHomeSource(ApiLine selected) {
        for (ApiLine source : TvBoxApp.get().settings().allApis()) {
            if (source.id.equals(selected.id) && source.addresses().equals(selected.addresses())) {
                TvBoxApp.get().settings().setCurrentApi(selected.id);
                onVodSourcesChanged();
                return;
            }
        }
        Toast.makeText(this, R.string.source_picker_changed, Toast.LENGTH_SHORT).show();
    }

    public void onVodSourcesChanged() {
        Fragment home = fragments.get(Tab.HOME);
        if (home instanceof HomeFragment) ((HomeFragment) home).onPreferredSourceSelected();
        onVodSourceAdded();
    }

    public void onVodSourceAdded() {
        Fragment search = fragments.get(Tab.SEARCH);
        if (search instanceof SearchFragment) ((SearchFragment) search).onVodSourcesChanged();
    }

    @Override protected void onStop() {
        TvBoxApp.get().updateDownload().removeListener(updateReadyListener);
        searchMenuDown = false;
        if (startupCheck != null) startupCheck.cancel();
        startupCheck = null;
        TvBoxApp.get().startupUpdates().cancel(startupToken);
        startupToken = 0;
        if (startupPrompt != null) startupPrompt.dismiss();
        startupPrompt = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (downloadedUpdatePrompt != null) downloadedUpdatePrompt.dismiss();
        super.onDestroy();
    }

    private void bindNav(int viewId, final Tab tab) {
        TextView tv = findViewById(viewId);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectTab(tab, true);
            }
        });
        tv.setTag(tab);
    }

    public void openAiSettings() {
        selectTab(Tab.SETTINGS, false, R.id.settings_ai_qr);
    }

    public void selectTab(Tab tab, boolean fromUser) {
        selectTab(tab, fromUser, View.NO_ID);
    }

    private void selectTab(Tab tab, boolean fromUser, int focusId) {
        if (tab == Tab.LIVE_TV || tab == Tab.PLATFORM_LIVE) {
            if (fromUser) {
                lastBackAt = 0;
                closeOnboardingPicker();
                startActivity(new Intent(this,
                        tab == Tab.LIVE_TV ? LiveTvActivity.class : PlatformLiveActivity.class));
            } else {
                selectTab(Tab.HOME, false);
            }
            return;
        }
        searchFromRecommend = false;
        searchMenuDown = false;
        lastBackAt = 0;
        if (tab != Tab.HOME) closeOnboardingPicker();
        current = tab;
        if (tab != Tab.HOME) restoreMainNavigation();
        if (tab == Tab.HOME && fromUser && BuildConfig.SOURCE_CATALOG_SYNC
                && TvBoxApp.get().settings().useDefaultApis()) {
            TvBoxApp.get().sourceCatalog().checkForUpdates();
        }
        updateNavHighlight(tab);
        FragmentManager fm = getSupportFragmentManager();
        FragmentTransaction ft = fm.beginTransaction();
        // 隐藏全部现存 fragment（含 recreate 后由 FragmentManager 恢复、
        // 不在 fragments map 中的实例），避免新旧实例叠加显示
        for (Fragment existing : fm.getFragments()) {
            ft.hide(existing);
        }
        Fragment f = fragments.get(tab);
        if (f == null) {
            // recreate 后优先复用按 tag 恢复的 fragment，防止重复 add
            f = fm.findFragmentByTag(tab.name());
        }
        if (f == null) {
            f = createTab(tab);
            ft.add(R.id.content, f, tab.name());
        } else {
            ft.show(f);
        }
        fragments.put(tab, f);
        final Fragment shown = f;
        final Tab selected = tab;
        ft.runOnCommit(new Runnable() {
            public void run() {
                if (current != selected || shown.getView() == null) return;
                Bundle bookmark = focusStates.get(selected);
                if (shown instanceof SettingsFragment && focusId != View.NO_ID) {
                    ((SettingsFragment) shown).revealRow(focusId);
                }
                View target = focusId == View.NO_ID ? null : shown.getView().findViewById(focusId);
                if (target != null) {
                    target.requestFocus();
                } else if (shown instanceof PageFocusState.Owner && bookmark != null) {
                    ((PageFocusState.Owner) shown).restorePageFocus(bookmark);
                } else if (!PageFocusState.restore(shown.getView(), bookmark) && fromUser) {
                    View first = selected == Tab.SEARCH ? shown.getView().findViewById(R.id.search_input)
                            : selected == Tab.SETTINGS ? shown.getView().findViewById(((SettingsFragment) shown).entryFocusId())
                            : FocusUtils.firstFocusable(shown.getView());
                    if (first != null) first.requestFocus();
                }
                if (selected == Tab.HOME) {
                    showStartupUpdateIfReady();
                    maybeOfferHomeSourcePicker();
                }
            }
        });
        ft.commitAllowingStateLoss();
    }

    private Fragment createTab(Tab tab) {
        switch (tab) {
            case SEARCH:
                return new SearchFragment();
            case RECOMMEND:
                return new RecommendFragment();
            case SETTINGS:
                return new SettingsFragment();
            case HISTORY:
                return new HistoryFragment();
            default:
                return new HomeFragment();
        }
    }

    private void decorateNav(int id, int label, int icon, String shortcut) {
        TextView button = findViewById(id);
        if (TvBoxApp.get().settings().showShortcutHints()) {
            TvUi.shortcut(button, getText(label), shortcut);
        } else {
            button.setText(label);
        }
        TvUi.leadingIcon(button, icon);
    }

    public void refreshShortcutHints() {
        decorateNav(R.id.nav_history, R.string.nav_history, R.drawable.tv_ic_history, "1");
        decorateNav(R.id.nav_search, R.string.nav_search, R.drawable.tv_ic_search, "2");
        decorateNav(R.id.search_tab_title, R.string.search_title_tab, R.drawable.tv_ic_search, "2");
        decorateNav(R.id.search_tab_ai, R.string.ai_recommend, R.drawable.tv_ic_recommend, "3");
        decorateNav(R.id.nav_live_tv, R.string.nav_live_tv, R.drawable.tv_ic_tv, "4");
        decorateNav(R.id.nav_platform_live, R.string.nav_platform_live, R.drawable.tv_ic_play, "5");
        decorateNav(R.id.nav_settings, R.string.nav_settings, R.drawable.tv_ic_settings, "6");
        Fragment searchPage = fragments.get(Tab.SEARCH);
        if (searchPage instanceof SearchFragment) ((SearchFragment) searchPage).refreshShortcutHints();
    }

    public void attachHomeNavigation(ViewGroup host) {
        if (current != Tab.HOME || navigation.getParent() == host) return;
        moveNavigation(host, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), 0);
    }

    public void releaseHomeNavigation(ViewGroup host) {
        if (navigation.getParent() == host) restoreMainNavigation();
    }

    private void restoreMainNavigation() {
        if (navigation.getParent() != navigationParent) {
            moveNavigation(navigationParent, navigationParams, navigationSidePadding);
        }
    }

    private void moveNavigation(ViewGroup parent, ViewGroup.LayoutParams params, int sidePadding) {
        ((ViewGroup) navigation.getParent()).removeView(navigation);
        navigation.setPadding(sidePadding, navigation.getPaddingTop(), sidePadding, navigation.getPaddingBottom());
        parent.addView(navigation, 0, params);
    }

    private void updateNavHighlight(Tab tab) {
        boolean search = tab == Tab.SEARCH || tab == Tab.RECOMMEND;
        navigation.setVisibility(search ? View.GONE : View.VISIBLE);
        navigation.findViewById(R.id.nav_search).setVisibility(
                search && SearchFragment.usesTvKeyboard(this) ? View.GONE : View.VISIBLE);
        findViewById(R.id.search_workspace_header).setVisibility(search ? View.VISIBLE : View.GONE);
        int[] ids = {R.id.nav_history, R.id.nav_search, R.id.search_tab_title, R.id.search_tab_ai, R.id.nav_settings};
        for (int id : ids) {
            TextView tv = findViewById(id);
            boolean selected = tv.getTag() == tab;
            tv.setSelected(selected);
            tv.setTextColor(selected ? getResources().getColor(R.color.accent)
                    : getResources().getColor(R.color.text_primary));
        }
    }

    /** 从推荐页携带查询词跳转搜索。 */
    public void switchToSearchWithQuery(String query) {
        boolean fromRecommend = current == Tab.RECOMMEND;
        selectTab(Tab.SEARCH, true);
        searchFromRecommend = fromRecommend;
        getSupportFragmentManager().executePendingTransactions();
        Fragment f = fragments.get(Tab.SEARCH);
        if (f instanceof SearchFragment) {
            ((SearchFragment) f).presetQuery(query);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_TAB, current.name());
        outState.putBoolean(STATE_SEARCH_FROM_RECOMMEND, searchFromRecommend);
        for (Map.Entry<Tab, Bundle> entry : focusStates.entrySet()) {
            outState.putBundle("focus_" + entry.getKey().name(), entry.getValue());
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_MENU && current == Tab.SEARCH) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                searchMenuDown = true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                boolean open = searchMenuDown && !event.isCanceled();
                searchMenuDown = false;
                Fragment page = fragments.get(Tab.SEARCH);
                if (open && page instanceof SearchFragment) ((SearchFragment) page).openPhoneSearch();
            }
            return true;
        }
        View focused = getWindow().getDecorView().findFocus();
        Tab shortcut = digitToTab(keyCode);
        if (shortcut != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                handledShortcuts.delete(keyCode);
                boolean remoteSearchShortcut = (shortcut == Tab.SEARCH || shortcut == Tab.RECOMMEND)
                        && SearchFragment.isRemoteOnlyDevice(getResources().getConfiguration());
                if (focused == null || !focused.onCheckIsTextEditor() || remoteSearchShortcut) {
                    handledShortcuts.put(keyCode, true);
                    selectTab(shortcut, true);
                    return true;
                }
            } else if (handledShortcuts.get(keyCode)) {
                if (event.getAction() == KeyEvent.ACTION_UP) handledShortcuts.delete(keyCode);
                return true;
            }
        }
        Fragment shown = fragments.get(current);
        if (event.getAction() == KeyEvent.ACTION_DOWN && focused != null
                && (current == Tab.SEARCH || current == Tab.RECOMMEND)) {
            int id = focused.getId();
            if (id == R.id.search_workspace_back && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                return findViewById(current == Tab.SEARCH ? R.id.search_tab_title : R.id.search_tab_ai).requestFocus();
            }
            if ((id == R.id.search_tab_title || id == R.id.search_tab_ai) && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                View page = shown == null ? null : shown.getView();
                if (page != null) {
                    View target = current == Tab.SEARCH ? page.findViewById(R.id.search_input) : FocusUtils.firstFocusable(page);
                    if (target != null) return target.requestFocus();
                }
            }
        }
        if (shown instanceof HomeFragment && ((HomeFragment) shown).handleDirectionKey(event, focused)) {
            return true;
        }
        if (shown instanceof SearchFragment && ((SearchFragment) shown).handleDirectionKey(event, focused)) {
            return true;
        }
        if (shown instanceof SettingsFragment && ((SettingsFragment) shown).handleDirectionKey(event, focused)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private static Tab digitToTab(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
                return Tab.HISTORY;
            case KeyEvent.KEYCODE_2:
            case KeyEvent.KEYCODE_NUMPAD_2:
                return Tab.SEARCH;
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
                return Tab.RECOMMEND;
            case KeyEvent.KEYCODE_4:
            case KeyEvent.KEYCODE_NUMPAD_4:
                return Tab.LIVE_TV;
            case KeyEvent.KEYCODE_5:
            case KeyEvent.KEYCODE_NUMPAD_5:
                return Tab.PLATFORM_LIVE;
            case KeyEvent.KEYCODE_6:
            case KeyEvent.KEYCODE_NUMPAD_6:
                return Tab.SETTINGS;
            default:
                return null;
        }
    }

    @Override
    public void onBackPressed() {
        if (current == Tab.SEARCH && searchFromRecommend) {
            selectTab(Tab.RECOMMEND, true);
            return;
        }
        if (current != Tab.HOME) {
            selectTab(Tab.HOME, true);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (lastBackAt > 0 && now - lastBackAt < 2000) {
            super.onBackPressed();
        } else {
            lastBackAt = now;
            Toast.makeText(this, R.string.back_exit_tip, Toast.LENGTH_SHORT).show();
        }
    }
}
