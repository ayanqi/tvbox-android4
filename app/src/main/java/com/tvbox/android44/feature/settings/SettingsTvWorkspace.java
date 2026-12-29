package com.tvbox.android44.feature.settings;

import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.tvbox.android44.R;

/** Shares the existing settings rows but gives remotes a separate category rail. */
final class SettingsTvWorkspace {
    private static final int[][] ROWS = {
            {R.id.settings_font, R.id.settings_shortcut_hints},
            {R.id.settings_auto_line, R.id.settings_intro_skip, R.id.settings_outro_skip,
                    R.id.settings_vod_wait, R.id.settings_vod_ad_skip, R.id.settings_decoder_mode,
                    R.id.settings_playback_clock, R.id.settings_playback_progress,
                    R.id.settings_cache_manager, R.id.settings_stats, R.id.settings_stats_clear},
            {R.id.settings_api, R.id.settings_default_apis, R.id.settings_api_manage, R.id.settings_api_qr,
                    R.id.settings_douban_hot},
            {R.id.settings_ai_provider, R.id.settings_ai_key, R.id.settings_ai_qr},
            {R.id.settings_check_toggle, R.id.settings_update_action},
            {}
    };
    private static final int[] CATEGORY_IDS = {R.id.settings_category_appearance,
            R.id.settings_category_playback, R.id.settings_category_video, R.id.settings_category_ai,
            R.id.settings_category_update, R.id.settings_category_about};
    private static final int[] TITLES = {R.id.settings_group_appearance_title, R.id.settings_group_playback_title,
            R.id.settings_group_video_title, R.id.settings_group_ai_title, R.id.settings_group_update_title,
            R.id.settings_group_about_title};
    private final View root;
    private final ScrollView contents;
    private final TextView[] categories = new TextView[CATEGORY_IDS.length];
    private final View[][] sections = new View[CATEGORY_IDS.length][];
    private final int[] lastRow = new int[CATEGORY_IDS.length];
    private int selected = -1;

    SettingsTvWorkspace(LayoutInflater inflater, ViewGroup parent, ScrollView legacy, int initial) {
        root = inflater.inflate(R.layout.layout_settings_tv_workspace, parent, false);
        contents = legacy;
        LinearLayout body = (LinearLayout) legacy.getChildAt(0);
        View heading = body.getChildAt(0);
        body.removeView(heading);
        ((ViewGroup) root.findViewById(R.id.settings_tv_header)).addView(heading);
        body.setPadding(0, 0, 0, body.getPaddingBottom());
        ((ViewGroup) root.findViewById(R.id.settings_tv_panel)).addView(legacy,
                new ViewGroup.LayoutParams(-1, -1));
        LinearLayout rail = root.findViewById(R.id.settings_tv_categories);
        int gap = Math.round(root.getResources().getDisplayMetrics().density * 5);
        for (int i = 0; i < CATEGORY_IDS.length; i++) {
            TextView title = root.findViewById(TITLES[i]);
            sections[i] = ROWS[i].length == 0
                    ? new View[] {title, root.findViewById(R.id.settings_about_qq), root.findViewById(R.id.settings_open_source)}
                    : new View[] {title, (View) root.findViewById(ROWS[i][0]).getParent()};
            TextView button = new TextView(new ContextThemeWrapper(root.getContext(), R.style.Widget_Tv_Pill));
            categories[i] = button;
            button.setId(CATEGORY_IDS[i]);
            button.setText(title.getText());
            button.setFocusable(true);
            button.setClickable(true);
            button.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = gap;
            rail.addView(button, lp);
            final int index = i;
            button.setOnFocusChangeListener((view, focused) -> { if (focused) show(index); });
            button.setOnClickListener(view -> { show(index); focusContent(); });
        }
        focusCategoryVisibility(initial);
    }

    View root() { return root; }
    int category() { return selected; }
    int entry() { return CATEGORY_IDS[selected]; }

    void revealRow(int id) {
        id = SettingsFragment.navigationRowId(id);
        for (int i = 0; i < ROWS.length; i++) {
            if (indexOf(ROWS[i], id) >= 0) {
                show(i);
                return;
            }
        }
    }

    private void focusCategoryVisibility(int initial) {
        show(Math.max(0, Math.min(initial, categories.length - 1)));
    }

    private void show(int index) {
        if (selected == index) return;
        selected = index;
        for (int i = 0; i < categories.length; i++) {
            categories[i].setSelected(i == index);
            for (View part : sections[i]) part.setVisibility(i == index ? View.VISIBLE : View.GONE);
        }
        contents.scrollTo(0, 0);
    }

    boolean move(int id, int key) {
        int cat = indexOf(CATEGORY_IDS, id);
        if (cat >= 0) {
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT) focusContent();
            else if (key == KeyEvent.KEYCODE_DPAD_UP) focus(cat > 0 ? CATEGORY_IDS[cat - 1] : R.id.settings_back_home);
            else if (key == KeyEvent.KEYCODE_DPAD_DOWN && cat + 1 < categories.length) focus(CATEGORY_IDS[cat + 1]);
            return true;
        }
        int rowId = SettingsFragment.navigationRowId(id);
        int row = indexOf(ROWS[selected], rowId);
        if (row < 0) return false;
        if (key == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (id == R.id.settings_font_plus) {
                if (focus(R.id.settings_font_minus)) return true;
            }
            lastRow[selected] = rowId;
            focus(entry());
        } else if (key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (id == R.id.settings_font_minus) focus(R.id.settings_font_plus);
            return true;
        } else if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) {
            int step = key == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
            for (int i = row + step; i >= 0 && i < ROWS[selected].length; i += step) {
                if (focus(ROWS[selected][i])) return true;
            }
        }
        return true;
    }

    private void focusContent() {
        if (focus(lastRow[selected])) return;
        for (int id : ROWS[selected]) if (focus(id)) return;
    }

    private boolean focus(int id) {
        if (id == 0) return false;
        View view = root.findViewById(id);
        if (id == R.id.settings_font && view instanceof SettingsRow) {
            return ((SettingsRow) view).focusPrimaryControl();
        }
        return view != null && view.isShown() && view.isEnabled() && view.requestFocus();
    }

    private static int indexOf(int[] ids, int target) {
        for (int i = 0; i < ids.length; i++) if (ids[i] == target) return i;
        return -1;
    }
}
