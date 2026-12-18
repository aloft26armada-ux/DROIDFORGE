package com.termux.app.apkbuilder;

import android.content.Context;

import androidx.annotation.NonNull;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Mandatory 10 Acceptance Tests for the Hybrid Android APK Builder:
 * TEST 1: First Android Build (detect -> download -> verify -> cache -> compile -> verify APK)
 * TEST 2: Second Project With Identical Requirements (100% cache reuse, 0 downloads)
 * TEST 3: Project With Partially Different Requirements (reuse shared, download only missing, preserve older)
 * TEST 4: Build Worker Restart (cached resources survive across fresh manager/worker instances)
 * TEST 5: Simultaneous Builds (concurrent download coordination prevents duplicate downloads)
 * TEST 6: Corrupted Download (invalid SHA-256 rejected, quarantined, retried, compilation blocked until verified)
 * TEST 7: Network Failure (interrupted download preserves completed valid resources & reports failure)
 * TEST 8: Offline Build (100% cached build runs with --offline flag and succeeds with zero network access)
 * TEST 9: Cache Cleanup (pinned and active resources remain intact during LRU cleanup)
 * TEST 10: Real APK Export & State Machine Gate (artifact verified + illegal pre-READY compile blocked)
 */
@RunWith(RobolectricTestRunner.class)
public class HybridApkBuilderAcceptanceTest {

    private Context mCtx;
    private File mTempRoot;
    private File mCacheRoot;
    private File mProjectsRoot;
    private File mKeysRoot;
    private File mArtifactsRoot;
    private ApkBuilderDatabaseHelper mDb;
    private GlobalResourceCacheManager mCache;
    private ProjectManagerAndScaffolder mProjects;
    private ApkSigningAndAnalyzerManager mSigning;

    @Before
    public void setUp() throws Exception {
        mCtx = RuntimeEnvironment.getApplication();
        mTempRoot = Files.createTempDirectory("hybrid_apk_builder_test_").toFile();
        mCacheRoot = new File(mTempRoot, "build-cache");
        mProjectsRoot = new File(mTempRoot, "projects");
        mKeysRoot = new File(mTempRoot, "keys");
        mArtifactsRoot = new File(mTempRoot, "artifacts");
        mDb = new ApkBuilderDatabaseHelper(mCtx, new File(mTempRoot, "test.db").getAbsolutePath());
        mCache = new GlobalResourceCacheManager(mDb, mCacheRoot);
        mProjects = new ProjectManagerAndScaffolder(mDb, mProjectsRoot);
        mSigning = new ApkSigningAndAnalyzerManager(mCtx, mDb, mKeysRoot, mArtifactsRoot);
    }

    @After
    public void tearDown() {
        if (mDb != null) mDb.close();
        if (mTempRoot != null) GlobalResourceCacheManager.deleteRecursively(mTempRoot);
    }

    private File createValidSyntheticApk(File dir, String name) throws IOException {
        if (!dir.exists()) dir.mkdirs();
        File apk = new File(dir, name);
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(apk))) {
            zos.putNextEntry(new ZipEntry("AndroidManifest.xml"));
            zos.write("<manifest package='com.test.app'/>".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("classes.dex"));
            zos.write(new byte[]{0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x39, 0x00});
            zos.closeEntry();
        }
        return apk;
    }

    private ResourceDownloaderAndProvisioner.TransportProvider createRecordingTransport(AtomicInteger downloadCounter, long delayMs) {
        return (buildJobId, req, cacheTarget, cancelFlag) -> {
            downloadCounter.incrementAndGet();
            if (delayMs > 0) Thread.sleep(delayMs);
            if (!cacheTarget.exists()) cacheTarget.mkdirs();
            File f = new File(cacheTarget, req.optString("resource_type") + "-" + req.optString("required_version") + ".bin");
            ProjectManagerAndScaffolder.writeText(f, "verified-payload:" + req.optString("resource_type") + ":" + req.optString("required_version"));
            String sha = GlobalResourceCacheManager.computeFileSha256(f);
            return new ResourceDownloaderAndProvisioner.DownloadOutcome(f, sha, f.length(), req.optString("source_url", "https://dl.google.com/test"));
        };
    }

    private ApkBuildOrchestrator.GradleCompilerBackend createMockGradleBackend(AtomicBoolean sawOfflineFlag, AtomicInteger compileCount) {
        return (buildJobId, projectDir, buildType, outputFormat, manifest, buildEnv, useOfflineFlag, cancelFlag, logSink) -> {
            if (sawOfflineFlag != null) sawOfflineFlag.set(useOfflineFlag);
            if (compileCount != null) compileCount.incrementAndGet();
            File outDir = new File(projectDir, "app/build/outputs/apk/debug");
            return createValidSyntheticApk(outDir, "app-" + buildType + "." + outputFormat);
        };
    }

    @Test
    public void test1_firstBuild_and_test2_identicalProjectReuse() throws Exception {
        AtomicInteger downloads = new AtomicInteger(0);
        AtomicInteger compiles = new AtomicInteger(0);
        AtomicBoolean sawOffline = new AtomicBoolean(false);

        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 1);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(sawOffline, compiles));

        // TEST 1: Project A first build downloads, verifies, caches, compiles real APK
        JSONObject projA = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "Project A", "com.test.a", "kotlin", "xml", "kotlin_xml", null);
        JSONObject jobA = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projA.getString("id"), "debug", "apk");

        assertEquals("SUCCESS", jobA.getString("status"));
        assertTrue("First build should download missing resources", downloads.get() > 0);
        assertEquals(1, compiles.get());
        assertFalse("First build had downloads so not offline", sawOffline.get());

        // TEST 2: Project B with identical requirements reuses 100% from global cache (0 new downloads)
        int downloadsBeforeB = downloads.get();
        JSONObject projB = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "Project B", "com.test.b", "kotlin", "xml", "kotlin_xml", null);
        JSONObject jobB = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projB.getString("id"), "debug", "apk");

        assertEquals("SUCCESS", jobB.getString("status"));
        assertEquals("Identical project must download NOTHING already cached", downloadsBeforeB, downloads.get());
        assertEquals(0, jobB.getInt("cache_miss_count"));
        assertTrue(jobB.getInt("cache_hit_count") > 0);
        assertTrue("100% cached build should enable offline mode", sawOffline.get());
    }

    @Test
    public void test3_partialDifferenceReusesSharedAndPreservesOlderVersions() throws Exception {
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 1);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, null));

        // Project A: JDK 17, Gradle 8.7, SDK 35
        JSONObject projA = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "ProjA", "com.test.a3", "kotlin", "xml", "kotlin_xml", null);
        assertEquals("SUCCESS", orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projA.getString("id"), "debug", "apk").getString("status"));
        int afterA = downloads.get();

        // Project C: JDK 21, Gradle 8.10, same SDK 35
        JSONObject cfgC = new JSONObject().put("java_version", "21").put("gradle_version", "8.10").put("compile_sdk", 35).put("target_sdk", 35).put("build_tools", "35.0.0");
        JSONObject projC = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "ProjC", "com.test.c3", "kotlin", "xml", "kotlin_xml", cfgC);
        JSONObject jobC = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projC.getString("id"), "debug", "apk");

        assertEquals("SUCCESS", jobC.getString("status"));
        assertTrue("Shared resources must be reused", jobC.getInt("cache_hit_count") > 0);
        assertEquals("Only JDK 21 and Gradle 8.10 should be newly downloaded", afterA + 2, downloads.get());

        // Verify previous cached JDK 17 & Gradle 8.7 versions are still preserved
        assertTrue(mCache.classifyRequirement("jdk", "Java JDK 17", "17", "").isReusable());
        assertTrue(mCache.classifyRequirement("jdk", "Java JDK 21", "21", "").isReusable());
        assertTrue(mCache.classifyRequirement("gradle", "Gradle 8.7", "8.7", "").isReusable());
        assertTrue(mCache.classifyRequirement("gradle", "Gradle 8.10", "8.10", "").isReusable());
    }

    @Test
    public void test4_buildWorkerRestartPreservesGlobalCache() throws Exception {
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov1 = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 1);
        ApkBuildOrchestrator orch1 = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov1, mSigning, createMockGradleBackend(null, null));

        JSONObject projA = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "RestartA", "com.test.ra", "kotlin", "xml", "kotlin_xml", null);
        assertEquals("SUCCESS", orch1.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projA.getString("id"), "debug", "apk").getString("status"));
        int afterFirst = downloads.get();

        // Simulate full worker + DB restart pointing at the same persistent /build-cache/ directory
        ApkBuilderDatabaseHelper freshDb = new ApkBuilderDatabaseHelper(mCtx, new File(mTempRoot, "restarted.db").getAbsolutePath());
        GlobalResourceCacheManager restartedCache = new GlobalResourceCacheManager(freshDb, mCacheRoot);
        ProjectManagerAndScaffolder freshProjects = new ProjectManagerAndScaffolder(freshDb, mProjectsRoot);
        ResourceDownloaderAndProvisioner prov2 = new ResourceDownloaderAndProvisioner(freshDb, restartedCache, createRecordingTransport(downloads, 0), 1);
        ApkBuildOrchestrator orch2 = new ApkBuildOrchestrator(mCtx, freshDb, restartedCache, prov2, mSigning, createMockGradleBackend(null, null));

        JSONObject projB = freshProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "RestartB", "com.test.rb", "kotlin", "xml", "kotlin_xml", null);
        JSONObject jobB = orch2.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, projB.getString("id"), "debug", "apk");
        freshDb.close();

        assertEquals("SUCCESS", jobB.getString("status"));
        assertEquals("Restarted worker must reuse persisted cache without re-downloading", afterFirst, downloads.get());
    }

    @Test
    public void test5_simultaneousBuildsCoordinateSingleDownload() throws Exception {
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 120), 1);

        JSONObject req = new JSONObject()
            .put("resource_type", "gradle")
            .put("resource_name", "Gradle 8.7")
            .put("required_version", "8.7")
            .put("source_url", "https://services.gradle.org/distributions/gradle-8.7-bin.zip")
            .put("source_repository", "services.gradle.org");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<JSONObject> task1 = () -> prov.coordinatedDownloadAndRegister("job_1", "proj_1", req, new AtomicBoolean(false));
        Callable<JSONObject> task2 = () -> prov.coordinatedDownloadAndRegister("job_2", "proj_2", req, new AtomicBoolean(false));
        Future<JSONObject> f1 = pool.submit(task1);
        Future<JSONObject> f2 = pool.submit(task2);
        JSONObject r1 = f1.get();
        JSONObject r2 = f2.get();
        pool.shutdownNow();

        assertEquals("Simultaneous builds must NOT download the same resource twice", 1, downloads.get());
        assertEquals(r1.getString("id"), r2.getString("id"));
    }

    @Test
    public void test6_corruptedDownloadQuarantinedAndCompilationBlocked() throws Exception {
        AtomicInteger compileCalls = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner.TransportProvider badTransport = (buildJobId, req, cacheTarget, cancelFlag) -> {
            if (!cacheTarget.exists()) cacheTarget.mkdirs();
            File f = new File(cacheTarget, "corrupted.bin");
            ProjectManagerAndScaffolder.writeText(f, "corrupted-bytes");
            return new ResourceDownloaderAndProvisioner.DownloadOutcome(f, "0000000000000000000000000000000000000000000000000000000000000000", f.length(), "https://dl.google.com/corrupt");
        };

        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, badTransport, 1);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, compileCalls));

        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "CorruptTest", "com.test.corrupt", "kotlin", "xml", "kotlin_xml", null);
        JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");

        assertEquals("FAILED", job.getString("status"));
        assertEquals("Compilation MUST NOT start when verification fails", 0, compileCalls.get());
        File qDir = new File(mCacheRoot, "quarantine");
        assertTrue("Quarantine folder must contain rejected download evidence", qDir.listFiles() != null && qDir.listFiles().length > 0);
    }

    @Test
    public void test7_networkFailurePreservesValidResourcesAndReportsAccurately() throws Exception {
        AtomicInteger callIdx = new AtomicInteger(0);
        AtomicInteger compileCalls = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner.TransportProvider flakyTransport = (buildJobId, req, cacheTarget, cancelFlag) -> {
            int n = callIdx.incrementAndGet();
            if (n >= 3) throw new IOException("Simulated network disconnect");
            if (!cacheTarget.exists()) cacheTarget.mkdirs();
            File f = new File(cacheTarget, req.optString("resource_type") + ".bin");
            ProjectManagerAndScaffolder.writeText(f, "valid-data-" + n);
            return new ResourceDownloaderAndProvisioner.DownloadOutcome(f, GlobalResourceCacheManager.computeFileSha256(f), f.length(), "https://dl.google.com/ok");
        };

        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, flakyTransport, 0);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, compileCalls));

        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "NetFail", "com.test.netfail", "kotlin", "xml", "kotlin_xml", null);
        JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");

        assertEquals("FAILED", job.getString("status"));
        assertEquals(0, compileCalls.get());
        assertTrue("Error summary must report network failure", job.getString("error_summary").contains("network disconnect"));
        assertEquals("Already-downloaded valid resources must be preserved in cache", 2, mDb.listCacheResources(null).size());
    }

    @Test
    public void test8_offlineBuildSucceedsWithNetworkBlockedTransport() throws Exception {
        // Pre-warm cache with working transport
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner warmProv = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);
        ApkBuildOrchestrator warmOrch = new ApkBuildOrchestrator(mCtx, mDb, mCache, warmProv, mSigning, createMockGradleBackend(null, null));
        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "OfflineApp", "com.test.offline", "kotlin", "xml", "kotlin_xml", null);
        assertEquals("SUCCESS", warmOrch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk").getString("status"));

        // Disconnect external access completely (transport throws if called)
        ResourceDownloaderAndProvisioner.TransportProvider disconnected = (b, r, c, f) -> {
            throw new IOException("Offline mode: network access forbidden");
        };
        AtomicBoolean usedOfflineFlag = new AtomicBoolean(false);
        ResourceDownloaderAndProvisioner offlineProv = new ResourceDownloaderAndProvisioner(mDb, mCache, disconnected, 0);
        ApkBuildOrchestrator offlineOrch = new ApkBuildOrchestrator(mCtx, mDb, mCache, offlineProv, mSigning, createMockGradleBackend(usedOfflineFlag, null));

        JSONObject offlineJob = offlineOrch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
        assertEquals("SUCCESS", offlineJob.getString("status"));
        assertTrue("Offline Gradle flag must be enabled when 100% cached", usedOfflineFlag.get());
    }

    @Test
    public void test9_cacheCleanupProtectsPinnedAndActiveResources() throws Exception {
        File f1 = new File(mCacheRoot, "gradle/8.7/bin.zip");
        File f2 = new File(mCacheRoot, "gradle/8.10/bin.zip");
        File f3 = new File(mCacheRoot, "gradle/8.11/bin.zip");
        ProjectManagerAndScaffolder.writeText(f1, "payload-pinned");
        ProjectManagerAndScaffolder.writeText(f2, "payload-active");
        ProjectManagerAndScaffolder.writeText(f3, "payload-unused");

        JSONObject r1 = mCache.registerVerifiedResource("gradle", "Gradle 8.7", "8.7", "official", "services.gradle.org", f1, GlobalResourceCacheManager.computeFileSha256(f1), "{}");
        JSONObject r2 = mCache.registerVerifiedResource("gradle", "Gradle 8.10", "8.10", "official", "services.gradle.org", f2, GlobalResourceCacheManager.computeFileSha256(f2), "{}");
        JSONObject r3 = mCache.registerVerifiedResource("gradle", "Gradle 8.11", "8.11", "official", "services.gradle.org", f3, GlobalResourceCacheManager.computeFileSha256(f3), "{}");

        // Pin r1, lease r2 as actively used by a build, leave r3 unpinned & inactive
        mDb.setCacheResourcePinned(r1.getString("id"), true);
        mCache.acquireLease(r2.getString("id"));

        JSONObject cleanup = mCache.runLruCleanup(0L);
        assertEquals(1, cleanup.getInt("removed_count"));
        assertNotNull("Pinned resource must remain intact", mDb.getCacheResource(r1.getString("id")));
        assertNotNull("Actively leased resource must remain intact", mDb.getCacheResource(r2.getString("id")));
        assertEquals("Unused unpinned resource should be cleaned up", null, mDb.getCacheResource(r3.getString("id")));
        mCache.releaseLease(r2.getString("id"));
    }

    @Test
    public void test10_stateMachineGateAndRealApkArtifactVerification() throws Exception {
        // Verify strict state machine blocks jumping to QUEUED or COMPILING before READY_TO_BUILD
        try {
            BuildPipelineState.CHECKING_GLOBAL_CACHE.requireTransitionTo(BuildPipelineState.COMPILING);
            fail("State machine must block transition from CHECKING_GLOBAL_CACHE directly to COMPILING");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("READY_TO_BUILD"));
        }

        // Verify real APK export metadata & SHA-256 verification
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, null));

        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "ExportApp", "com.test.export", "kotlin", "xml", "kotlin_xml", null);
        JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
        assertEquals("SUCCESS", job.getString("status"));

        List<JSONObject> arts = mDb.listArtifacts(proj.getString("id"), ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID);
        assertEquals(1, arts.size());
        JSONObject art = arts.get(0);
        assertEquals("VERIFIED", art.getString("verification_status"));
        assertTrue(art.getString("sha256").length() == 64);
        assertTrue(new File(art.getString("storage_location")).isFile());
    }

    @Test
    public void test11_termuxProvisioningAndSmartGradleOfflineGuard() throws Exception {
        // 1. zipalign must map to Termux 'aapt' package (prevents exit code 100), and clang/lld resolve cleanly
        assertEquals("aapt", ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.resolveTermuxPackageName("zipalign", "36.0.0"));
        assertEquals("openjdk-17", ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.resolveTermuxPackageName("jdk", "17"));
        assertEquals("clang", ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.resolveTermuxPackageName("clang", "latest"));
        assertEquals("lld", ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.resolveTermuxPackageName("lld", "latest"));

        // 2. Resilient apt command includes non-interactive dpkg recovery, confdef/confold, </dev/null & Cloudflare 429 fallback
        String aptCmd = ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.buildResilientAptInstallCommand("aapt");
        assertTrue(aptCmd.contains("DEBIAN_FRONTEND=noninteractive"));
        assertTrue(aptCmd.contains("dpkg --configure -a --force-confdef --force-confold"));
        assertTrue(aptCmd.contains("Dpkg::Options::=\"--force-confdef\""));
        assertTrue(aptCmd.contains("Dpkg::Options::=\"--force-confold\""));
        assertTrue(aptCmd.contains("</dev/null"));
        assertTrue(aptCmd.contains("packages-cf.termux.dev"));
        assertTrue(aptCmd.contains("libc++ aapt </dev/null"));

        // 2b. aapt2 self-heal command verifies `aapt2 version` and upgrades shared libs on mismatch
        String aapt2Heal = ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.buildAapt2VerifyAndHealCommand();
        assertTrue(aapt2Heal.contains("libc++ aapt2"));
        assertTrue(aapt2Heal.contains("aapt2\" version"));
        assertTrue(aapt2Heal.contains("apt-get upgrade -y"));

        // 2c. isBinaryRunnable returns false on a missing or non-executable file
        File fakeBin = new File(mTempRoot, "broken-aapt2");
        ProjectManagerAndScaffolder.writeText(fakeBin, "not-an-elf");
        assertFalse(GlobalResourceCacheManager.isBinaryRunnable(fakeBin, "version"));

        // 3. sdkmanager runs through `sh` (prevents exit code 126 on Termux)
        File sdkRoot = new File(mCacheRoot, "android-sdk");
        File sdkMgr = new File(sdkRoot, "cmdline-tools/latest/bin/sdkmanager");
        String sdkCmd = ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.buildSdkManagerInstallCommand(sdkMgr, sdkRoot, "ndk;29.0.14206865");
        assertTrue(sdkCmd.contains("sh \"" + sdkMgr.getAbsolutePath() + "\""));

        // 4. NDK storage dir aligns with android-sdk/ndk/<ver> and probes cleanly
        File ndkDir = mCache.getStorageDirForType("ndk", "29.0.14206865");
        assertTrue(ndkDir.getAbsolutePath().endsWith("android-sdk/ndk/29.0.14206865"));
        ProjectManagerAndScaffolder.writeText(new File(ndkDir, "source.properties"), "Pkg.Desc = Android NDK\nPkg.Revision = 29.0.14206865\n");
        assertTrue(mCache.classifyRequirement("ndk", "Android NDK", "29.0.14206865", "").isReusable());

        // 5. Real Gradle offline guard stays false until modules-2 actually contains AGP JAR
        File gradleHome = new File(mCacheRoot, "gradle");
        JSONObject mf = new JSONObject().put("android_gradle_plugin", new JSONObject().put("required_version", "8.13.2"));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.hasCachedGradleArtifacts(gradleHome.getAbsolutePath(), mf));
        File agpJar = new File(gradleHome, "caches/modules-2/files-2.1/com.android.tools.build/gradle/8.13.2/hash123/gradle-8.13.2.jar");
        ProjectManagerAndScaffolder.writeText(agpJar, "dummy-jar-bytes");
        assertTrue(ApkBuildOrchestrator.RealTermuxGradleCompiler.hasCachedGradleArtifacts(gradleHome.getAbsolutePath(), mf));

        // 6. Offline transitive cache-miss detector triggers online auto-retry
        assertTrue(ApkBuildOrchestrator.RealTermuxGradleCompiler.isOfflineCacheMissFailure(
            "Could not download window-1.0.0.aar: No cached version available for offline mode"));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isOfflineCacheMissFailure("Compilation error in Main.java"));

        // 7. x86_64 ELF detection & NDK llvm-strip ARM64 bridging
        File fakeX86Strip = new File(mTempRoot, "ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip");
        fakeX86Strip.getParentFile().mkdirs();
        byte[] x86ElfHdr = new byte[24];
        x86ElfHdr[0] = 0x7f; x86ElfHdr[1] = 0x45; x86ElfHdr[2] = 0x4c; x86ElfHdr[3] = 0x46;
        x86ElfHdr[18] = 62; x86ElfHdr[19] = 0; // EM_X86_64
        try (FileOutputStream fos = new FileOutputStream(fakeX86Strip)) { fos.write(x86ElfHdr); }
        File fakeNativeStrip = new File(mTempRoot, "bin/llvm-strip");
        ProjectManagerAndScaffolder.writeText(fakeNativeStrip, "#!/bin/sh\nexit 0\n");
        assertTrue(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(fakeX86Strip));
        assertTrue(ApkBuildOrchestrator.RealTermuxGradleCompiler.bridgeArm64NdkStripBinary(fakeX86Strip, fakeNativeStrip, "/bin/sh"));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(fakeX86Strip));
        assertTrue(new File(fakeX86Strip.getParentFile(), "llvm-strip.x86_64.bak").isFile());
    }

    @Test
    public void test12_fullEndToEndLogReadAndWhatWentWrongExtraction() throws Exception {
        String sampleLog = "[PIPELINE] Analyzing project: DemoApp\n"
            + "[GRADLE] > Task :app:compileDebugJavaWithJavac FAILED\n"
            + "[GRADLE] /tmp/Demo/MainActivity.java:42: error: cannot find symbol\n"
            + "[GRADLE]     fooBar();\n"
            + "[GRADLE]     ^\n"
            + "[GRADLE] FAILURE: Build failed with an exception.\n"
            + "[GRADLE] * What went wrong:\n"
            + "[GRADLE] Execution failed for task ':app:compileDebugJavaWithJavac'.\n"
            + "[GRADLE] > Compilation failed; see the compiler output below.\n"
            + "[GRADLE] BUILD FAILED in 14s\n";

        File logFile = new File(mTempRoot, "sample_build.log");
        ProjectManagerAndScaffolder.writeText(logFile, sampleLog);

        String fullRead = ApkBuildOrchestrator.readFullLogEndToEnd(logFile);
        assertEquals(sampleLog, fullRead);

        String extracted = ApkBuildOrchestrator.extractWhatWentWrong(fullRead, "Gradle task failed");
        assertTrue(extracted.contains("MainActivity.java:42: error: cannot find symbol"));
        assertTrue(extracted.contains("FAILURE: Build failed with an exception."));
        assertTrue(extracted.contains("* What went wrong:"));
        assertTrue(extracted.contains("BUILD FAILED in 14s"));
    }

    @Test
    public void test13_builtArtifactAlwaysIncludesTimestamp() throws Exception {
        long sampleMs = 1766084400000L;
        String stampedApk = ApkBuildOrchestrator.buildTimestampedArtifactName("app-debug.apk", "apk", sampleMs);
        assertTrue("Expected timestamped APK filename, got: " + stampedApk,
            stampedApk.matches("^app-debug_\\d{8}_\\d{6}\\.apk$"));

        String stampedAab = ApkBuildOrchestrator.buildTimestampedArtifactName("app-release.aab", "aab", sampleMs);
        assertTrue("Expected timestamped AAB filename, got: " + stampedAab,
            stampedAab.matches("^app-release_\\d{8}_\\d{6}\\.aab$"));

        // Must not double-stamp an already-timestamped Gradle output filename
        String alreadyStamped = "termux-all-in-one_apt-android-7-debug_universal_20261218_110523.apk";
        assertEquals(alreadyStamped,
            ApkBuildOrchestrator.buildTimestampedArtifactName(alreadyStamped, "apk", sampleMs));

        // End-to-end build produces a timestamped APK on disk with build_timestamp metadata
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, null));

        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "TimestampApp", "com.test.ts", "kotlin", "xml", "kotlin_xml", null);
        JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
        assertEquals("SUCCESS", job.getString("status"));

        List<JSONObject> arts = mDb.listArtifacts(proj.getString("id"), ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID);
        assertEquals(1, arts.size());
        File artFile = new File(arts.get(0).getString("storage_location"));
        assertTrue("Built APK filename must include timestamp: " + artFile.getName(),
            artFile.getName().matches("^.+_\\d{8}_\\d{6}\\.apk$"));
        JSONObject meta = arts.get(0).getJSONObject("metadata");
        assertFalse(meta.optString("build_timestamp", "").isEmpty());
        assertTrue(meta.optLong("build_timestamp_ms", 0L) > 0L);
    }

    @Test
    public void test14_artifactRenameAndDeleteManagement() throws Exception {
        // 1. Filename sanitization preserves extension and blocks path traversal
        assertEquals("My_Release_v2.apk",
            ApkSigningAndAnalyzerManager.sanitizeArtifactFileName("../evil/My Release v2", "apk"));
        assertEquals("StoreBundle_20261218.aab",
            ApkSigningAndAnalyzerManager.sanitizeArtifactFileName("StoreBundle_20261218.apk", "aab"));

        // 2. Build an artifact, rename it on disk + DB, then delete it cleanly
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);
        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, createMockGradleBackend(null, null));

        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "ManageApkApp", "com.test.manage", "kotlin", "xml", "kotlin_xml", null);
        JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
        assertEquals("SUCCESS", job.getString("status"));

        List<JSONObject> arts = mDb.listArtifacts(proj.getString("id"), ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID);
        assertEquals(1, arts.size());
        String artId = arts.get(0).getString("id");
        File origFile = new File(arts.get(0).getString("storage_location"));
        assertTrue(origFile.isFile());

        // Rename
        JSONObject renamed = mSigning.renameArtifact(artId, ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "CustomBuild_v1.2");
        File renamedFile = new File(renamed.getString("storage_location"));
        assertEquals("CustomBuild_v1.2.apk", renamedFile.getName());
        assertEquals("CustomBuild_v1.2.apk", renamed.getJSONObject("metadata").getString("file_name"));
        assertTrue(renamedFile.isFile());
        assertFalse(origFile.exists());

        // Delete
        JSONObject delRes = mSigning.deleteArtifact(artId, ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID);
        assertTrue(delRes.getBoolean("ok"));
        assertFalse(renamedFile.exists());
        assertNull(mDb.getArtifact(artId, ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID));
        assertTrue(mDb.listArtifacts(proj.getString("id"), ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID).isEmpty());
    }

    @Test
    public void test15_backgroundBuildActiveSnapshotAndNonDaemonSurvival() throws Exception {
        java.util.concurrent.CountDownLatch compileStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch allowFinish = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger downloads = new AtomicInteger(0);
        ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);

        ApkBuildOrchestrator.GradleCompilerBackend slowBackend = (jobId, projectDir, buildType, outputFormat, manifest, env, offline, cancelFlag, logSink) -> {
            assertFalse("Background compile worker must run on a non-daemon thread", Thread.currentThread().isDaemon());
            logSink.log("GRADLE", "Running background compilation...");
            compileStarted.countDown();
            allowFinish.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return createMockGradleBackend(null, null).compile(jobId, projectDir, buildType, outputFormat, manifest, env, offline, cancelFlag, logSink);
        };

        ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, slowBackend);
        JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "BgBuildApp", "com.test.bg", "kotlin", "xml", "kotlin_xml", null);
        JSONObject started = orch.startBuildAsync(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
        String jobId = started.getString("build_job_id");

        assertTrue("Background compile should start", compileStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
        assertTrue(orch.hasActiveBuilds());
        List<JSONObject> snaps = orch.getActiveBuildSnapshots();
        assertEquals(1, snaps.size());
        assertEquals(jobId, snaps.get(0).getString("build_job_id"));
        assertEquals("BgBuildApp", snaps.get(0).getString("project_name"));
        assertTrue(snaps.get(0).getBoolean("is_running"));

        allowFinish.countDown();
        long deadline = System.currentTimeMillis() + 10_000L;
        while (orch.hasActiveBuilds() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(orch.hasActiveBuilds());
        assertEquals("SUCCESS", mDb.getBuildJob(jobId).getString("status"));
    }

    @Test
    public void test16_stalledBackgroundSseListenerNeverPausesBuild() throws Exception {
        // Simulate a frozen background WebView whose SSE socket blocks inside onEvent()
        java.util.concurrent.CountDownLatch unblockStalledListener = new java.util.concurrent.CountDownLatch(1);
        BuildEventBus.EventListener stalledListener = (eventType, payload) -> {
            try {
                unblockStalledListener.await(15, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        };
        BuildEventBus.subscribe(stalledListener);
        try {
            AtomicInteger downloads = new AtomicInteger(0);
            ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(mDb, mCache, createRecordingTransport(downloads, 0), 0);
            ApkBuildOrchestrator.GradleCompilerBackend noisyBackend = (jobId, projectDir, buildType, outputFormat, manifest, env, offline, cancelFlag, logSink) -> {
                for (int i = 1; i <= 400; i++) {
                    logSink.log("GRADLE", "[" + i + "/400] Building C object file_" + i + ".c.o");
                }
                return createMockGradleBackend(null, null).compile(jobId, projectDir, buildType, outputFormat, manifest, env, offline, cancelFlag, logSink);
            };

            ApkBuildOrchestrator orch = new ApkBuildOrchestrator(mCtx, mDb, mCache, prov, mSigning, noisyBackend);
            JSONObject proj = mProjects.createProject(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, "NoStallApp", "com.test.nostall", "kotlin", "xml", "kotlin_xml", null);
            long t0 = System.currentTimeMillis();
            JSONObject job = orch.runBuildSynchronously(ApkBuilderDatabaseHelper.DEFAULT_OWNER_ID, proj.getString("id"), "debug", "apk");
            long elapsedMs = System.currentTimeMillis() - t0;

            assertEquals("SUCCESS", job.getString("status"));
            assertTrue("Build must not stall behind a blocked SSE listener (took " + elapsedMs + "ms)", elapsedMs < 8_000L);
            String fullLog = orch.readBuildLog(job.getString("id"));
            assertTrue(fullLog.contains("[1/400] Building C object file_1.c.o"));
            assertTrue(fullLog.contains("[400/400] Building C object file_400.c.o"));
        } finally {
            unblockStalledListener.countDown();
            BuildEventBus.unsubscribe(stalledListener);
        }
    }

    @Test
    public void test17_arm64ObjcopyAndCmakeBridgingAndAppScopedTask() throws Exception {
        // 1. Multi-module projects with app/build.gradle must scope task to :app:
        File multiMod = new File(mTempRoot, "multi_mod_proj");
        ProjectManagerAndScaffolder.writeText(new File(multiMod, "app/build.gradle"), "plugins { id 'com.android.application' }\n");
        assertEquals(":app:assembleRelease", ApkBuildOrchestrator.RealTermuxGradleCompiler.resolveGradleBuildTask(multiMod, "release", "apk"));
        assertEquals(":app:bundleRelease", ApkBuildOrchestrator.RealTermuxGradleCompiler.resolveGradleBuildTask(multiMod, "release", "aab"));
        assertEquals(":app:assembleDebug", ApkBuildOrchestrator.RealTermuxGradleCompiler.resolveGradleBuildTask(multiMod, "debug", "apk"));

        // 2. Single-module root projects without app/build.gradle use unscoped task
        File singleMod = new File(mTempRoot, "single_mod_proj");
        singleMod.mkdirs();
        assertEquals("assembleRelease", ApkBuildOrchestrator.RealTermuxGradleCompiler.resolveGradleBuildTask(singleMod, "release", "apk"));

        // 3. Bridge x86_64 NDK llvm-objcopy + llvm-strip AND SDK cmake + ninja
        File fakeSdk = new File(mTempRoot, "fake_sdk");
        File fakeNativeBin = new File(mTempRoot, "fake_termux_bin");
        byte[] x86Elf = new byte[24];
        x86Elf[0] = 0x7f; x86Elf[1] = 0x45; x86Elf[2] = 0x4c; x86Elf[3] = 0x46;
        x86Elf[18] = 62; x86Elf[19] = 0;

        File ndkObjcopy = new File(fakeSdk, "ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objcopy");
        File ndkStrip = new File(fakeSdk, "ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip");
        File sdkCmake = new File(fakeSdk, "cmake/3.22.1/bin/cmake");
        File sdkNinja = new File(fakeSdk, "cmake/3.22.1/bin/ninja");
        for (File f : new File[]{ndkObjcopy, ndkStrip, sdkCmake, sdkNinja}) {
            f.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f)) { fos.write(x86Elf); }
        }
        for (String name : new String[]{"llvm-objcopy", "llvm-strip", "cmake", "ninja"}) {
            ProjectManagerAndScaffolder.writeText(new File(fakeNativeBin, name), "#!/bin/sh\nexit 0\n");
        }

        int bridged = ApkBuildOrchestrator.RealTermuxGradleCompiler.bridgeArm64SdkAndNdkTools(fakeSdk, fakeNativeBin, "/bin/sh", null);
        assertEquals(4, bridged);
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(ndkObjcopy));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(ndkStrip));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(sdkCmake));
        assertFalse(ApkBuildOrchestrator.RealTermuxGradleCompiler.isX86_64Elf(sdkNinja));
        assertTrue(new File(ndkObjcopy.getParentFile(), "llvm-objcopy.x86_64.bak").isFile());
        assertTrue(new File(sdkCmake.getParentFile(), "cmake.x86_64.bak").isFile());
    }

    @Test
    public void test18_githubIntegrationAllTenAcceptanceCriteria() throws Exception {
        final String validTokenA = "ghp_ValidTestTokenUserA_1234567890";
        final String validTokenB = "ghp_ValidTestTokenUserB_0987654321";
        final AtomicInteger blobUploads = new AtomicInteger(0);
        final AtomicInteger treeCreations = new AtomicInteger(0);
        final List<JSONObject> pushedCommits = new java.util.concurrent.CopyOnWriteArrayList<>();
        final String[] headShaRef = new String[]{"1111111111111111111111111111111111111111"};

        GitHubIntegrationManager.GitHubHttpClient mockGh = new GitHubIntegrationManager.GitHubHttpClient() {
            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse request(@NonNull String method, @NonNull String apiPath,
                                                                 @NonNull String token, String jsonBody) {
                Map<String, String> hdrs = new java.util.HashMap<>();
                hdrs.put("x-oauth-scopes", "repo");
                if ("ghp_RateLimitedToken_000000".equals(token)) {
                    hdrs.put("x-ratelimit-remaining", "0");
                    hdrs.put("x-ratelimit-reset", String.valueOf((System.currentTimeMillis() / 1000L) + 600L));
                    return new GitHubIntegrationManager.HttpResponse(403, "{\"message\":\"API rate limit exceeded\"}", hdrs);
                }
                if (!validTokenA.equals(token) && !validTokenB.equals(token)) {
                    return new GitHubIntegrationManager.HttpResponse(401, "{\"message\":\"Bad credentials\"}", hdrs);
                }
                String userLogin = validTokenA.equals(token) ? "alice_dev" : "bob_dev";
                if ("GET".equals(method) && "/user".equals(apiPath)) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"login\":\"" + userLogin + "\",\"name\":\"Test Dev\",\"email\":\"" + userLogin + "@example.com\"}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/user/repos")) {
                    if (apiPath.contains("page=1")) {
                        return new GitHubIntegrationManager.HttpResponse(200,
                            "[{\"id\":101,\"full_name\":\"" + userLogin + "/android-app\",\"owner\":{\"login\":\"" + userLogin + "\"},"
                            + "\"name\":\"android-app\",\"html_url\":\"https://github.com/" + userLogin + "/android-app\","
                            + "\"default_branch\":\"main\",\"private\":true,\"description\":\"Demo repo\",\"permissions\":{\"push\":true}}]", hdrs);
                    }
                    return new GitHubIntegrationManager.HttpResponse(200, "[]", hdrs);
                }
                if ("GET".equals(method) && apiPath.equals("/repos/alice_dev/android-app")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"full_name\":\"alice_dev/android-app\",\"default_branch\":\"main\",\"private\":true,"
                        + "\"html_url\":\"https://github.com/alice_dev/android-app\",\"permissions\":{\"push\":true}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/alice_dev/android-app/branches?")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "[{\"name\":\"main\",\"commit\":{\"sha\":\"" + headShaRef[0] + "\"},\"protected\":false},"
                        + "{\"name\":\"develop\",\"commit\":{\"sha\":\"" + headShaRef[0] + "\"},\"protected\":false}]", hdrs);
                }
                if ("GET".equals(method) && apiPath.equals("/repos/alice_dev/android-app/branches/main")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"name\":\"main\",\"commit\":{\"sha\":\"" + headShaRef[0] + "\"}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.equals("/repos/alice_dev/android-app/branches/missing-branch")) {
                    return new GitHubIntegrationManager.HttpResponse(404, "{\"message\":\"Branch not found\"}", hdrs);
                }
                if ("GET".equals(method) && apiPath.equals("/repos/alice_dev/android-app/git/ref/heads/main")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"ref\":\"refs/heads/main\",\"object\":{\"sha\":\"" + headShaRef[0] + "\"}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/alice_dev/android-app/git/commits/")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"sha\":\"" + headShaRef[0] + "\",\"tree\":{\"sha\":\"2222222222222222222222222222222222222222\"}}", hdrs);
                }
                if ("POST".equals(method) && apiPath.equals("/repos/alice_dev/android-app/git/trees")) {
                    int n = treeCreations.incrementAndGet();
                    return new GitHubIntegrationManager.HttpResponse(201,
                        "{\"sha\":\"33333333333333333333333333333333333333" + String.format(java.util.Locale.US, "%02d", n) + "\"}", hdrs);
                }
                if ("POST".equals(method) && apiPath.equals("/repos/alice_dev/android-app/git/commits")) {
                    String newSha = "abcdef1234567890abcdef1234567890abcdef" + String.format(java.util.Locale.US, "%02d", pushedCommits.size() + 1);
                    try {
                        JSONObject req = new JSONObject(jsonBody != null ? jsonBody : "{}");
                        JSONObject rec = new JSONObject();
                        rec.put("sha", newSha);
                        rec.put("html_url", "https://github.com/alice_dev/android-app/commit/" + newSha);
                        JSONObject cObj = new JSONObject();
                        cObj.put("message", req.optString("message", ""));
                        cObj.put("author", req.optJSONObject("author") != null ? req.optJSONObject("author")
                            : new JSONObject().put("name", "Alice").put("email", "alice@example.com").put("date", "2026-12-18T12:00:00Z"));
                        rec.put("commit", cObj);
                        pushedCommits.add(0, rec);
                    } catch (Exception ignored) {}
                    return new GitHubIntegrationManager.HttpResponse(201, "{\"sha\":\"" + newSha + "\"}", hdrs);
                }
                if ("PATCH".equals(method) && apiPath.equals("/repos/alice_dev/android-app/git/refs/heads/main")) {
                    try {
                        headShaRef[0] = new JSONObject(jsonBody).optString("sha", headShaRef[0]);
                    } catch (Exception ignored) {}
                    return new GitHubIntegrationManager.HttpResponse(200, "{\"ref\":\"refs/heads/main\"}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/alice_dev/android-app/commits")) {
                    return new GitHubIntegrationManager.HttpResponse(200, new org.json.JSONArray(pushedCommits).toString(), hdrs);
                }
                return new GitHubIntegrationManager.HttpResponse(404, "{\"message\":\"Not Found\"}", hdrs);
            }

            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse uploadFileBlob(@NonNull String owner, @NonNull String repo,
                                                                        @NonNull String token, @NonNull File file) {
                int idx = blobUploads.incrementAndGet();
                Map<String, String> hdrs = new java.util.HashMap<>();
                return new GitHubIntegrationManager.HttpResponse(201,
                    "{\"sha\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb" + String.format(java.util.Locale.US, "%08d", idx) + "\"}", hdrs);
            }
        };

        GitHubIntegrationManager gh = new GitHubIntegrationManager(mCtx, mDb, mProjects, mKeysRoot, mockGh);

        // 1. Save GitHub config (encrypted at rest, masked in public response, never exposing raw token)
        JSONObject saveRes = gh.saveConfig("user_alice", new JSONObject()
            .put("access_token", validTokenA)
            .put("repo_url", "https://github.com/alice_dev/android-app")
            .put("branch", "main")
            .put("author_name", "Alice Dev")
            .put("author_email", "alice@example.com"));
        assertTrue(saveRes.getBoolean("ok"));
        JSONObject pubCfg = saveRes.getJSONObject("config");
        assertTrue(pubCfg.getBoolean("connected"));
        assertTrue(pubCfg.getBoolean("has_token"));
        assertFalse(saveRes.toString().contains(validTokenA));
        assertTrue(pubCfg.getString("token_masked").contains("••••"));
        assertEquals("alice_dev", pubCfg.getString("repo_owner"));
        assertEquals("android-app", pubCfg.getString("repo_name"));

        JSONObject rawDb = mDb.getGithubConfigRaw("user_alice");
        assertNotNull(rawDb);
        assertFalse(rawDb.getString("token_encrypted").isEmpty());
        assertFalse(rawDb.toString().contains(validTokenA));

        // 2. Test GitHub connection (valid token + repo + branch)
        JSONObject testOk = gh.testConnection("user_alice", null);
        assertTrue(testOk.getBoolean("ok"));
        assertTrue(testOk.getBoolean("token_valid"));
        assertEquals("alice_dev", testOk.getString("authenticated_username"));
        assertTrue(testOk.getBoolean("repository_accessible"));
        assertTrue(testOk.getBoolean("branch_exists"));

        // 3. Invalid token & rate-limit return meaningful errors
        JSONObject badTok = gh.testConnection("user_alice", new JSONObject().put("access_token", "ghp_InvalidToken_999999"));
        assertFalse(badTok.getBoolean("ok"));
        assertEquals("INVALID_TOKEN", badTok.getString("error_code"));
        assertFalse(badTok.toString().contains("ghp_InvalidToken_999999"));

        JSONObject rateLim = gh.testConnection("user_alice", new JSONObject().put("access_token", "ghp_RateLimitedToken_000000"));
        assertFalse(rateLim.getBoolean("ok"));
        assertEquals("RATE_LIMITED", rateLim.getString("error_code"));

        // 4 & 5. Retrieve repositories, repository details & branches
        JSONObject reposRes = gh.listRepositories("user_alice", "");
        assertTrue(reposRes.getBoolean("ok"));
        assertEquals(1, reposRes.getJSONArray("repositories").length());
        JSONObject repoDetails = gh.getRepositoryDetails("user_alice", "alice_dev", "android-app", "main");
        assertEquals(2, repoDetails.getJSONArray("branches").length());

        // 6 & 7. Commit & push 420+ files (verifies NO file count cap & batched tree creation)
        JSONObject proj = mProjects.createProject("user_alice", "GitHubDemo", "com.test.gh", "kotlin", "xml", "kotlin_xml", null);
        File projDir = new File(proj.getString("source_location"));
        for (int i = 0; i < 415; i++) {
            ProjectManagerAndScaffolder.writeText(new File(projDir, "src/generated/File" + i + ".kt"), "val x" + i + " = " + i + "\n");
        }
        JSONObject pushRes = gh.commitAndPushSynchronously("user_alice", new JSONObject()
            .put("project_id", proj.getString("id"))
            .put("stage_all", true)
            .put("commit_message", "Initial full project push"));
        assertTrue(pushRes.getBoolean("ok"));
        assertTrue("Expected >415 files committed with no cap", pushRes.getInt("files_committed") > 415);
        assertTrue("Expected multi-batch tree creation (>1 batch for >400 files)", treeCreations.get() >= 2);
        assertEquals(pushRes.getInt("files_committed"),
            pushRes.getInt("files_inlined") + pushRes.getInt("files_blob_uploaded"));
        assertTrue("Expected UTF-8 Kotlin files to be inlined directly into Git trees", pushRes.getInt("files_inlined") >= 415);
        assertTrue(pushRes.getString("commit_url").startsWith("https://github.com/alice_dev/android-app/commit/"));

        // 8. Commit history displays the pushed commit
        JSONObject histRes = gh.listCommits("user_alice", "alice_dev", "android-app", "main", 10);
        assertTrue(histRes.getBoolean("ok"));
        assertEquals(1, histRes.getJSONArray("commits").length());
        assertEquals("Initial full project push", histRes.getJSONArray("commits").getJSONObject(0).getString("subject"));

        // 10. Multi-user isolation: user_bob cannot see or use user_alice's GitHub config
        JSONObject bobCfg = gh.getPublicConfig("user_bob").getJSONObject("config");
        assertFalse(bobCfg.getBoolean("connected"));
        assertFalse(bobCfg.getBoolean("has_token"));
        assertEquals("", bobCfg.getString("repo_name"));
        gh.saveConfig("user_bob", new JSONObject().put("access_token", validTokenB).put("repo_owner", "bob_dev").put("repo_name", "android-app"));
        assertEquals("bob_dev", gh.getPublicConfig("user_bob").getJSONObject("config").getString("repo_owner"));
        assertEquals("alice_dev", gh.getPublicConfig("user_alice").getJSONObject("config").getString("repo_owner"));

        // 9. Disconnecting user_alice wipes stored credentials securely without affecting user_bob
        JSONObject discRes = gh.disconnect("user_alice");
        assertTrue(discRes.getBoolean("disconnected"));
        assertFalse(gh.getPublicConfig("user_alice").getJSONObject("config").getBoolean("has_token"));
        org.junit.Assert.assertNull(mDb.getGithubConfigRaw("user_alice"));
        assertTrue(gh.getPublicConfig("user_bob").getJSONObject("config").getBoolean("has_token"));
    }

    @Test
    public void test19_githubAutoDetectOwnerNameAndUnifiedSync() throws Exception {
        // 1. Verify URL parser handles HTTPS, SSH, auth HTTPS, and owner/repo shorthand
        assertEquals("octo-org", GitHubIntegrationManager.parseRepoFromUrl("git@github.com:octo-org/my-app.git")[0]);
        assertEquals("my-app", GitHubIntegrationManager.parseRepoFromUrl("git@github.com:octo-org/my-app.git")[1]);
        assertEquals("octo-org", GitHubIntegrationManager.parseRepoFromUrl("ssh://git@github.com/octo-org/my-app.git")[0]);
        assertEquals("my-app", GitHubIntegrationManager.parseRepoFromUrl("https://token@github.com/octo-org/my-app.git")[1]);
        assertEquals("octo-org", GitHubIntegrationManager.parseRepoFromUrl("octo-org/my-app")[0]);

        // 2. Auto-detect owner, repo name & branch from project .git/config and .git/HEAD
        JSONObject projA = mProjects.createProject("user_sync", "MyCoolApp", "com.test.cool", "kotlin", "xml", "kotlin_xml", null);
        File dirA = new File(projA.getString("source_location"));
        ProjectManagerAndScaffolder.writeText(new File(dirA, ".git/config"),
            "[core]\n\trepositoryformatversion = 0\n[remote \"origin\"]\n\turl = git@github.com:auto_owner/cool-android-repo.git\n");
        ProjectManagerAndScaffolder.writeText(new File(dirA, ".git/HEAD"), "ref: refs/heads/develop\n");

        JSONObject detectedLocal = GitHubIntegrationManager.detectGitHubRepoFromProject(projA);
        assertNotNull(detectedLocal);
        assertEquals("git_config", detectedLocal.getString("source"));
        assertEquals("auto_owner", detectedLocal.getString("repo_owner"));
        assertEquals("cool-android-repo", detectedLocal.getString("repo_name"));
        assertEquals("develop", detectedLocal.getString("branch"));

        // 3. Unified syncWorkspace auto-detects from GitHub API when no .git/config exists
        JSONObject projB = mProjects.createProject("user_sync", "termux_all_in_one", "com.test.termux", "java", "xml", "kotlin_xml", null);
        final String tok = "ghp_AutoDetectSyncToken_1234567890";
        GitHubIntegrationManager.GitHubHttpClient mockSyncHttp = new GitHubIntegrationManager.GitHubHttpClient() {
            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse request(@NonNull String method, @NonNull String apiPath,
                                                                 @NonNull String token, String jsonBody) {
                Map<String, String> hdrs = new java.util.HashMap<>();
                if (!tok.equals(token)) return new GitHubIntegrationManager.HttpResponse(401, "{\"message\":\"Bad credentials\"}", hdrs);
                if ("GET".equals(method) && "/user".equals(apiPath)) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"login\":\"sync_owner\",\"name\":\"Sync Developer\",\"email\":\"sync@example.com\"}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/user/repos")) {
                    if (apiPath.contains("page=1")) {
                        return new GitHubIntegrationManager.HttpResponse(200,
                            "[{\"id\":1,\"full_name\":\"sync_owner/termux-all-in-one\",\"owner\":{\"login\":\"sync_owner\"},"
                            + "\"name\":\"termux-all-in-one\",\"html_url\":\"https://github.com/sync_owner/termux-all-in-one\","
                            + "\"default_branch\":\"main\",\"private\":false,\"permissions\":{\"push\":true}}]", hdrs);
                    }
                    return new GitHubIntegrationManager.HttpResponse(200, "[]", hdrs);
                }
                if ("GET".equals(method) && apiPath.equals("/repos/sync_owner/termux-all-in-one")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"full_name\":\"sync_owner/termux-all-in-one\",\"default_branch\":\"main\",\"private\":false,"
                        + "\"html_url\":\"https://github.com/sync_owner/termux-all-in-one\",\"permissions\":{\"push\":true}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/sync_owner/termux-all-in-one/branches")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "[{\"name\":\"main\",\"commit\":{\"sha\":\"9999999999999999999999999999999999999999\"},\"protected\":false}]", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/sync_owner/termux-all-in-one/commits")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "[{\"sha\":\"9999999999999999999999999999999999999999\",\"html_url\":\"https://github.com/sync_owner/termux-all-in-one/commit/9999999\","
                        + "\"commit\":{\"message\":\"Initial sync\",\"author\":{\"name\":\"Sync Developer\",\"date\":\"2026-12-18T22:00:00Z\"}}}]", hdrs);
                }
                return new GitHubIntegrationManager.HttpResponse(404, "{\"message\":\"Not Found\"}", hdrs);
            }

            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse uploadFileBlob(@NonNull String owner, @NonNull String repo,
                                                                        @NonNull String token, @NonNull File file) {
                return new GitHubIntegrationManager.HttpResponse(201, "{\"sha\":\"1234567890123456789012345678901234567890\"}", new java.util.HashMap<>());
            }
        };

        GitHubIntegrationManager gh = new GitHubIntegrationManager(mCtx, mDb, mProjects, mKeysRoot, mockSyncHttp);
        // Save ONLY the PAT (no owner, no repo name, no username) -> unified sync auto-detects everything!
        JSONObject synced = gh.saveConfig("user_sync", new JSONObject()
            .put("access_token", tok)
            .put("project_id", projB.getString("id")));
        assertTrue(synced.getBoolean("ok"));
        JSONObject cfg = synced.getJSONObject("config");
        assertEquals("sync_owner", cfg.getString("github_username"));
        assertEquals("sync_owner", cfg.getString("repo_owner"));
        assertEquals("termux-all-in-one", cfg.getString("repo_name"));
        assertEquals("https://github.com/sync_owner/termux-all-in-one", cfg.getString("repo_url"));
        assertEquals("main", cfg.getString("branch"));
        assertEquals("github_repo_match", synced.getJSONObject("detected").getString("source"));
        assertEquals(1, synced.getJSONArray("repositories").length());
        assertEquals(1, synced.getJSONArray("commits").length());
    }

    @Test
    public void test20_hybridFastPushNativeGitSha1DiffAndParallelRest() throws Exception {
        // 1. Official Git Blob SHA-1 vector: "hello world\n" -> 3b18e512dba79e4c8300dd08aeb37f8e728b8dad
        File vecFile = new File(mTempRoot, "hello.txt");
        ProjectManagerAndScaffolder.writeText(vecFile, "hello world\n");
        assertEquals("3b18e512dba79e4c8300dd08aeb37f8e728b8dad", GitHubIntegrationManager.computeGitBlobSha1(vecFile));

        // 2. Setup project with text files + binary files (containing NUL bytes -> parallel blob upload)
        JSONObject proj = mProjects.createProject("user_fast", "FastPushApp", "com.test.fast", "kotlin", "xml", "kotlin_xml", null);
        File projDir = new File(proj.getString("source_location"));
        File textA = new File(projDir, "src/Same.kt");
        File textB = new File(projDir, "src/Changed.kt");
        ProjectManagerAndScaffolder.writeText(textA, "val unchanged = true\n");
        ProjectManagerAndScaffolder.writeText(textB, "val version = 2\n");
        byte[] binBytes = new byte[]{0x00, 0x01, 0x02, (byte) 0xFF, 0x10, 0x20};
        for (int i = 0; i < 6; i++) {
            File bin = new File(projDir, "assets/bin_" + i + ".dat");
            bin.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(bin)) { fos.write(binBytes); }
        }

        final String shaSame = GitHubIntegrationManager.computeGitBlobSha1(textA);
        final String shaBin = GitHubIntegrationManager.computeGitBlobSha1(new File(projDir, "assets/bin_0.dat"));
        final String tok = "ghp_FastPushTestToken_1234567890";
        final AtomicInteger blobUploads = new AtomicInteger(0);
        final AtomicInteger treeCalls = new AtomicInteger(0);
        final AtomicBoolean remoteHasAllMatching = new AtomicBoolean(false);

        GitHubIntegrationManager.GitHubHttpClient mockFastHttp = new GitHubIntegrationManager.GitHubHttpClient() {
            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse request(@NonNull String method, @NonNull String apiPath,
                                                                 @NonNull String token, String jsonBody) {
                Map<String, String> hdrs = new java.util.HashMap<>();
                if ("GET".equals(method) && apiPath.equals("/repos/fast_dev/repo/git/ref/heads/main")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"object\":{\"sha\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/fast_dev/repo/git/commits/")) {
                    return new GitHubIntegrationManager.HttpResponse(200,
                        "{\"sha\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"tree\":{\"sha\":\"tttttttttttttttttttttttttttttttttttttttt\"}}", hdrs);
                }
                if ("GET".equals(method) && apiPath.startsWith("/repos/fast_dev/repo/git/trees/tttttttttttttttttttttttttttttttttttttttt")) {
                    try {
                        org.json.JSONArray arr = new org.json.JSONArray();
                        arr.put(new JSONObject().put("path", "src/Same.kt").put("type", "blob").put("mode", "100644").put("sha", shaSame));
                        if (remoteHasAllMatching.get()) {
                            arr.put(new JSONObject().put("path", "src/Changed.kt").put("type", "blob").put("mode", "100644")
                                .put("sha", GitHubIntegrationManager.computeGitBlobSha1(textB)));
                            for (int i = 0; i < 6; i++) {
                                arr.put(new JSONObject().put("path", "assets/bin_" + i + ".dat").put("type", "blob").put("mode", "100644").put("sha", shaBin));
                            }
                        }
                        return new GitHubIntegrationManager.HttpResponse(200,
                            new JSONObject().put("truncated", false).put("tree", arr).toString(), hdrs);
                    } catch (Exception ignored) {}
                }
                if ("POST".equals(method) && apiPath.equals("/repos/fast_dev/repo/git/trees")) {
                    treeCalls.incrementAndGet();
                    return new GitHubIntegrationManager.HttpResponse(201, "{\"sha\":\"dddddddddddddddddddddddddddddddddddddddd\"}", hdrs);
                }
                if ("POST".equals(method) && apiPath.equals("/repos/fast_dev/repo/git/commits")) {
                    return new GitHubIntegrationManager.HttpResponse(201, "{\"sha\":\"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee\"}", hdrs);
                }
                if ("PATCH".equals(method) && apiPath.equals("/repos/fast_dev/repo/git/refs/heads/main")) {
                    return new GitHubIntegrationManager.HttpResponse(200, "{\"ref\":\"refs/heads/main\"}", hdrs);
                }
                return new GitHubIntegrationManager.HttpResponse(404, "{\"message\":\"Not Found\"}", hdrs);
            }

            @NonNull
            @Override
            public GitHubIntegrationManager.HttpResponse uploadFileBlob(@NonNull String owner, @NonNull String repo,
                                                                        @NonNull String token, @NonNull File file) {
                int c = blobUploads.incrementAndGet();
                return new GitHubIntegrationManager.HttpResponse(201,
                    "{\"sha\":\"cccccccccccccccccccccccccccccccc" + String.format(java.util.Locale.US, "%08d", c) + "\"}",
                    new java.util.HashMap<>());
            }
        };

        // 3. Test Smart Parallel REST: skips unchanged src/Same.kt, inlines src/Changed.kt, uploads 6 binaries in parallel
        GitHubIntegrationManager ghRest = new GitHubIntegrationManager(mCtx, mDb, mProjects, mKeysRoot, mockFastHttp, null);
        ghRest.saveConfig("user_fast", new JSONObject()
            .put("access_token", tok)
            .put("repo_owner", "fast_dev")
            .put("repo_name", "repo")
            .put("branch", "main")
            .put("auto_detect", false));

        org.json.JSONArray selected = new org.json.JSONArray()
            .put("src/Same.kt").put("src/Changed.kt")
            .put("assets/bin_0.dat").put("assets/bin_1.dat").put("assets/bin_2.dat")
            .put("assets/bin_3.dat").put("assets/bin_4.dat").put("assets/bin_5.dat");

        JSONObject r1 = ghRest.commitAndPushSynchronously("user_fast", new JSONObject()
            .put("project_id", proj.getString("id"))
            .put("files", selected)
            .put("commit_message", "Fast REST push"));
        assertTrue(r1.getBoolean("ok"));
        assertEquals("rest_fast_parallel", r1.getString("transport"));
        assertEquals(1, r1.getInt("files_skipped_unchanged"));
        assertEquals(1, r1.getInt("files_inlined"));
        assertEquals(6, r1.getInt("files_blob_uploaded"));
        assertEquals(6, blobUploads.get());
        assertEquals(7, r1.getInt("files_committed"));
        assertEquals(1, treeCalls.get());

        // 4. When 100% of files already match remote SHA-1, return already_up_to_date with 0 extra uploads!
        remoteHasAllMatching.set(true);
        JSONObject r2 = ghRest.commitAndPushSynchronously("user_fast", new JSONObject()
            .put("project_id", proj.getString("id"))
            .put("files", selected)
            .put("commit_message", "No-op push"));
        assertTrue(r2.getBoolean("ok"));
        assertTrue(r2.getBoolean("already_up_to_date"));
        assertEquals(8, r2.getInt("files_skipped_unchanged"));
        assertEquals(0, r2.getInt("files_committed"));
        assertEquals(6, blobUploads.get()); // unchanged count from previous run

        // 5. Native Git Packfile Runner takes priority when available
        final AtomicBoolean nativeInvoked = new AtomicBoolean(false);
        GitHubIntegrationManager.NativeGitPushRunner mockNative = new GitHubIntegrationManager.NativeGitPushRunner() {
            @Override
            public boolean isAvailable() { return true; }

            @NonNull
            @Override
            public JSONObject pushPackfile(@NonNull GitHubIntegrationManager.NativeGitPushRequest req,
                                           @NonNull GitHubIntegrationManager.PushProgressCallback progress) throws Exception {
                nativeInvoked.set(true);
                return new JSONObject()
                    .put("ok", true)
                    .put("commit_sha", "ffffffffffffffffffffffffffffffffffffffff")
                    .put("short_sha", "fffffff")
                    .put("commit_url", "https://github.com/fast_dev/repo/commit/ffffffffffffffffffffffffffffffffffffffff")
                    .put("branch", req.branch)
                    .put("repo_owner", req.repoOwner)
                    .put("repo_name", req.repoName)
                    .put("repo_full_name", req.repoOwner + "/" + req.repoName)
                    .put("files_committed", req.stagedFiles.size())
                    .put("files_skipped_unchanged", 0)
                    .put("total_bytes", req.totalBytes)
                    .put("already_up_to_date", false);
            }
        };
        GitHubIntegrationManager ghNative = new GitHubIntegrationManager(mCtx, mDb, mProjects, mKeysRoot, mockFastHttp, mockNative);
        JSONObject r3 = ghNative.commitAndPushSynchronously("user_fast", new JSONObject()
            .put("project_id", proj.getString("id"))
            .put("files", selected)
            .put("commit_message", "Native packfile push"));
        assertTrue(nativeInvoked.get());
        assertTrue(r3.getBoolean("ok"));
        assertEquals("native_git_packfile", r3.getString("transport"));
        assertEquals("ffffffffffffffffffffffffffffffffffffffff", r3.getString("commit_sha"));
    }

    @Test
    public void test21_publicDebugKeystoresAllowedWhilePrivateSecretsBlocked() throws Exception {
        // Public debug/test keystores must be permitted for GitHub push & re-import
        assertFalse(ProjectManagerAndScaffolder.isBlockedSecret("app/testkey_untrusted.jks"));
        assertFalse(ProjectManagerAndScaffolder.isBlockedSecret("app/debug.keystore"));
        assertFalse(ProjectManagerAndScaffolder.isBlockedSecret("app/testkey.jks"));
        assertFalse(ProjectManagerAndScaffolder.isBlockedSecret("testkey_untrusted.jks"));

        // Private release keystores, signing dirs, and credential files must stay strictly blocked
        assertTrue(ProjectManagerAndScaffolder.isBlockedSecret("app/release.jks"));
        assertTrue(ProjectManagerAndScaffolder.isBlockedSecret("app/prod_signing.keystore"));
        assertTrue(ProjectManagerAndScaffolder.isBlockedSecret("app/upload_key.p12"));
        assertTrue(ProjectManagerAndScaffolder.isBlockedSecret("keystore.properties"));
        assertTrue(ProjectManagerAndScaffolder.isBlockedSecret(".signing/testkey_untrusted.jks"));

        JSONObject proj = mProjects.createProject("user_keys", "KeyFilterApp", "com.test.keys", "kotlin", "xml", "kotlin_xml", null);
        File projDir = new File(proj.getString("source_location"));
        ProjectManagerAndScaffolder.writeText(new File(projDir, "app/testkey_untrusted.jks"), "public-debug-jks");
        ProjectManagerAndScaffolder.writeText(new File(projDir, "app/release.jks"), "private-release-jks");
        ProjectManagerAndScaffolder.writeText(new File(projDir, "local.properties"), "sdk.dir=/tmp/sdk");

        List<JSONObject> gitFiles = mProjects.listAllProjectFilesForGit(projDir);
        boolean sawPublicDebugKey = false;
        boolean sawPrivateReleaseKey = false;
        boolean sawLocalProps = false;
        for (JSONObject f : gitFiles) {
            String p = f.optString("path");
            if ("app/testkey_untrusted.jks".equals(p)) sawPublicDebugKey = true;
            if ("app/release.jks".equals(p)) sawPrivateReleaseKey = true;
            if ("local.properties".equals(p)) sawLocalProps = true;
        }
        assertTrue("Expected app/testkey_untrusted.jks to be included for GitHub staging", sawPublicDebugKey);
        assertFalse("Expected app/release.jks to remain blocked", sawPrivateReleaseKey);
        assertFalse("Expected local.properties to remain excluded", sawLocalProps);

        // resolveSafeProjectFile must allow testkey_untrusted.jks and reject release.jks
        assertTrue(mProjects.resolveSafeProjectFile(projDir, "app/testkey_untrusted.jks").isFile());
        try {
            mProjects.resolveSafeProjectFile(projDir, "app/release.jks");
            fail("Expected SecurityException for private release keystore");
        } catch (SecurityException expected) {
            // expected
        }
    }
}
