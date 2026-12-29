package com.tvbox.android44.feature;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.BaseActivity;
import com.tvbox.android44.feature.cache.VodCacheActivity;
import com.tvbox.android44.feature.detail.DetailActivity;
import com.tvbox.android44.feature.live.LiveTvActivity;
import com.tvbox.android44.feature.main.MainActivity;
import com.tvbox.android44.feature.platformlive.PlatformLiveActivity;
import com.tvbox.android44.feature.player.PlayerActivity;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19, 28}, application = TvBoxApp.class)
public class FontScalePagesTest {

    public static class HostActivity extends BaseActivity {
    }

    private final List<ActivityController<HostActivity>> hosts = new ArrayList<>();

    @After
    public void tearDown() {
        for (ActivityController<HostActivity> host : hosts) {
            host.pause().stop().destroy();
        }
        hosts.clear();
    }

    @Test
    public void playbackAndLivePagesShareTheFontScaledBaseActivity() {
        assertTrue(BaseActivity.class.isAssignableFrom(PlayerActivity.class));
        assertTrue(BaseActivity.class.isAssignableFrom(LiveTvActivity.class));
        assertTrue(BaseActivity.class.isAssignableFrom(PlatformLiveActivity.class));
        assertTrue(BaseActivity.class.isAssignableFrom(DetailActivity.class));
        assertTrue(BaseActivity.class.isAssignableFrom(VodCacheActivity.class));
        assertTrue(BaseActivity.class.isAssignableFrom(MainActivity.class));
    }

    @Test
    public void everyTextInTargetLayoutsFollowsGlobalFontSize() {
        HostActivity normal = host(16);
        HostActivity scaled = host(32);
        int[] layouts = {
                R.layout.activity_player, R.layout.activity_live_tv,
                R.layout.activity_platform_live, R.layout.fragment_search_tv,
                R.layout.fragment_search, R.layout.fragment_history,
                R.layout.item_channel, R.layout.item_room, R.layout.item_history,
                R.layout.item_poster, R.layout.item_tv_search_key,
                R.layout.item_title_suggestion, R.layout.section_detail_header,
                R.layout.item_episode
        };
        for (int layout : layouts) {
            View before = LayoutInflater.from(normal).inflate(layout, null, false);
            View after = LayoutInflater.from(scaled).inflate(layout, null, false);
            List<TextView> beforeTexts = textViews(before);
            List<TextView> afterTexts = textViews(after);
            assertEquals("text view count for layout " + layout,
                    beforeTexts.size(), afterTexts.size());
            for (int i = 0; i < beforeTexts.size(); i++) {
                float base = beforeTexts.get(i).getTextSize();
                if (base <= 0f) continue;
                assertEquals("layout " + layout + " text #" + i,
                        base * 2f, afterTexts.get(i).getTextSize(), 0.75f);
            }
        }
    }

    @Test
    public void largeFontControlsKeepAdaptiveLayoutAndRemainReachable() {
        HostActivity scaled = host(32);

        View platform = LayoutInflater.from(scaled)
                .inflate(R.layout.activity_platform_live, null, false);
        View platformControls = platform.findViewById(R.id.platform_controls);
        assertTrue(platformControls instanceof HorizontalScrollView);
        assertTrue(((ViewGroup) platformControls).getChildCount() > 0);

        View search = LayoutInflater.from(scaled)
                .inflate(R.layout.fragment_search_tv, null, false);
        View searchPhone = search.findViewById(R.id.search_phone);
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, searchPhone.getLayoutParams().height);
        int minimum = Math.round(50f * scaled.getResources().getDisplayMetrics().density);
        assertTrue(searchPhone.getMinimumHeight() >= minimum);

        View live = LayoutInflater.from(scaled)
                .inflate(R.layout.activity_live_tv, null, false);
        assertEquals(3, ((TextView) live.findViewById(R.id.live_hint)).getMaxLines());

        View header = LayoutInflater.from(scaled)
                .inflate(R.layout.layout_live_header, null, false);
        View source = header.findViewById(R.id.live_browse_source);
        assertEquals(0, source.getLayoutParams().width);
        assertEquals(1f, ((android.widget.LinearLayout.LayoutParams)
                source.getLayoutParams()).weight, 0.001f);
    }

    private HostActivity host(int fontSizeSp) {
        TvBoxApp.get().settings().setFontSizeSp(fontSizeSp);
        ActivityController<HostActivity> controller = Robolectric.buildActivity(HostActivity.class)
                .create().start().resume().visible();
        hosts.add(controller);
        HostActivity activity = controller.get();
        assertEquals(fontSizeSp / 16f,
                activity.getResources().getConfiguration().fontScale, 0.001f);
        return activity;
    }

    private static List<TextView> textViews(View root) {
        List<TextView> result = new ArrayList<>();
        collect(root, result);
        return result;
    }

    private static void collect(View view, List<TextView> result) {
        if (view instanceof TextView) result.add((TextView) view);
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            collect(group.getChildAt(i), result);
        }
    }
}
