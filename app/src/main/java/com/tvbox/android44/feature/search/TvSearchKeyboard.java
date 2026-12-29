package com.tvbox.android44.feature.search;

import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.tvbox.android44.R;

/** Stable directional navigation across three letter rows and a separate number row. */
final class TvSearchKeyboard {
    private static final String KEYS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final int[] ROW_STARTS = {0, 9, 18, 26, KEYS.length()};
    private static final int[] ACTION_IDS = {R.id.search_phone, R.id.search_cursor_left,
            R.id.search_cursor_right, R.id.search_delete_character, R.id.search_button};
    private final View input;
    private final View[] actions = new View[ACTION_IDS.length];
    private final TextView[] keys = new TextView[KEYS.length()];
    private View lastLeftFocus;

    interface Listener { void insert(char value); }

    TvSearchKeyboard(View root, LinearLayout keyboard, View input, Listener listener) {
        this.input = input;
        for (int i = 0; i < ACTION_IDS.length; i++) actions[i] = root.findViewById(ACTION_IDS[i]);
        LayoutInflater inflater = LayoutInflater.from(keyboard.getContext());
        int gap = Math.round(4 * keyboard.getResources().getDisplayMetrics().density);
        for (int r = 0; r + 1 < ROW_STARTS.length; r++) {
            LinearLayout row = new LinearLayout(keyboard.getContext());
            keyboard.addView(row, new LinearLayout.LayoutParams(-1, -2));
            for (int i = ROW_STARTS[r]; i < ROW_STARTS[r + 1]; i++) {
                char character = KEYS.charAt(i);
                TextView key = (TextView) inflater.inflate(R.layout.item_tv_search_key, row, false);
                key.setText(String.valueOf(character));
                key.setOnClickListener(v -> listener.insert(character));
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                params.leftMargin = i == ROW_STARTS[r] ? 0 : gap;
                params.bottomMargin = gap;
                row.addView(key, params);
                keys[i] = key;
            }
        }
    }

    boolean move(View focused, int direction, View right) {
        if (focused == input) {
            if (direction == KeyEvent.KEYCODE_DPAD_DOWN) return actions[0].requestFocus();
            return false; // Left/right edit the text here, independently of the action buttons.
        }
        int action = indexOf(actions, focused);
        if (action >= 0) {
            if (direction == KeyEvent.KEYCODE_DPAD_UP) return input.requestFocus();
            if (direction == KeyEvent.KEYCODE_DPAD_DOWN) return keys[map(action, actions.length, ROW_STARTS[1])].requestFocus();
            if (direction == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (action > 0) actions[action - 1].requestFocus();
                return true;
            }
            if (direction == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action + 1 < actions.length) actions[action + 1].requestFocus();
                else crossRight(focused, right);
                return true;
            }
            return false;
        }
        int key = indexOf(keys, focused);
        if (key < 0) return false;
        int row = 0;
        while (key >= ROW_STARTS[row + 1]) row++;
        int col = key - ROW_STARTS[row];
        int count = ROW_STARTS[row + 1] - ROW_STARTS[row];
        switch (direction) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (row == 0) actions[map(col, count, actions.length)].requestFocus();
                else keys[ROW_STARTS[row - 1] + map(col, count, ROW_STARTS[row] - ROW_STARTS[row - 1])].requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (row + 2 < ROW_STARTS.length) {
                    keys[ROW_STARTS[row + 1] + map(col, count, ROW_STARTS[row + 2] - ROW_STARTS[row + 1])].requestFocus();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (col > 0) keys[key - 1].requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (col + 1 < count) keys[key + 1].requestFocus();
                else crossRight(focused, right);
                return true;
            default: return false;
        }
    }

    private static int map(int column, int from, int to) {
        return Math.min(to - 1, (int) ((column + 0.5f) * to / from));
    }

    private void crossRight(View focused, View right) {
        if (right != null && right.requestFocus()) lastLeftFocus = focused;
    }

    boolean moveBackLeft() {
        return (lastLeftFocus == null ? actions[actions.length - 1] : lastLeftFocus).requestFocus();
    }

    boolean owns(View view) {
        return indexOf(actions, view) >= 0 || indexOf(keys, view) >= 0;
    }

    private static int indexOf(View[] views, View target) {
        for (int i = 0; i < views.length; i++) if (views[i] == target) return i;
        return -1;
    }
}
