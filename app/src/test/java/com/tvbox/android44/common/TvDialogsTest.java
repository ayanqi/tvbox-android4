package com.tvbox.android44.common;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;

import androidx.appcompat.app.AlertDialog;

import com.tvbox.android44.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, qualifiers = "w560dp-h250dp-land")
public class TvDialogsTest {
    @Test public void longUpdateNotesScrollAboveTheActionButtons() {
        ActivityController<Activity> screen = Robolectric.buildActivity(Activity.class).setup();
        StringBuilder notes = new StringBuilder();
        for (int i = 0; i < 60; i++) notes.append("Changes in this version\n");
        AlertDialog dialog = TvDialogs.confirm(screen.get(), "Update", notes.toString(), () -> {});
        try {
            View decor = dialog.getWindow().getDecorView();
            decor.measure(View.MeasureSpec.makeMeasureSpec(460, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(230, View.MeasureSpec.EXACTLY));
            decor.layout(0, 0, 460, 230);

            ScrollView message = dialog.findViewById(R.id.dialog_message_scroll);
            View cancel = dialog.findViewById(R.id.dialog_cancel);
            View confirm = dialog.findViewById(R.id.dialog_ok);
            assertTrue(message.getHeight() > 0);
            assertTrue(message.canScrollVertically(1));
            assertTrue(cancel.hasFocus());
            assertSame(message, cancel.focusSearch(View.FOCUS_UP));
            assertSame(confirm, cancel.focusSearch(View.FOCUS_RIGHT));
            assertTrue(confirm.getHeight() > 0);
            Rect bounds = new Rect(0, 0, confirm.getWidth(), confirm.getHeight());
            ((ViewGroup) decor).offsetDescendantRectToMyCoords(confirm, bounds);
            assertTrue(bounds.top >= 0 && bounds.bottom <= decor.getHeight());
            message.scrollBy(0, 70);
            assertTrue(message.getScrollY() > 0);
        } finally {
            dialog.dismiss();
            screen.pause().stop().destroy();
        }
    }
}
