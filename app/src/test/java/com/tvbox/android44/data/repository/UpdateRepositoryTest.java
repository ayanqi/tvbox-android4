package com.tvbox.android44.data.repository;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Environment;
import android.os.Build;
import android.os.Looper;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.common.Result;
import com.tvbox.android44.data.remote.CancelScope;
import com.tvbox.android44.data.remote.HttpExecutor;
import com.tvbox.android44.data.remote.OtaClient;
import com.tvbox.android44.domain.model.AppUpdate;
import com.tvbox.android44.feature.settings.UpdateDownload;
import com.tvbox.android44.feature.settings.UpdateDownloadService;
import com.tvbox.android44.testutil.AsyncTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {16, 19, 28}, application = TvBoxApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class UpdateRepositoryTest {
    private MockWebServer server;
    private ExecutorService executor;
    private Context context;
    private UpdateRepository repo;
    private final byte[] payload = "verified test APK payload".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Before public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        ShadowEnvironment.setExternalStorageState(Environment.MEDIA_MOUNTED);
        server = new MockWebServer();
        server.start();
        executor = Executors.newSingleThreadExecutor();
        repo = new UpdateRepository(executor, context, new OtaClient(), server.url("/update.json").toString());
    }

    @After public void tearDown() throws Exception {
        executor.shutdownNow();
        TvBoxApp.get().executors().shutdown();
        server.shutdown();
    }

    private AppUpdate update() {
        AppUpdate u = new AppUpdate();
        u.versionCode = com.tvbox.android44.BuildConfig.VERSION_CODE + 1;
        u.apkUrl = server.url("/app.apk").toString();
        u.apkSha256 = HttpExecutor.sha256Hex(payload);
        u.apkSize = payload.length;
        return u;
    }

    @Test public void validManifestAndDownloadProduceInstallerIntent() throws Exception {
        AppUpdate u = update();
        server.enqueue(new MockResponse().setBody("{\"versionCode\":" + u.versionCode + ",\"versionName\":\"0.0.2\",\"apkUrl\":\""
                + u.apkUrl + "\",\"apkSha256\":\"" + u.apkSha256 + "\",\"apkSize\":" + u.apkSize + "}"));
        CountDownLatch checked = new CountDownLatch(1);
        AtomicReference<Result<AppUpdate>> check = new AtomicReference<>();
        repo.check(r -> { check.set(r); checked.countDown(); });
        AsyncTest.await(checked);
        assertTrue(check.get().isSuccess());
        server.enqueue(new MockResponse().setBody(new Buffer().write(payload)));
        CountDownLatch downloaded = new CountDownLatch(1);
        AtomicReference<Result<File>> result = new AtomicReference<>();
        repo.download(check.get().data(), new UpdateRepository.DownloadCallback() {
            public void onProgress(long done, long total) { assertTrue(done <= total); }
            public void onDone(Result<File> r) { result.set(r); downloaded.countDown(); }
        });
        AsyncTest.await(downloaded);
        assertTrue(result.get().isSuccess());
        File apk = result.get().data();
        if (Build.VERSION.SDK_INT < 24) {
            Intent probe = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(Uri.fromFile(apk), "application/vnd.android-package-archive");
            ResolveInfo handler = new ResolveInfo();
            handler.isDefault = true;
            handler.activityInfo = new ActivityInfo();
            handler.activityInfo.name = "Installer";
            handler.activityInfo.packageName = "test.system.installer";
            handler.activityInfo.exported = true;
            handler.activityInfo.applicationInfo = new ApplicationInfo();
            handler.activityInfo.applicationInfo.packageName = handler.activityInfo.packageName;
            handler.activityInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM;
            Shadows.shadowOf(context.getPackageManager()).addResolveInfoForIntent(probe, handler);
        }
        Intent install = repo.buildInstallIntent(apk);
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, install.getAction());
        assertEquals("application/vnd.android-package-archive", install.getType());
        if (Build.VERSION.SDK_INT < 24) {
            assertEquals("file", install.getData().getScheme());
            assertEquals("test.system.installer", install.getComponent().getPackageName());
        } else {
            assertEquals("content", install.getData().getScheme());
            assertTrue((install.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        }
        String[] permissions = context.getPackageManager().getPackageInfo(context.getPackageName(),
                android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions;
        assertTrue(java.util.Arrays.asList(permissions).contains("android.permission.REQUEST_INSTALL_PACKAGES"));
        if (Build.VERSION.SDK_INT < 26) {
            assertTrue(repo.canRequestInstalls());
            assertNull(repo.buildInstallsPermissionIntent());
        } else {
            assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    repo.buildInstallsPermissionIntent().getAction());
        }
    }

    @Test public void fetchesMirrorManifestWhenPrimaryIsUnavailable() throws Exception {
        AppUpdate update = update();
        String primary = server.url("/update.json").toString();
        String mirror = server.url("/mirror/update.json").toString();
        repo = new UpdateRepository(executor, context, new OtaClient(), primary, mirror);
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setBody("{\"versionCode\":" + update.versionCode
                + ",\"versionName\":\"mirror\",\"apkUrl\":\"" + update.apkUrl
                + "\",\"apkFallbackUrl\":\"https://example.test/app-release.apk\""
                + ",\"apkSha256\":\"" + update.apkSha256 + "\"}"));
        CountDownLatch checked = new CountDownLatch(1);
        AtomicReference<Result<AppUpdate>> result = new AtomicReference<>();
        repo.check(value -> { result.set(value); checked.countDown(); });
        AsyncTest.await(checked);
        assertTrue(result.get().isSuccess());
        assertEquals("https://example.test/app-release.apk", result.get().data().apkFallbackUrl);
        assertEquals("/update.json", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        assertEquals("/mirror/update.json", server.takeRequest(5, TimeUnit.SECONDS).getPath());
    }

    @Test public void verifiesMirrorApkWhenPrimaryDoesNotMatch() throws Exception {
        AppUpdate update = update();
        update.apkFallbackUrl = server.url("/mirror/app.apk").toString();
        server.enqueue(new MockResponse().setBody("unexpected data"));
        server.enqueue(new MockResponse().setBody(new Buffer().write(payload)));
        File downloaded = new OtaClient().downloadVerified(update, context.getCacheDir(), null, new CancelScope());
        FileInputStream stream = new FileInputStream(downloaded);
        try {
            byte[] actual = new byte[payload.length];
            new DataInputStream(stream).readFully(actual);
            assertArrayEquals(payload, actual);
            assertEquals(-1, stream.read());
        } finally {
            stream.close();
        }
        assertEquals("/app.apk", server.takeRequest(5, TimeUnit.SECONDS).getPath());
        assertEquals("/mirror/app.apk", server.takeRequest(5, TimeUnit.SECONDS).getPath());
    }

    @Test public void saveApkToDownloadsCopiesVerifiedPackageWithoutRemovingSource() throws Exception {
        File source = File.createTempFile("tvbox-save-test-", ".apk", context.getCacheDir());
        FileOutputStream output = new FileOutputStream(source);
        output.write(payload);
        output.close();
        File saved = null;
        try {
            String savedPath = repo.saveApkToDownloads(source);
            assertTrue(savedPath.startsWith(Environment.DIRECTORY_DOWNLOADS + "/TVBox/"));
            String savedName = savedPath.substring(savedPath.lastIndexOf('/') + 1);
            File directory = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "TVBox");
            saved = new File(directory, savedName);
            assertTrue(saved.isFile());
            assertArrayEquals(payload, readAll(saved));
            assertArrayEquals(payload, readAll(source));
        } finally {
            if (saved != null && saved.exists()) saved.delete();
            if (source.exists()) source.delete();
        }
    }

    private byte[] readAll(File file) throws IOException {
        FileInputStream input = new FileInputStream(file);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    @Test public void hashAndSizeFailureLeaveNoPartialPackage() throws Exception {
        for (boolean hashFailure : new boolean[]{true, false}) {
            File dir = new File(context.getCacheDir(), "failed-" + hashFailure);
            AppUpdate u = update();
            if (hashFailure) u.apkSha256 = new String(new char[64]).replace('\0', '0');
            else u.apkSize++;
            server.enqueue(new MockResponse().setBody(new Buffer().write(payload)));
            try {
                new OtaClient().downloadVerified(u, dir, null, new CancelScope());
                fail("unverified APK must not become installable");
            } catch (OtaClient.VerificationException expected) { }
            assertEquals(0, dir.listFiles().length);
        }
    }

    @Test public void httpFailureAndCancellationCleanPartialDownload() throws Exception {
        File dir = new File(context.getCacheDir(), "http-failed");
        server.enqueue(new MockResponse().setResponseCode(500));
        try { new OtaClient().downloadVerified(update(), dir, null, new CancelScope()); fail(); }
        catch (IOException expected) { }
        assertEquals(0, dir.listFiles().length);
        CancelScope scope = new CancelScope();
        scope.cancel();
        try { new OtaClient().downloadVerified(update(), dir, null, scope); fail(); }
        catch (InterruptedIOException expected) { }
        assertEquals(0, dir.listFiles().length);
    }

    @Test public void cancelAfterWorkerFinishesSuppressesQueuedCallbacks() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"versionCode\":" + update().versionCode + ",\"versionName\":\"0.0.2\",\"apkUrl\":\""
                + update().apkUrl + "\",\"apkSha256\":\"" + update().apkSha256 + "\"}"));
        AtomicReference<Result<AppUpdate>> result = new AtomicReference<>();
        UpdateRepository.CheckHandle handle = repo.check(result::set);
        executor.submit(() -> {}).get(8, TimeUnit.SECONDS);
        handle.cancel();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNull(result.get());
    }

    @Test public void cancelWhileStreamingRemovesPartialPackage() throws Exception {
        server.enqueue(new MockResponse().setBody(new Buffer().write(payload))
                .throttleBody(1, 100, TimeUnit.MILLISECONDS));
        File dir = new File(context.getCacheDir(), "stream-cancelled");
        CancelScope scope = new CancelScope();
        try {
            new OtaClient().downloadVerified(update(), dir, (done, total) -> {
                if (done > 0) scope.cancel();
            }, scope);
            fail("cancelled download must not become installable");
        } catch (IOException expected) { }
        assertTrue(scope.isCancelled());
        assertEquals(0, dir.listFiles().length);
    }

    @Test public void foregroundTransferOutlivesTheSettingsListenerAndIgnoresCancelledResults() throws Exception {
        TvBoxApp application = (TvBoxApp) context;
        UpdateDownload download = application.updateDownload();
        server.enqueue(new MockResponse().setBody(new Buffer().write(payload))
                .throttleBody(1, 100, TimeUnit.MILLISECONDS));
        download.start(update());
        Intent intent = Shadows.shadowOf(application).getNextStartedService();
        assertEquals(UpdateDownloadService.class.getName(), intent.getComponent().getClassName());
        UpdateDownloadService service = Robolectric.setupService(UpdateDownloadService.class);
        try {
            service.onStartCommand(intent, 0, 1);
            assertNotNull(Shadows.shadowOf(service).getLastForegroundNotification());
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
            download.cancel();
            assertFalse(download.isActive());
            assertNull(download.apk());

            server.enqueue(new MockResponse().setBody(new Buffer().write(payload))
                    .throttleBody(10, 150, TimeUnit.MILLISECONDS));
            Runnable settingsListener = () -> fail("closed settings received a download event");
            download.addListener(settingsListener);
            download.removeListener(settingsListener);
            download.start(update());
            Intent retry = Shadows.shadowOf(application).getNextStartedService();
            service.onStartCommand(retry, 0, 2);
            CountDownLatch ready = new CountDownLatch(1);
            Runnable reopened = () -> {
                if (!download.isActive()) ready.countDown();
            };
            download.addListener(reopened);
            AsyncTest.await(ready);
            download.removeListener(reopened);
            assertNull(download.message());
            assertArrayEquals(payload, readAll(download.apk()));
        } finally {
            service.onDestroy();
        }
    }
}
