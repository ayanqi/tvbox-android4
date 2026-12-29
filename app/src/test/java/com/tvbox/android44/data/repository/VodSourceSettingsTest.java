package com.tvbox.android44.data.repository;

import android.content.Context;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.domain.model.ApiLine;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 28}, application = android.app.Application.class)
public class VodSourceSettingsTest {
    @Test public void disablingDefaultsUsesAndPersistsOnlyEnabledCustomSources() {
        Context app = RuntimeEnvironment.getApplication();
        SettingsRepository settings = new SettingsRepository(app);
        assertTrue(settings.useDefaultApis());
        assertNotNull(settings.currentApi());
        assertTrue(settings.currentApi().builtIn);
        String defaultId = settings.currentApi().id;
        ApiLine first = settings.addCustomApi("First", "https://first.example/api");
        ApiLine second = settings.addCustomApi("Second", "https://second.example/api");

        settings.setUseDefaultApis(false);
        assertEquals(2, settings.allApis().size());
        assertEquals(first.id, settings.currentApi().id);
        settings.setCurrentApi(defaultId);
        assertEquals(first.id, settings.currentApi().id);
        assertNull(settings.findEnabledApi(defaultId));
        settings = new SettingsRepository(app);
        assertFalse(settings.useDefaultApis());
        assertTrue(settings.isPreferredApi(first.id));

        settings.removeCustomApi(first.id);
        assertEquals(second.id, settings.currentApi().id);
        assertTrue(settings.isPreferredApi(second.id));
        settings.removeCustomApi(second.id);
        assertFalse(settings.useDefaultApis());
        assertTrue(settings.allApis().isEmpty());
        assertNull(settings.currentApi());

        ApiLine added = settings.addCustomApi("Added", "https://added.example/api");
        assertEquals(added.id, settings.currentApi().id);
        settings.setUseDefaultApis(true);
        assertNotNull(settings.findEnabledApi(defaultId));
        assertEquals(added.id, settings.currentApi().id);
        settings.removeCustomApi(added.id);
        assertTrue(settings.currentApi().builtIn);
    }

    @Test public void togglingDefaultsDoesNotReplaceAnAlreadySelectedCustomSource() {
        SettingsRepository settings = new SettingsRepository(RuntimeEnvironment.getApplication());
        settings.addCustomApi("First", "https://first.example/api");
        ApiLine selected = settings.addCustomApi("Selected", "https://selected.example/api");
        settings.setCurrentApi(selected.id);
        settings.setUseDefaultApis(false);
        assertEquals(selected.id, settings.currentApi().id);
        settings.setUseDefaultApis(true);
        assertEquals(selected.id, settings.currentApi().id);
        assertEquals(2, settings.customApis().size());
    }

    @Test public void addingASourcePreservesTheExistingSelectionUntilExplicitlyChanged() {
        SettingsRepository settings = new SettingsRepository(RuntimeEnvironment.getApplication());
        String original = settings.currentApi().id;
        ApiLine first = settings.addCustomApi("First", "https://first.example/api");
        assertEquals(original, settings.currentApi().id);
        settings.setCurrentApi(first.id);
        settings.setUseDefaultApis(false);
        ApiLine second = settings.addCustomApi("Second", "https://second.example/api");
        assertEquals(first.id, settings.currentApi().id);
        settings.setCurrentApi(second.id);
        assertEquals(second.id, settings.currentApi().id);
    }

    @Test public void episodeSkipsShareByTitleAndYearAndKeepFallbacksSeparate() {
        SettingsRepository settings = new SettingsRepository(RuntimeEnvironment.getApplication());
        settings.setDefaultIntroSeconds(15);
        settings.setDefaultOutroSeconds(40);
        settings.setIntroSeconds("a", "1", 23);
        assertEquals(23, settings.playbackSkipSeconds(false, "a", "1", "Movie", "2024"));
        settings.migrateIntroSkip("a", "1", "Movie", "2024-01-01");
        assertEquals(23, settings.playbackSkipSeconds(false, "b", "2", "ＭＯＶＩＥ", "2024"));
        settings.setPlaybackSkipSeconds(false, "a", "1", "Movie", "2024", 0);
        settings.setPlaybackSkipSeconds(true, "a", "1", "Movie", "2024", 65);
        assertEquals(0, settings.playbackSkipSeconds(false, "b", "2", " movie ", "2024"));
        assertEquals(65, settings.playbackSkipSeconds(true, "b", "2", "Movie", "2024"));
        assertEquals(40, settings.playbackSkipSeconds(true, "b", "2", "Movie", "2025"));
        settings.setPlaybackSkipSeconds(true, "c", "3", "Movie", "", 100);
        assertEquals(100, settings.playbackSkipSeconds(true, "c", "3", "Movie", null));
        assertEquals(40, settings.playbackSkipSeconds(true, "b", "2", "Movie", null));
        settings.setPlaybackSkipSeconds(false, "b", "2", "Movie", "2024", -1);
        settings.setDefaultIntroSeconds(35);
        settings.migrateIntroSkip("a", "1", "Movie", "2024");
        assertEquals(35, settings.playbackSkipSeconds(false, "a", "1", "Movie", "2024"));
    }
}
