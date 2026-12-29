package com.tvbox.android44.data.local;

import android.content.Context;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19, 23, 28}, application = android.app.Application.class)
public class FontScaleSettingsTest {
    private Context context;

    @Before public void clearSettings() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().apply();
    }

    @Test public void defaultsToSixteenSpAndPersistsOneSpSteps() {
        SettingsRepository settings = new SettingsRepository(context);
        assertEquals(16, settings.fontSizeSp());
        assertEquals(1.00f, settings.fontScaleValue(), 0.001f);

        assertEquals(17, settings.adjustFontSize(SettingsRepository.FONT_SIZE_STEP_SP));
        assertEquals(16, settings.adjustFontSize(-SettingsRepository.FONT_SIZE_STEP_SP));
        assertEquals(15, settings.adjustFontSize(-SettingsRepository.FONT_SIZE_STEP_SP));
        SettingsRepository reloaded = new SettingsRepository(context);
        assertEquals(15, reloaded.fontSizeSp());
        assertEquals(0.9375f, reloaded.fontScaleValue(), 0.001f);
    }

    @Test public void adjustmentsClampAtConfiguredBounds() {
        SettingsRepository settings = new SettingsRepository(context);
        assertEquals(SettingsRepository.FONT_SIZE_MAX_SP, settings.adjustFontSize(100));
        assertEquals(SettingsRepository.FONT_SIZE_MAX_SP, settings.adjustFontSize(1));
        assertEquals(SettingsRepository.FONT_SIZE_MIN_SP, settings.adjustFontSize(-100));
        assertEquals(SettingsRepository.FONT_SIZE_MIN_SP, settings.adjustFontSize(-1));
    }

    @Test public void legacyModesKeepTheirExistingScaleAndSetFontSizeDisplay() {
        SettingsRepository settings = new SettingsRepository(context);
        settings.setFontScale(SettingsRepository.FONT_LARGE);
        assertEquals(SettingsRepository.FONT_LARGE, settings.fontScale());
        assertEquals(19, settings.fontSizeSp());
        assertEquals(1.18f, settings.fontScaleValue(), 0.001f);

        settings.setFontScale(SettingsRepository.FONT_XLARGE);
        assertEquals(22, settings.fontSizeSp());
        assertEquals(1.36f, settings.fontScaleValue(), 0.001f);

        settings.setFontScale("1.25");
        assertEquals(20, settings.fontSizeSp());
        assertEquals("20", settings.fontScale());
        settings.setFontScale("150");
        assertEquals(24, settings.fontSizeSp());
    }

    @Test public void previousPercentagePreferenceMigratesToNearestWholeSp() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putInt("font_scale_percent", 125)
                .apply();
        SettingsRepository settings = new SettingsRepository(context);
        assertEquals(20, settings.fontSizeSp());
        assertEquals(1.25f, settings.fontScaleValue(), 0.001f);
        assertEquals(21, settings.adjustFontSize(1));
        assertEquals(1.3125f, settings.fontScaleValue(), 0.001f);
    }
}
