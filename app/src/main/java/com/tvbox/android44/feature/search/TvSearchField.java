package com.tvbox.android44.feature.search;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.util.AttributeSet;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import androidx.appcompat.widget.AppCompatEditText;
import com.tvbox.android44.R;

/** An editable query with a visible caret even while the remote is on the in-app keyboard. */
public final class TvSearchField extends AppCompatEditText {
    private final Paint remoteCaret = new Paint();
    private boolean remoteOnly;

    public TvSearchField(Context context, AttributeSet attrs) {
        super(context, attrs);
        remoteCaret.setColor(getResources().getColor(R.color.accent));
        remoteCaret.setStrokeWidth(Math.max(1, getResources().getDisplayMetrics().density * 2));
    }

    void setRemoteOnly(boolean remoteOnly) {
        this.remoteOnly = remoteOnly;
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        // A wide touchscreen can still use its IME, for example to type a Chinese title.
        return remoteOnly ? null : super.onCreateInputConnection(outAttrs);
    }

    void updateRemoteCaret() {
        int offset = getSelectionEnd();
        Layout layout = getLayout();
        if (offset >= 0 && layout != null && offset <= layout.getText().length()) bringPointIntoView(offset);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        Layout layout = getLayout();
        int offset = getSelectionEnd();
        if (isFocused() || layout == null || length() == 0 || offset < 0 || offset != getSelectionStart()) return;
        float x = getTotalPaddingLeft() + layout.getPrimaryHorizontal(offset);
        int line = layout.getLineForOffset(offset);
        int top = getTotalPaddingTop();
        canvas.save();
        canvas.clipRect(getScrollX() + getTotalPaddingLeft(), top, getScrollX() + getWidth()
                - getTotalPaddingRight(), getHeight() - getTotalPaddingBottom());
        canvas.drawLine(x, top + layout.getLineTop(line), x, top + layout.getLineBottom(line), remoteCaret);
        canvas.restore();
    }
}
