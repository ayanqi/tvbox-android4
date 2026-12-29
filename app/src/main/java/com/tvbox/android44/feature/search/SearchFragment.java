package com.tvbox.android44.feature.search;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.AppConstants;
import com.tvbox.android44.common.StateLayout;
import com.tvbox.android44.common.PageFocusState;
import com.tvbox.android44.common.TvDialogs;
import com.tvbox.android44.domain.parser.NameNormalizer;
import com.tvbox.android44.common.ui.GridSpacingDecoration;
import com.tvbox.android44.common.ui.LanQrDialog;
import com.tvbox.android44.common.ui.PosterEntry;
import com.tvbox.android44.common.ui.PosterGridAdapter;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.repository.MultiSourceSearch;
import com.tvbox.android44.data.repository.TitleSuggestionRepository;
import com.tvbox.android44.domain.model.Movie;
import com.tvbox.android44.feature.detail.DetailActivity;
import com.tvbox.android44.feature.settings.ConfigHttpServer;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import okhttp3.Call;

/**
 * 搜索页：多来源增量结果（主来源优先、并发≤3、单源 3s 超时）。
 * 任一来源返回立即展示；单源失败只计完成数；全部完成且为空才空态。
 */
public class SearchFragment extends Fragment implements PageFocusState.Owner {

    private static final long TITLE_SUGGESTION_DELAY_MS = 300;
    private static final int WIDE_SEARCH_MIN_WIDTH_DP = 800;
    private EditText input;
    private View submitButton;
    private View suggestionSection;
    private View suggestionScroll;
    private LinearLayout suggestionItems;
    private TvSearchKeyboard tvKeyboard;
    private View armedTvControl;
    private final Handler suggestionsMain = new Handler(Looper.getMainLooper());
    private Runnable scheduledSuggestion;
    private Call suggestionCall;
    private int suggestionGeneration;
    private boolean fillingQuery;
    private final TextWatcher suggestionWatcher = new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable text) {
            if (!fillingQuery) suggestTitles(text);
        }
    };
    private TextView status;
    private StateLayout state;
    private RecyclerView grid;
    private PosterGridAdapter adapter;
    private MultiSourceSearch.Handle searchHandle;
    private int requestId;
    private String lastQuery;
    private String pendingQuery;
    private boolean refreshSourceResults;
    private Bundle pendingFocus;
    private TextView phoneSearchButton;
    private AlertDialog phoneNetworkDialog;
    private AlertDialog phoneQrDialog;
    private ConfigHttpServer phoneSearchSession;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        boolean splitLayout = usesTvKeyboard(requireContext());
        View root = inflater.inflate(splitLayout ? R.layout.fragment_search_tv : R.layout.fragment_search, container, false);
        input = root.findViewById(R.id.search_input);
        submitButton = root.findViewById(R.id.search_button);
        suggestionSection = root.findViewById(R.id.search_title_suggestions);
        suggestionScroll = root.findViewById(R.id.search_title_suggestion_scroll);
        suggestionItems = root.findViewById(R.id.search_title_suggestion_items);
        input.addTextChangedListener(suggestionWatcher);
        status = root.findViewById(R.id.search_status);
        state = root.findViewById(R.id.search_state);
        grid = root.findViewById(R.id.search_grid);
        phoneSearchButton = root.findViewById(R.id.search_phone);
        phoneSearchButton.setOnClickListener(view -> openPhoneSearch());
        refreshShortcutHints();
        TvUi.leadingIcon(input, R.drawable.tv_ic_search);
        View back = root.findViewById(R.id.search_back_home);
        if (back != null) back.setVisibility(View.GONE); // Shared workspace header owns Back.
        if (splitLayout) {
            phoneSearchButton.setCompoundDrawables(null, TvUi.icon(requireContext(),
                    R.drawable.tv_ic_qr, R.color.text_primary, 19), null, null);
            ((TvSearchField) input).setRemoteOnly(isRemoteOnlyDevice(getResources().getConfiguration()));
            tvKeyboard = new TvSearchKeyboard(root, root.findViewById(R.id.search_tv_keyboard), input, this::insertTvKey);
            root.findViewById(R.id.search_cursor_left).setOnClickListener(view -> moveTvCursor(false));
            root.findViewById(R.id.search_cursor_right).setOnClickListener(view -> moveTvCursor(true));
            root.findViewById(R.id.search_delete_character).setOnClickListener(view -> deleteTvCharacter());
            state.showEmpty(getString(R.string.search_tv_submit_hint));
        } else {
            TvUi.leadingIcon(phoneSearchButton, R.drawable.tv_ic_qr);
        }

        int baseColumns = columnsForScale();
        int columns = splitLayout ? Math.max(2, baseColumns / 2) : baseColumns;
        if (splitLayout && baseColumns == AppConstants.GRID_COLUMNS_NORMAL
                && getResources().getConfiguration().screenWidthDp >= 900) columns = 4;
        grid.setLayoutManager(new GridLayoutManager(getActivity(), columns));
        grid.addItemDecoration(new GridSpacingDecoration(
                (int) (getResources().getDisplayMetrics().density * 10)));
        adapter = new PosterGridAdapter(new PosterGridAdapter.OnPosterClick() {
            @Override
            public void onPosterClick(PosterEntry entry, int position) {
                if (entry.payload instanceof Movie) {
                    Movie m = (Movie) entry.payload;
                    DetailActivity.startForResult(getActivity(), m.apiLineId, m.id);
                }
            }
        }, 1.25f);
        grid.setAdapter(adapter);
        if (savedInstanceState != null) {
            lastQuery = savedInstanceState.getString("query");
            pendingFocus = savedInstanceState.getBundle("focus");
        }

        submitButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startSearch(input.getText().toString());
            }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    startSearch(input.getText().toString());
                    return true;
                }
                return false;
            }
        });
        return root;
    }

    public static boolean usesTvKeyboard(Context context) {
        Configuration config = context.getResources().getConfiguration();
        return isRemoteOnlyDevice(config) || (config.orientation == Configuration.ORIENTATION_LANDSCAPE
                && config.screenWidthDp >= WIDE_SEARCH_MIN_WIDTH_DP);
    }

    public static boolean isRemoteOnlyDevice(Configuration config) {
        return (config.uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
                || config.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH;
    }

    private void insertTvKey(char character) {
        Editable text = input.getText();
        int start = selectionStart(text), end = selectionEnd(text);
        if (text.length() - (end - start) >= AppConstants.SEARCH_QUERY_MAX_LENGTH) return;
        text.replace(start, end, String.valueOf(character));
        setTvCursor(start + 1);
    }

    private void moveTvCursor(boolean right) {
        Editable text = input.getText();
        int offset = right ? selectionEnd(text) : selectionStart(text);
        if (selectionStart(text) == selectionEnd(text)
                && (right ? offset < text.length() : offset > 0)) {
            offset = Character.offsetByCodePoints(text, offset, right ? 1 : -1);
        }
        setTvCursor(offset);
    }

    private void deleteTvCharacter() {
        Editable text = input.getText();
        int start = selectionStart(text), end = selectionEnd(text);
        if (start == end && start > 0) start = Character.offsetByCodePoints(text, start, -1);
        if (start != end) text.delete(start, end);
        setTvCursor(start);
    }

    private int selectionStart(Editable text) {
        int start = Math.min(input.getSelectionStart(), input.getSelectionEnd());
        return start < 0 ? text.length() : start;
    }

    private int selectionEnd(Editable text) {
        int end = Math.max(input.getSelectionStart(), input.getSelectionEnd());
        return end < 0 ? text.length() : end;
    }

    private void setTvCursor(int offset) {
        input.setSelection(offset);
        ((TvSearchField) input).updateRemoteCaret();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        String query = pendingQuery != null ? pendingQuery : lastQuery;
        pendingQuery = null;
        if (query != null && !query.isEmpty()) {
            setQueryText(query);
            startSearch(query);
        }
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("query", lastQuery);
        Bundle focused = PageFocusState.capture(getView());
        out.putBundle("focus", focused.isEmpty() ? pendingFocus : focused);
    }

    @Override public void restorePageFocus(Bundle focused) {
        pendingFocus = focused;
        if (!isHidden() && PageFocusState.restore(getView(), pendingFocus)) pendingFocus = null;
    }

    @Override public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden) {
            clearTvConfirm();
            clearTitleSuggestions();
            closePhoneSearch();
        }
        else {
            refreshAfterSourceChange();
            restorePageFocus(pendingFocus);
        }
    }

    public void onVodSourcesChanged() {
        cancelSearch();
        refreshSourceResults = lastQuery != null;
        if (!isHidden()) refreshAfterSourceChange();
    }

    private void refreshAfterSourceChange() {
        if (!refreshSourceResults || getView() == null) return;
        startSearch(lastQuery);
    }

    private void cancelSearch() {
        ++requestId;
        if (searchHandle != null) searchHandle.cancel();
        searchHandle = null;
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

    /** 从推荐页带词跳转。 */
    public void presetQuery(String query) {
        if (query == null || query.trim().isEmpty()) {
            return;
        }
        if (input == null || getView() == null) { pendingQuery = query.trim(); return; }
        String value = query.trim();
        setQueryText(value);
        startSearch(value);
    }

    private void setQueryText(String query) {
        fillingQuery = true;
        try {
            input.setText(query);
            input.setSelection(input.length());
        } finally {
            fillingQuery = false;
        }
    }

    private void suggestTitles(CharSequence text) {
        clearTitleSuggestions();
        String keyword = TitleSuggestionRepository.normalizeKeyword(text);
        if (keyword == null || !canShowTitleSuggestions()) return;
        final int generation = suggestionGeneration;
        scheduledSuggestion = () -> {
            scheduledSuggestion = null;
            if (generation != suggestionGeneration || !canShowTitleSuggestions()) return;
            suggestionCall = TvBoxApp.get().titleSuggestions().suggest(keyword, titles ->
                    suggestionsMain.post(() -> {
                        if (generation != suggestionGeneration || !canShowTitleSuggestions()) return;
                        suggestionCall = null;
                        showTitleSuggestions(titles);
                    }));
        };
        suggestionsMain.postDelayed(scheduledSuggestion, TITLE_SUGGESTION_DELAY_MS);
    }

    private boolean canShowTitleSuggestions() {
        return canUsePhoneSearch() && phoneSearchSession == null
                && (phoneNetworkDialog == null || !phoneNetworkDialog.isShowing());
    }

    private void showTitleSuggestions(List<String> titles) {
        if (titles.isEmpty()) return;
        LayoutInflater inflater = getLayoutInflater();
        for (String title : titles) {
            TextView chip = (TextView) inflater.inflate(R.layout.item_title_suggestion, suggestionItems, false);
            chip.setText(title);
            if (tvKeyboard != null) {
                chip.setBackgroundResource(R.drawable.bg_tv_search_key);
                chip.setMaxWidth(Integer.MAX_VALUE);
                chip.setGravity(android.view.Gravity.LEFT | android.view.Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) chip.getLayoutParams();
                params.width = ViewGroup.LayoutParams.MATCH_PARENT;
                params.rightMargin = 0;
            }
            chip.setOnClickListener(view -> {
                setQueryText(title);
                submitButton.requestFocus();
                pendingFocus = null;
                startSearch(title);
            });
            suggestionItems.addView(chip);
        }
        if (tvKeyboard != null) {
            // Keep results usable on short screens even when all five suggestions are available.
            int maxHeight = Math.round(116 * getResources().getDisplayMetrics().density);
            suggestionScroll.getLayoutParams().height = titles.size() >= 3
                    ? maxHeight : ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        suggestionScroll.scrollTo(0, 0);
        suggestionSection.setVisibility(View.VISIBLE);
    }

    private void clearTitleSuggestions() {
        ++suggestionGeneration;
        if (scheduledSuggestion != null) suggestionsMain.removeCallbacks(scheduledSuggestion);
        scheduledSuggestion = null;
        if (suggestionCall != null) suggestionCall.cancel();
        suggestionCall = null;
        if (suggestionSection != null) {
            boolean hadFocus = suggestionItems.hasFocus();
            if (hadFocus && isResumed() && !isHidden()) input.requestFocus();
            suggestionSection.setVisibility(View.GONE);
            suggestionItems.removeAllViews();
        }
    }

    public boolean handleDirectionKey(KeyEvent event, View focused) {
        if (focused == null || isHidden() || suggestionSection == null) {
            return false;
        }
        int code = event.getKeyCode();
        if (tvKeyboard != null && (code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            return handleTvConfirm(event, focused);
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (focused == input && code == KeyEvent.KEYCODE_DPAD_UP) {
            View tab = requireActivity().findViewById(R.id.search_tab_title);
            if (tab != null && tab.requestFocus()) return true;
        }
        if (tvKeyboard != null) return handleTvDirection(code, focused);
        if (suggestionSection.getVisibility() != View.VISIBLE) return false;
        if (focused == input && code == KeyEvent.KEYCODE_DPAD_DOWN) {
            return suggestionItems.getChildAt(0).requestFocus();
        }
        int position = suggestionItems.indexOfChild(focused);
        if (position < 0) return false;
        if (code == KeyEvent.KEYCODE_DPAD_UP) return input.requestFocus();
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            int next = position + (code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            if (next >= 0 && next < suggestionItems.getChildCount()) {
                suggestionItems.getChildAt(next).requestFocus();
            }
            return true;
        }
        return false;
    }

    private boolean handleTvConfirm(KeyEvent event, View focused) {
        boolean control = tvKeyboard.owns(focused) || suggestionItems.indexOfChild(focused) >= 0;
        if (event.getAction() == KeyEvent.ACTION_DOWN && control) {
            if (event.getRepeatCount() == 0 && focused.isEnabled()) {
                clearTvConfirm();
                armedTvControl = focused;
                focused.setPressed(true);
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP && armedTvControl != null) {
            View pressed = armedTvControl;
            clearTvConfirm();
            if (focused == pressed && control && !event.isCanceled() && pressed.isShown() && pressed.isEnabled()) {
                pressed.performClick();
            }
            return true;
        }
        return false;
    }

    private void clearTvConfirm() {
        if (armedTvControl != null) armedTvControl.setPressed(false);
        armedTvControl = null;
    }

    private boolean handleTvDirection(int direction, View focused) {
        View firstSuggestion = suggestionItems.getChildAt(0);
        GridLayoutManager layout = (GridLayoutManager) grid.getLayoutManager();
        RecyclerView.ViewHolder first = grid.findViewHolderForAdapterPosition(layout.findFirstVisibleItemPosition());
        View result = first == null ? null : first.itemView;
        int candidate = suggestionItems.indexOfChild(focused);
        if (candidate >= 0) {
            switch (direction) {
                case KeyEvent.KEYCODE_DPAD_LEFT: return tvKeyboard.moveBackLeft();
                case KeyEvent.KEYCODE_DPAD_RIGHT: return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (candidate > 0) suggestionItems.getChildAt(candidate - 1).requestFocus();
                    else input.requestFocus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    View next = suggestionItems.getChildAt(candidate + 1);
                    if (next != null) next.requestFocus();
                    else if (result != null) result.requestFocus();
                    return true;
                default: return false;
            }
        }
        View card = grid.findContainingItemView(focused);
        if (card != null) {
            int position = grid.getChildAdapterPosition(card);
            int span = layout.getSpanCount();
            if (position >= 0 && direction == KeyEvent.KEYCODE_DPAD_LEFT && position % span == 0) {
                return tvKeyboard.moveBackLeft();
            }
            if (position >= 0 && position < span && direction == KeyEvent.KEYCODE_DPAD_UP) {
                return (firstSuggestion == null ? submitButton : firstSuggestion).requestFocus();
            }
            return false;
        }
        return tvKeyboard.move(focused, direction, firstSuggestion == null ? result : firstSuggestion);
    }

    public void refreshShortcutHints() {
        if (phoneSearchButton == null) return;
        boolean iconOnly = usesTvKeyboard(requireContext());
        if (TvBoxApp.get().settings().showShortcutHints()) {
            TvUi.shortcut(phoneSearchButton, iconOnly ? "" : getText(R.string.search_phone_action),
                    getText(R.string.search_phone_menu_shortcut));
        } else {
            phoneSearchButton.setText(iconOnly ? "" : getText(R.string.search_phone_action));
        }
    }

    public void openPhoneSearch() {
        if (!canUsePhoneSearch() || phoneSearchSession != null
                || (phoneNetworkDialog != null && phoneNetworkDialog.isShowing())) return;
        clearTitleSuggestions();
        List<String> addresses = LanQrDialog.localIpv4s();
        if (addresses.isEmpty()) {
            showPhoneMessage(R.string.qr_no_lan);
        } else if (addresses.size() == 1) {
            openPhoneSearchAt(addresses.get(0));
        } else {
            phoneNetworkDialog = TvDialogs.singleChoice(requireActivity(), getString(R.string.qr_choose_network),
                    addresses, 0, index -> openPhoneSearchAt(addresses.get(index)));
        }
    }

    void openPhoneSearchAt(String address) {
        if (!canUsePhoneSearch() || phoneSearchSession != null) return;
        clearTitleSuggestions();
        ConfigHttpServer session;
        try {
            session = createPhoneSearchSession(InetAddress.getByName(address),
                    (submitted, fields) -> {
                        if (submitted != phoneSearchSession || !canUsePhoneSearch()) return false;
                        pendingFocus = null;
                        presetQuery(fields.get("query"));
                        return true;
                    }, this::onPhoneSearchClosed);
        } catch (UnknownHostException | IllegalArgumentException error) {
            showPhoneMessage(R.string.qr_no_lan);
            return;
        }
        if (!session.start()) {
            showPhoneMessage(R.string.qr_start_failed);
            return;
        }
        phoneSearchSession = session;
        String url = "http://" + address + ":" + session.port() + "/" + session.token();
        phoneQrDialog = LanQrDialog.create(requireActivity(), R.string.search_phone_title,
                R.string.search_phone_hint, url);
        phoneQrDialog.setOnDismissListener(dialog -> {
            if (phoneSearchSession != session) return;
            closePhoneSearch();
            if (canUsePhoneSearch()) phoneSearchButton.requestFocus();
        });
        phoneQrDialog.show();
    }

    protected ConfigHttpServer createPhoneSearchSession(InetAddress address, ConfigHttpServer.SubmitListener submit,
                                                        ConfigHttpServer.CloseListener close) {
        return new ConfigHttpServer(ConfigHttpServer.Mode.SEARCH, address, submit, close);
    }

    private void onPhoneSearchClosed(ConfigHttpServer session, ConfigHttpServer.CloseReason reason) {
        if (session != phoneSearchSession) return;
        if (phoneQrDialog != null) phoneQrDialog.dismiss();
        if (canUsePhoneSearch()) {
            if (reason == ConfigHttpServer.CloseReason.EXPIRED) showPhoneMessage(R.string.qr_expired);
            else if (reason == ConfigHttpServer.CloseReason.FAILURES) showPhoneMessage(R.string.qr_failures);
        }
    }

    private boolean canUsePhoneSearch() {
        return isAdded() && isResumed() && !isHidden() && getView() != null;
    }

    private void showPhoneMessage(int resId) {
        Toast.makeText(requireActivity(), resId, Toast.LENGTH_SHORT).show();
    }

    private void closePhoneSearch() {
        ConfigHttpServer session = phoneSearchSession;
        phoneSearchSession = null;
        if (session != null) session.stop();
        AlertDialog qr = phoneQrDialog;
        phoneQrDialog = null;
        if (qr != null) qr.dismiss();
        AlertDialog chooser = phoneNetworkDialog;
        phoneNetworkDialog = null;
        if (chooser != null) chooser.dismiss();
    }

    @Override public void onStop() {
        closePhoneSearch();
        super.onStop();
    }

    @Override public void onPause() {
        clearTvConfirm();
        clearTitleSuggestions();
        super.onPause();
    }

    private void startSearch(String rawQuery) {
        clearTitleSuggestions();
        final String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isEmpty()) {
            if (isAdded()) {
                android.widget.Toast.makeText(getActivity(),
                        "请输入搜索关键词", android.widget.Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (query.length() > AppConstants.SEARCH_QUERY_MAX_LENGTH) {
            query2 = query.substring(0, AppConstants.SEARCH_QUERY_MAX_LENGTH);
        } else {
            query2 = query;
        }
        // 新搜索：取消旧搜索；离开页面导致的取消不计失败
        cancelSearch();
        refreshSourceResults = false;
        final int rid = requestId;
        lastQuery = query2;
        adapter.clear();
        status.setVisibility(View.GONE);
        hideKeyboard();
        if (TvBoxApp.get().settings().allApis().isEmpty()) {
            state.showEmpty(getString(R.string.source_none_enabled_hint));
            return;
        }
        state.showLoading("正在搜索…");

        searchHandle = TvBoxApp.get().search().search(query2, new MultiSourceSearch.Listener() {
            @Override
            public void onIncremental(List<Movie> merged, int completed, int totalSources,
                                      int foundCount) {
                if (rid != requestId || !isAdded() || getView() == null) {
                    return;
                }
                renderResults(merged, false);
                status.setText("已完成 " + completed + "/" + totalSources
                        + " 条线路 · 找到 " + foundCount + " 个结果");
                status.setVisibility(View.VISIBLE);
                if (!merged.isEmpty()) {
                    state.showContent();
                    if (!isHidden() && PageFocusState.restore(getView(), pendingFocus)) pendingFocus = null;
                }
            }

            @Override
            public void onFinished(List<Movie> merged, boolean anySuccess) {
                if (rid != requestId || !isAdded() || getView() == null) {
                    return;
                }
                if (merged.isEmpty()) {
                    state.showEmpty(anySuccess
                            ? "没有找到相关影片，可以换个关键词或视频接口。"
                            : "搜索失败，请检查网络或切换视频接口。");
                } else {
                    renderResults(merged, false);
                    state.showContent();
                }
            }
        });
    }

    private String query2;

    /** 增量渲染：按 key 全量比对，避免追加重复（merger 已去重，这里防御）。 */
    private void renderResults(List<Movie> merged, boolean appendOnly) {
        List<PosterEntry> entries = new ArrayList<PosterEntry>();
        for (Movie m : merged) {
            int sources = Math.max(1, m.availableSourceIds.size());
            entries.add(new PosterEntry(NameNormalizer.dedupeKey(m.name, m.year), m.name,
                    TvUi.movieMetadata(m), m.posterUrl, m, getString(R.string.tv_source_badge, sources)));
        }
        adapter.updateEntries(entries);
    }

    private void hideKeyboard() {
        if (getActivity() == null) {
            return;
        }
        InputMethodManager imm = (InputMethodManager)
                getActivity().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && input.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
    }

    @Override
    public void onDestroyView() {
        clearTvConfirm();
        clearTitleSuggestions();
        input.removeTextChangedListener(suggestionWatcher);
        closePhoneSearch();
        // 离开页面取消搜索；取消不计失败、不显示错误
        cancelSearch();
        super.onDestroyView();
        input = null;
        phoneSearchButton = null;
        submitButton = null;
        suggestionSection = null;
        suggestionScroll = null;
        suggestionItems = null;
        tvKeyboard = null;
        grid = null;
    }
}
