package com.tvbox.android44.feature.player;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.tvbox.android44.R;
import com.tvbox.android44.data.local.SettingsRepository;

import java.util.ArrayList;
import java.util.List;

/** Remote-friendly list pages in a single right-aligned playback panel. */
public final class PlayerOptionsDialog extends Dialog {

    private static final int[] INTRO_PRESETS = {0, 15, 30, 45, 60, 90, 120};
    private final TextView heading;
    private final ListView list;
    private Runnable backAction;
    private int introDraft;
    private boolean editingOutro;

    public interface IntChoice {
        void select(int value);
    }

    static final class Option {
        final CharSequence label;
        final CharSequence value;
        final Runnable action;

        Option(CharSequence label, CharSequence value, Runnable action) {
            this.label = label;
            this.value = value;
            this.action = action;
        }
    }

    PlayerOptionsDialog(Context context) {
        super(context);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xF2212422);
        panel.setPadding(dp(12), dp(12), dp(12), dp(12));

        heading = new TextView(context);
        heading.setTextSize(18);
        heading.setTextColor(context.getResources().getColor(R.color.text_primary));
        heading.setPadding(dp(9), dp(10), dp(9), dp(12));
        panel.addView(heading, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        list = new ListView(context);
        list.setId(android.R.id.list);
        list.setSelector(R.drawable.bg_picker_focus);
        list.setItemsCanFocus(false);
        list.setDivider(new ColorDrawable(0x35687970));
        list.setDividerHeight(dp(1));
        list.setOnItemClickListener((parent, view, position, id) ->
                ((Option) parent.getItemAtPosition(position)).action.run());
        panel.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(panel);
        setCanceledOnTouchOutside(false);
    }

    @Override public void show() {
        super.show();
        Window window = getWindow();
        if (window != null) {
            window.setGravity(Gravity.RIGHT | Gravity.TOP);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            window.setLayout(Math.min(dp(300),
                    Math.round(getContext().getResources().getDisplayMetrics().widthPixels * 0.88f)),
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        list.requestFocus();
    }

    @Override public void onBackPressed() {
        if (backAction == null) super.onBackPressed();
        else backAction.run();
    }

    void showPage(CharSequence title, List<Option> options, int selected, Runnable back) {
        heading.setText(title);
        backAction = back;
        list.setAdapter(new ArrayAdapter<Option>(getContext(), android.R.layout.simple_list_item_1, options) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                LinearLayout row = (LinearLayout) recycled;
                if (row == null) {
                    row = new LinearLayout(getContext());
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(dp(9), dp(8), dp(9), dp(8));
                    row.setMinimumHeight(dp(44));
                    TextView name = new TextView(getContext());
                    name.setTextSize(15);
                    name.setTextColor(getContext().getResources().getColor(R.color.text_primary));
                    row.addView(name);
                    TextView value = new TextView(getContext());
                    value.setTextSize(12);
                    value.setTextColor(getContext().getResources().getColor(R.color.text_secondary));
                    row.addView(value);
                }
                Option option = getItem(position);
                TextView name = (TextView) row.getChildAt(0);
                TextView value = (TextView) row.getChildAt(1);
                name.setText(option.label);
                value.setText(option.value);
                value.setVisibility(option.value == null || option.value.length() == 0 ? View.GONE : View.VISIBLE);
                return row;
            }
        });
        list.requestFocus();
        if (!options.isEmpty()) list.setSelection(Math.max(0, Math.min(selected, options.size() - 1)));
    }

    void editIntro(int seconds, IntChoice onSave, Runnable onBack) {
        editSkip(false, seconds, onSave, onBack);
    }

    void editSkip(boolean outro, int seconds, IntChoice onSave, Runnable onBack) {
        editingOutro = outro;
        introDraft = seconds;
        showIntro(onSave, onBack, 0);
    }

    private void showIntro(IntChoice onSave, Runnable onBack, int selected) {
        Context context = getContext();
        List<Option> options = new ArrayList<>();
        options.add(new Option(context.getText(R.string.player_intro_minus), null,
                () -> adjustIntro(-5, onSave, onBack, 0)));
        options.add(new Option(context.getText(R.string.player_intro_plus), null,
                () -> adjustIntro(5, onSave, onBack, 1)));
        options.add(new Option(context.getText(R.string.player_options_save), null,
                () -> onSave.select(introDraft)));
        for (int i = 0; i < INTRO_PRESETS.length; i++) {
            int preset = INTRO_PRESETS[i];
            int position = i + 3;
            CharSequence current = preset == introDraft ? context.getText(R.string.player_option_current) : null;
            options.add(new Option(introLabel(context, preset), current, () -> {
                introDraft = preset;
                showIntro(onSave, onBack, position);
            }));
        }
        if (onBack != null) {
            options.add(new Option(context.getText(R.string.player_skip_use_default), null, () -> onSave.select(-1)));
        }
        showPage(context.getString(editingOutro ? R.string.player_outro_adjust : R.string.player_intro_adjust,
                        introLabel(context, introDraft)),
                options, selected, onBack);
    }

    private void adjustIntro(int offset, IntChoice onSave, Runnable onBack, int selected) {
        introDraft = Math.max(0, Math.min(SettingsRepository.MAX_INTRO_SKIP_SECONDS, introDraft + offset));
        showIntro(onSave, onBack, selected);
    }

    public static Dialog editDefaultIntro(Context context, int seconds, IntChoice onSave) {
        return editDefaultSkip(context, false, seconds, onSave);
    }

    public static Dialog editDefaultSkip(Context context, boolean outro, int seconds, IntChoice onSave) {
        PlayerOptionsDialog dialog = new PlayerOptionsDialog(context);
        dialog.editSkip(outro, seconds, value -> {
            onSave.select(value);
            dialog.dismiss();
        }, null);
        dialog.show();
        return dialog;
    }

    public static String introLabel(Context context, int seconds) {
        return seconds == 0 ? context.getString(R.string.player_intro_off)
                : context.getString(R.string.player_intro_duration, seconds);
    }

    private int dp(int value) {
        return Math.round(value * getContext().getResources().getDisplayMetrics().density);
    }
}
