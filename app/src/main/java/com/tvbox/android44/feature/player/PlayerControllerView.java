package com.tvbox.android44.feature.player;

import android.graphics.Rect;
import android.os.Handler;
import android.view.View;
import android.widget.SeekBar;
import android.widget.TextView;

import com.tvbox.android44.R;
import com.tvbox.android44.common.ui.TvUi;
import com.tvbox.android44.common.AppConstants;

/**
 * 点播播放器控制层：显示/自动隐藏（5 秒）、进度、倍速、上下集和设置。
 */
public class PlayerControllerView {

    public interface Listener {
        void onTogglePlay();

        void onPrevEpisode();

        void onNextEpisode();

        void onCycleSpeed();

        void onOpenSettings();

        void onSeekTo(int progressPercent);
    }

    private final View root;
    private final TextView title;
    private final TextView sub;
    private final TextView intro;
    private final TextView position;
    private final TextView duration;
    private final SeekBar seek;
    private final TextView toggle;
    private final TextView speed;
    private final View settings;
    private final View[] actions;
    private View lastAction;
    private final Listener listener;
    private final Handler main = new Handler();
    private boolean shown;
    private boolean dragging;
    private boolean playing;
    private boolean liveMode;
    private final boolean showShortcutHints;
    private Runnable visibilityChanged;

    private final Runnable hideRunnable = new Runnable() {
        @Override
        public void run() {
            if (shown && playing && !dragging) {
                hide();
            }
        }
    };

    public PlayerControllerView(View rootView, Listener listener) {
        this(rootView, listener, true);
    }

    public PlayerControllerView(View rootView, Listener listener, boolean showShortcutHints) {
        this.root = rootView;
        this.listener = listener;
        this.showShortcutHints = showShortcutHints;
        title = rootView.findViewById(R.id.player_title);
        sub = rootView.findViewById(R.id.player_sub);
        intro = rootView.findViewById(R.id.player_intro_status);
        position = rootView.findViewById(R.id.player_position);
        duration = rootView.findViewById(R.id.player_duration);
        seek = rootView.findViewById(R.id.player_seek);
        toggle = rootView.findViewById(R.id.player_toggle);
        speed = rootView.findViewById(R.id.player_speed);
        TextView prev = rootView.findViewById(R.id.player_prev);
        TextView next = rootView.findViewById(R.id.player_next);
        settings = rootView.findViewById(R.id.player_settings);
        if (showShortcutHints) {
            TvUi.shortcut(prev, prev.getText(), "1");
            TvUi.shortcut(next, next.getText(), "3");
        }
        TvUi.leadingIcon((TextView) settings, R.drawable.tv_ic_settings);
        setPlayIntent(false);
        setSpeedLabel(1.0f);
        actions = new View[]{prev, toggle, next, speed, settings};
        lastAction = toggle;
        for (final View action : actions) {
            action.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View view, boolean focused) {
                    if (focused) { lastAction = action; scheduleHide(); }
                }
            });
        }
        seek.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View view, boolean focused) {
                if (focused) scheduleHide();
            }
        });

        prev.setOnClickListener(v -> listener.onPrevEpisode());
        toggle.setOnClickListener(v -> listener.onTogglePlay());
        next.setOnClickListener(v -> listener.onNextEpisode());
        speed.setOnClickListener(v -> listener.onCycleSpeed());
        settings.setOnClickListener(v -> listener.onOpenSettings());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && dragging) {
                    updateTimeFromProgress(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                listener.onSeekTo(bar.getProgress());
                scheduleHide();
            }
        });
    }

    public void focusSettings() {
        focus(settings);
    }

    public void setTitles(String mainTitle, String subTitle) {
        title.setText(mainTitle);
        sub.setText(subTitle == null ? "" : subTitle);
    }

    public void setIntroLabel(CharSequence value) {
        intro.setText(value);
    }

    public void setLiveMode(boolean liveMode) {
        this.liveMode = liveMode;
    }

    public void setPlaying(boolean playing) {
        this.playing = playing;
        if (shown) {
            scheduleHide();
        }
    }

    public void setPlayIntent(boolean playWhenReady) {
        toggle.setContentDescription(toggle.getResources().getText(playWhenReady ? R.string.pause : R.string.play));
        toggle.setCompoundDrawables(TvUi.icon(toggle.getContext(),
                playWhenReady ? R.drawable.tv_ic_pause : R.drawable.tv_ic_play,
                R.color.chip_selected_text, 20), null, null, null);
    }

    public void setSpeedLabel(float speedValue) {
        if (liveMode) {
            speed.setText("直播");
        } else {
            String label = String.format(java.util.Locale.US, "%.2fx", speedValue);
            if (showShortcutHints) {
                TvUi.shortcut(speed, label, speed.getResources().getText(R.string.player_menu_shortcut));
            } else {
                speed.setText(label);
            }
        }
    }

    boolean isScrubbing() {
        return dragging;
    }

    public void updateTime(long positionMs, long durationMs) {
        if (!dragging) {
            if (durationMs > 0) {
                seek.setMax(1000);
                seek.setProgress((int) (positionMs * 1000 / durationMs));
            }
            position.setText(formatTime(positionMs));
            duration.setText(durationMs > 0 ? formatTime(durationMs) : "--:--");
        }
    }

    private void updateTimeFromProgress(int progress) {
        long dur = parseDuration();
        position.setText(formatTime(dur * progress / 1000));
    }

    private long parseDuration() {
        String d = duration.getText().toString();
        String[] parts = d.split(":");
        try {
            if (parts.length == 3) {
                return (Long.parseLong(parts[0]) * 3600 + Long.parseLong(parts[1]) * 60
                        + Long.parseLong(parts[2])) * 1000L;
            }
            if (parts.length == 2) {
                return (Long.parseLong(parts[0]) * 60 + Long.parseLong(parts[1])) * 1000L;
            }
        } catch (NumberFormatException ignored) {
        }
        return 0;
    }

    public void show() {
        shown = true;
        root.setVisibility(View.VISIBLE);
        scheduleHide();
        if (visibilityChanged != null) visibilityChanged.run();
    }

    public void hide() {
        shown = false;
        root.setVisibility(View.GONE);
        main.removeCallbacks(hideRunnable);
        if (visibilityChanged != null) visibilityChanged.run();
    }

    public void setOnVisibilityChanged(Runnable listener) {
        visibilityChanged = listener;
    }

    public boolean isShown() {
        return shown;
    }

    /** 弹窗/控制层打开时把焦点放入控制层。 */
    public void focusPlayToggle() {
        focus(toggle);
    }

    /** Keep the selected action when the player is replaced for another episode/line. */
    public void focusCurrentControl() {
        if (root.findFocus() == null) focus(lastAction);
    }

    public boolean isSeekFocused() {
        return shown && seek.hasFocus();
    }

    /** TV focus order is explicit; left/right must not become a global seek action. */
    public void moveFocus(int direction) {
        View current = root.findFocus();
        if (current == null) { focus(lastAction); return; }
        if (direction == View.FOCUS_UP) {
            focus(seek);
        } else if (direction == View.FOCUS_DOWN) {
            if (current == seek) focus(lastAction);
        } else if (current != seek) {
            for (int i = 0; i < actions.length; i++) {
                if (actions[i] == current) {
                    int next = Math.max(0, Math.min(actions.length - 1,
                            i + (direction == View.FOCUS_LEFT ? -1 : 1)));
                    focus(actions[next]);
                    break;
                }
            }
        }
        scheduleHide();
    }

    public void activateFocusedControl() {
        scheduleHide();
        View current = root.findFocus();
        if (current == seek) return;
        for (View action : actions) {
            if (current == action) { action.performClick(); return; }
        }
        focusPlayToggle();
        toggle.performClick();
    }

    private void focus(View control) {
        control.requestFocus();
        control.requestRectangleOnScreen(new Rect(0, 0, control.getWidth(), control.getHeight()), true);
    }

    public void scheduleHide() {
        main.removeCallbacks(hideRunnable);
        main.postDelayed(hideRunnable, AppConstants.CONTROLLER_HIDE_DELAY_MS);
    }

    public void destroy() {
        main.removeCallbacks(hideRunnable);
    }

    public static String formatTime(long ms) {
        if (ms < 0) {
            ms = 0;
        }
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) {
            return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(java.util.Locale.US, "%02d:%02d", m, s);
    }
}
