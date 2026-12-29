package com.tvbox.android44.feature.settings;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import com.tvbox.android44.R;

/** One remote focus stop for the label, current value and disclosure indicator. */
public final class SettingsRow extends LinearLayout {
    private final TextView label;
    private final TextView value;
    private final TextView indicator;
    private SwitchCompat toggle;
    private TextView decrement;
    private TextView increment;
    private boolean stepper;

    public SettingsRow(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(dp(52));
        setPadding(dp(14), dp(9), dp(13), dp(9));
        setBackgroundResource(R.drawable.bg_settings_row);
        setFocusable(true);
        setClickable(true);

        label = text(context, 16, R.color.text_primary);
        label.setMaxLines(2);
        value = text(context, 14, R.color.text_secondary);
        value.setDuplicateParentStateEnabled(true);
        value.setTextColor(androidx.appcompat.content.res.AppCompatResources.getColorStateList(context, R.color.tv_settings_value));
        value.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        value.setMaxLines(1);
        LayoutParams valueLayout = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.82f);
        valueLayout.leftMargin = dp(6);
        addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(value, valueLayout);

        indicator = text(context, 18, R.color.accent);
        indicator.setText(R.string.settings_row_arrow);
        LayoutParams indicatorLayout = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        indicatorLayout.leftMargin = dp(7);
        addView(indicator, indicatorLayout);
        TypedArray attributes = context.obtainStyledAttributes(attrs, new int[]{android.R.attr.text});
        try { label.setText(attributes.getText(0)); }
        finally { attributes.recycle(); }
        setValue(null);
    }

    public void setLabel(int text) {
        label.setText(text);
        updateAccessibility();
    }

    public void setValue(CharSequence text) {
        value.setText(text);
        value.setVisibility(TextUtils.isEmpty(text) ? GONE : VISIBLE);
        updateAccessibility();
    }

    public void setToggleState(boolean checked) {
        if (toggle == null) {
            indicator.setVisibility(GONE);
            toggle = new SwitchCompat(getContext()) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    // Taps and D-pad clicks both go through the single settings row.
                    return false;
                }
            };
            toggle.setFocusable(false);
            toggle.setClickable(false);
            toggle.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(toggle, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            value.getLayoutParams().width = LayoutParams.WRAP_CONTENT;
            ((LayoutParams) value.getLayoutParams()).weight = 0;
            ((LayoutParams) value.getLayoutParams()).rightMargin = dp(8);
        }
        toggle.setChecked(checked);
        setValue(getResources().getText(checked ? R.string.enabled : R.string.disabled));
    }

    /**
     * Turn this row into a two-stop stepper between the label and its value.
     * The row delegates focus to its two buttons so both touch and D-pad users
     * can explicitly select +/- without relying on a center-click dialog.
     */
    public void setStepper(CharSequence text, OnClickListener onDecrement, OnClickListener onIncrement) {
        if (decrement == null) {
            decrement = stepperButton(R.id.settings_font_minus, R.string.font_size_minus,
                    R.string.font_size_decrease);
            increment = stepperButton(R.id.settings_font_plus, R.string.font_size_plus,
                    R.string.font_size_increase);
            LayoutParams minusLayout = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            minusLayout.rightMargin = dp(4);
            addView(decrement, 1, minusLayout);
            LayoutParams plusLayout = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            plusLayout.leftMargin = dp(4);
            addView(increment, 3, plusLayout);
        }
        decrement.setOnClickListener(onDecrement);
        increment.setOnClickListener(onIncrement);
        stepper = true;
        setFocusable(false);
        setClickable(false);
        indicator.setVisibility(GONE);
        value.setDuplicateParentStateEnabled(false);
        value.setTextColor(getResources().getColor(R.color.text_primary));
        value.setGravity(Gravity.CENTER);
        LayoutParams valueLayout = (LayoutParams) value.getLayoutParams();
        valueLayout.width = 0;
        valueLayout.weight = 0.55f;
        valueLayout.leftMargin = dp(4);
        valueLayout.rightMargin = dp(4);
        value.setTextSize(16);
        setValue(text);
    }

    /** Enable or dim the +/- controls at the configured range boundaries. */
    public void setStepperEnabled(boolean canDecrease, boolean canIncrease) {
        if (decrement == null || increment == null) return;
        decrement.setEnabled(canDecrease);
        increment.setEnabled(canIncrease);
        decrement.setAlpha(canDecrease ? 1f : 0.42f);
        increment.setAlpha(canIncrease ? 1f : 0.42f);
        updateStepperAccessibility();
    }

    /** Focus the first usable stepper button; used by settings keyboard navigation. */
    public boolean focusPrimaryControl() {
        if (!isShown()) return false;
        if (stepper) {
            if (decrement != null && decrement.isShown() && decrement.isEnabled()
                    && decrement.requestFocus()) return true;
            if (increment != null && increment.isShown() && increment.isEnabled()
                    && increment.requestFocus()) return true;
        }
        return isEnabled() && requestFocus();
    }

    public boolean hasStepperFocus() {
        return stepper && (decrement != null && decrement.hasFocus()
                || increment != null && increment.hasFocus());
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (toggle != null) {
            info.setClassName("android.widget.Switch");
            info.setCheckable(true);
            info.setChecked(toggle.isChecked());
        }
    }

    private void updateAccessibility() {
        setContentDescription(TextUtils.isEmpty(value.getText()) ? label.getText()
                : label.getText() + " · " + value.getText());
        updateStepperAccessibility();
    }

    private void updateStepperAccessibility() {
        if (decrement == null || increment == null) return;
        String current = TextUtils.isEmpty(value.getText()) ? "" : value.getText().toString();
        if (!current.isEmpty()) current = " · " + getResources().getString(R.string.font_size_current, current);
        decrement.setContentDescription(getResources().getString(R.string.font_size_decrease) + current);
        increment.setContentDescription(getResources().getString(R.string.font_size_increase) + current);
    }

    private TextView stepperButton(int id, int glyphRes, int descriptionRes) {
        TextView button = new TextView(getContext());
        button.setId(id);
        button.setText(glyphRes);
        button.setTextSize(22);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setTextColor(androidx.appcompat.content.res.AppCompatResources.getColorStateList(
                getContext(), R.color.font_step_text));
        button.setBackgroundResource(R.drawable.bg_font_step);
        button.setMinWidth(dp(40));
        button.setMinHeight(dp(40));
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setFocusable(true);
        button.setClickable(true);
        button.setContentDescription(getResources().getString(descriptionRes));
        return button;
    }

    private TextView text(Context context, int size, int color) {
        TextView view = new TextView(context);
        view.setTextColor(getResources().getColor(color));
        view.setTextSize(size);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
