package com.tvbox.android44.data.repository;

import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import androidx.appcompat.app.AlertDialog;
import com.tvbox.android44.BuildConfig;
import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.data.local.SettingsRepository;
import com.tvbox.android44.data.remote.HttpExecutor;
import com.tvbox.android44.data.remote.OtaClient;
import com.tvbox.android44.domain.model.ApiLine;
import com.tvbox.android44.domain.model.AppUpdate;
import com.tvbox.android44.feature.main.MainActivity;
import com.tvbox.android44.feature.settings.UpdateDownload;
import com.tvbox.android44.feature.settings.UpdateDownloadService;
import com.tvbox.android44.testutil.*;
import okhttp3.mockwebserver.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19}, application = StartupUpdateFlowTest.LocalApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class StartupUpdateFlowTest {
    static class CountingUpdates extends UpdateRepository {
        int checks;
        final CountDownLatch done = new CountDownLatch(1);
        final CountDownLatch saved = new CountDownLatch(1);
        File savedFile;
        boolean useMissingInstallerFixture;
        CountingUpdates(LocalApplication app, String url) { super(app.executors().network(), app, new OtaClient(), url); }
        @Override public CheckHandle check(CheckCallback callback) {
            checks++;
            return super.check(result -> { callback.onResult(result); done.countDown(); });
        }
        @Override public String saveApkToDownloads(File apk) {
            savedFile = apk;
            saved.countDown();
            return "Download/TVBox/test.apk";
        }
        @Override public Intent buildInstallIntent(File apk) {
            if (!useMissingInstallerFixture) return super.buildInstallIntent(apk);
            // Exercise intent dispatch failure without caching FileProvider's test-only root
            // across Robolectric applications that use different temporary directories.
            return new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(android.net.Uri.parse("content://fixture.fileprovider/ota/update.apk"),
                            "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
    }
    public static class LocalApplication extends TvBoxApp {
        TestSettings localSettings;
        MovieRepository localMovies;
        CountingUpdates localUpdates;
        void configure(String source, String manifest) {
            localSettings = new TestSettings(new ApiLine("local", "测试源", source, false));
            localSettings.setCheckUpdateOnStart(true);
            localSettings.markHomeSourcePromptHandled();
            localMovies = new MovieRepository(executors().network(), executors().sourceRequests());
            localUpdates = new CountingUpdates(this, manifest);
        }
        @Override public SettingsRepository settings() { return localSettings == null ? super.settings() : localSettings; }
        @Override public MovieRepository movies() { return localMovies == null ? super.movies() : localMovies; }
        @Override public UpdateRepository updates() { return localUpdates == null ? super.updates() : localUpdates; }
    }
    private MockWebServer server;
    private LocalApplication app;
    private final List<ActivityController<MainActivity>> screens = new ArrayList<>();
    private boolean error, stalled;
    private static final String APK_FIXTURE = "checked download payload";
    private final CountDownLatch received = new CountDownLatch(1);
    @Before public void setUp() throws Exception {
        server = new MockWebServer(); server.start(); app = (LocalApplication) RuntimeEnvironment.getApplication();
        app.configure(server.url("/api/").toString(), server.url("/update.json").toString());
        server.setDispatcher(new Dispatcher() {
            @Override public MockResponse dispatch(RecordedRequest request) {
                if (request.getPath().startsWith("/update.json")) {
                    received.countDown();
                    if (stalled) return new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE);
                    if (error) return new MockResponse().setResponseCode(500);
                    return new MockResponse().setBody("{\"versionCode\":" + (BuildConfig.VERSION_CODE + 1)
                            + ",\"versionName\":\"fixture-version\",\"apkUrl\":\"" + server.url("/app.apk")
                            + "\",\"apkSha256\":\"" + String.join("", Collections.nCopies(64, "0")) + "\",\"changelog\":[\"fixture update\"]}");
                }
                if ("/app.apk".equals(request.getPath())) return new MockResponse().setBody(APK_FIXTURE);
                return new MockResponse().setBody("{\"list\":[]}");
            }
        });
    }
    @After public void tearDown() throws Exception {
        for (ActivityController<MainActivity> screen : screens) screen.pause().stop().destroy();
        app.executors().shutdown(); server.shutdown();
    }
    private ActivityController<MainActivity> launch(Bundle saved) {
        ActivityController<MainActivity> screen = Robolectric.buildActivity(MainActivity.class).create(saved).start().resume().visible();
        screens.add(screen); return screen;
    }
    @Test public void enabledStartupPromptsAndForwardsUpdateWithoutRequestingInstallation() throws Exception {
        ActivityController<MainActivity> screen = launch(null); AsyncTest.await(app.localUpdates.done);
        androidx.appcompat.app.AlertDialog prompt = ReflectionHelpers.getField(screen.get(), "startupPrompt");
        assertNotNull(prompt); assertEquals(1, app.localUpdates.checks);
        assertNull(Shadows.shadowOf(screen.get()).getNextStartedActivity());
        prompt.findViewById(R.id.dialog_ok).performClick();
        assertEquals(MainActivity.Tab.SETTINGS, ReflectionHelpers.getField(screen.get(), "current"));
        assertEquals(1, app.localUpdates.checks); assertNull(Shadows.shadowOf(screen.get()).getNextStartedActivity());
    }
    @Test public void recreationDoesNotRepeatCheckOrPrompt() throws Exception {
        ActivityController<MainActivity> first = launch(null); AsyncTest.await(app.localUpdates.done);
        Bundle saved = new Bundle(); first.saveInstanceState(saved).pause().stop().destroy(); screens.remove(first);
        ActivityController<MainActivity> second = launch(saved); Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, app.localUpdates.checks); assertNull(ReflectionHelpers.getField(second.get(), "startupPrompt"));
    }
    @Test public void disabledSwitchAndEmptyUrlSkipRepositoryRequest() {
        app.settings().setCheckUpdateOnStart(false); launch(null); assertEquals(0, app.localUpdates.checks);
    }
    @Test public void emptyUrlSkipsRepositoryRequest() {
        app.configure(server.url("/api/").toString(), ""); launch(null); assertEquals(0, app.localUpdates.checks);
    }
    @Test public void networkFailureIsSilentAndHomeRemainsUsable() throws Exception {
        error = true; ActivityController<MainActivity> screen = launch(null); AsyncTest.await(app.localUpdates.done);
        assertNull(ReflectionHelpers.getField(screen.get(), "startupPrompt")); assertEquals(0, ShadowToast.shownToastCount());
        assertEquals(MainActivity.Tab.HOME, ReflectionHelpers.getField(screen.get(), "current"));
    }
    @Test public void leavingActivityCancelsInFlightCheckAndLateCallbacks() throws Exception {
        stalled = true; ActivityController<MainActivity> screen = launch(null); assertTrue(received.await(2, TimeUnit.SECONDS));
        screen.pause().stop(); Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNull(ReflectionHelpers.getField(screen.get(), "startupPrompt")); assertEquals(1, app.localUpdates.done.getCount());
        assertTrue(app.startupUpdates().begin(true, "fixture", android.os.SystemClock.elapsedRealtime()) > 0);
    }

    private ActivityController<MainActivity> launchForDownload() {
        app.settings().setCheckUpdateOnStart(false);
        return launch(null).windowFocusChanged(true);
    }

    private void completeDownload(boolean valid) throws Exception {
        UpdateDownload download = app.updateDownload();
        AppUpdate update = new AppUpdate();
        update.versionCode = BuildConfig.VERSION_CODE + 1;
        update.apkUrl = server.url("/app.apk").toString();
        byte[] bytes = APK_FIXTURE.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        update.apkSize = bytes.length;
        update.apkSha256 = HttpExecutor.sha256Hex(valid ? bytes : new byte[0]);
        download.start(update);
        assertTrue(download.isActive());
        assertFalse(download.hasPendingInstallPrompt());
        Intent start = Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(start);
        CountDownLatch finished = new CountDownLatch(1);
        Runnable listener = () -> { if (!download.isActive()) finished.countDown(); };
        download.addListener(listener);
        UpdateDownloadService service = Robolectric.setupService(UpdateDownloadService.class);
        try {
            service.onStartCommand(start, 0, 1);
            AsyncTest.await(finished);
        } finally {
            download.removeListener(listener);
            service.onDestroy();
        }
    }

    private AlertDialog readyPrompt(MainActivity activity) {
        return ReflectionHelpers.getField(activity, "downloadedUpdatePrompt");
    }

    @Test public void verifiedDownloadPromptsOnceAndCanBeReopenedManually() throws Exception {
        ActivityController<MainActivity> screen = launchForDownload();
        completeDownload(true);
        AlertDialog prompt = readyPrompt(screen.get());
        assertNotNull(prompt);
        assertTrue(prompt.isShowing());
        assertEquals(screen.get().getString(R.string.install_update),
                prompt.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertEquals(screen.get().getString(R.string.save_apk),
                prompt.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        assertNull(Shadows.shadowOf(screen.get()).getNextStartedActivity());
        prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        screen.windowFocusChanged(true);
        assertNull(readyPrompt(screen.get()));
        assertFalse(app.updateDownload().hasPendingInstallPrompt());
        screen.get().selectTab(MainActivity.Tab.SETTINGS, false);
        screen.get().getSupportFragmentManager().executePendingTransactions();
        screen.get().findViewById(R.id.settings_update_action).performClick();
        assertNotNull(readyPrompt(screen.get()));
    }

    @Test public void backgroundDownloadPromptsOnlyAfterReturningToTheApp() throws Exception {
        ActivityController<MainActivity> screen = launchForDownload();
        screen.windowFocusChanged(false).pause().stop();
        completeDownload(true);
        assertNull(readyPrompt(screen.get()));
        assertTrue(app.updateDownload().hasPendingInstallPrompt());
        screen.restart().start().resume().visible().windowFocusChanged(true);
        assertNotNull(readyPrompt(screen.get()));
        assertFalse(app.updateDownload().hasPendingInstallPrompt());
    }

    @Test public void checksumFailureDoesNotOfferInstallation() throws Exception {
        ActivityController<MainActivity> screen = launchForDownload();
        completeDownload(false);
        assertNull(readyPrompt(screen.get()));
        assertNull(app.updateDownload().apk());
        assertFalse(app.updateDownload().hasPendingInstallPrompt());
    }

    @Test @Config(sdk = 28) public void missingInstallerOffersToSaveTheVerifiedApk() throws Exception {
        ActivityController<MainActivity> screen = launchForDownload();
        app.localUpdates.useMissingInstallerFixture = true;
        Shadows.shadowOf(app.getPackageManager()).setCanRequestPackageInstalls(true);
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
        Shadows.shadowOf(app).checkActivities(true);
        completeDownload(true);
        AlertDialog prompt = readyPrompt(screen.get());
        assertNotNull(prompt);
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        AlertDialog fallback = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotSame(prompt, fallback);
        assertTrue(fallback.isShowing());
        assertEquals(screen.get().getString(R.string.save_apk),
                fallback.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        fallback.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        AsyncTest.await(app.localUpdates.saved);
        assertEquals(app.updateDownload().apk(), app.localUpdates.savedFile);
    }
}
