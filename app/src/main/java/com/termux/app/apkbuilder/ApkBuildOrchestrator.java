package com.termux.app.apkbuilder;

import android.content.Context;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.shared.termux.TermuxConstants;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-End Android Build Orchestrator enforcing the complete 18-state Build Pipeline.
 */
public final class ApkBuildOrchestrator {

    public interface GradleCompilerBackend {
        @NonNull
        File compile(@NonNull String buildJobId, @NonNull File projectDir, @NonNull String buildType,
                     @NonNull String outputFormat, @NonNull JSONObject manifest, @NonNull Map<String, String> buildEnv,
                     boolean useOfflineFlag, @NonNull AtomicBoolean cancelFlag, @NonNull LogSink logSink) throws Exception;
    }

    public interface LogSink {
        void log(@NonNull String level, @NonNull String line);
    }

    public static final class ActiveJobControl {
        public final String buildJobId;
        public final String projectId;
        public final String projectName;
        public final String buildType;
        public final String outputFormat;
        public final long startedAtMs;
        public final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        public volatile BuildPipelineState currentState = BuildPipelineState.CREATED;
        public volatile String lastDetail = "Starting background build...";
        public volatile int lastProgress = 5;
        public volatile Process activeProcess;
        public volatile Future<?> future;

        ActiveJobControl(@NonNull String buildJobId, @NonNull String projectId,
                         @NonNull String projectName, @NonNull String buildType, @NonNull String outputFormat) {
            this.buildJobId = buildJobId;
            this.projectId = projectId;
            this.projectName = projectName;
            this.buildType = buildType;
            this.outputFormat = outputFormat;
            this.startedAtMs = System.currentTimeMillis();
        }

        @NonNull
        public JSONObject toSnapshotJson() {
            JSONObject obj = new JSONObject();
            try {
                BuildPipelineState st = currentState;
                obj.put("build_job_id", buildJobId);
                obj.put("project_id", projectId);
                obj.put("project_name", projectName);
                obj.put("build_type", buildType);
                obj.put("output_format", outputFormat);
                obj.put("state", st.name());
                obj.put("label", st.getDisplayLabel());
                obj.put("detail", lastDetail != null ? lastDetail : st.getDisplayLabel());
                obj.put("progress", lastProgress);
                obj.put("started_at", startedAtMs);
                obj.put("elapsed_ms", Math.max(0L, System.currentTimeMillis() - startedAtMs));
                obj.put("is_running", !st.isTerminal());
            } catch (Exception ignored) {
            }
            return obj;
        }
    }

    private static volatile ApkBuildOrchestrator sInstance;
    private static final ConcurrentHashMap<String, Process> ACTIVE_GRADLE_PROCESSES = new ConcurrentHashMap<>();

    private final Context mContext;
    private final ApkBuilderDatabaseHelper mDb;
    private final GlobalResourceCacheManager mCache;
    private final ResourceDownloaderAndProvisioner mProvisioner;
    private final ApkSigningAndAnalyzerManager mSigningAndAnalyzer;
    private final GradleCompilerBackend mCompilerBackend;
    private final File mLogsDir;

    private static ThreadFactory createNonDaemonFactory(@NonNull String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.getAndIncrement());
            t.setDaemon(false);
            return t;
        };
    }

    private final ExecutorService mPrepExecutor = Executors.newCachedThreadPool(createNonDaemonFactory("ApkBuilder-Prep"));
    private final ExecutorService mCompileQueue = Executors.newSingleThreadExecutor(createNonDaemonFactory("ApkBuilder-Compile"));
    private final ConcurrentHashMap<String, ActiveJobControl> mActiveJobs = new ConcurrentHashMap<>();

    private volatile long mBuildTimeoutSeconds = 1800L;
    private volatile boolean mPreferOfflineWhenCached = true;

    public static ApkBuildOrchestrator getInstance(@NonNull Context context) {
        if (sInstance == null) {
            synchronized (ApkBuildOrchestrator.class) {
                if (sInstance == null) {
                    Context appCtx = context.getApplicationContext();
                    ApkBuilderDatabaseHelper db = ApkBuilderDatabaseHelper.getInstance(appCtx);
                    GlobalResourceCacheManager cache = GlobalResourceCacheManager.getInstance(appCtx);
                    ResourceDownloaderAndProvisioner prov = new ResourceDownloaderAndProvisioner(db, cache);
                    ApkSigningAndAnalyzerManager sign = new ApkSigningAndAnalyzerManager(appCtx);
                    sInstance = new ApkBuildOrchestrator(appCtx, db, cache, prov, sign, new RealTermuxGradleCompiler());
                }
            }
        }
        return sInstance;
    }

    public ApkBuildOrchestrator(@NonNull Context context, @NonNull ApkBuilderDatabaseHelper db,
                                @NonNull GlobalResourceCacheManager cache, @NonNull ResourceDownloaderAndProvisioner provisioner,
                                @NonNull ApkSigningAndAnalyzerManager signingAndAnalyzer, @NonNull GradleCompilerBackend compilerBackend) {
        this.mContext = context.getApplicationContext();
        this.mDb = db;
        this.mCache = cache;
        this.mProvisioner = provisioner;
        this.mSigningAndAnalyzer = signingAndAnalyzer;
        this.mCompilerBackend = compilerBackend;
        this.mLogsDir = new File(context.getFilesDir(), "apkbuilder_logs");
        if (!mLogsDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mLogsDir.mkdirs();
        }
    }

    public long getBuildTimeoutSeconds() { return mBuildTimeoutSeconds; }
    public void setBuildTimeoutSeconds(long seconds) { this.mBuildTimeoutSeconds = Math.max(60L, seconds); }
    public void setPreferOfflineWhenCached(boolean prefer) { this.mPreferOfflineWhenCached = prefer; }
    public boolean isPreferOfflineWhenCached() { return mPreferOfflineWhenCached; }

    @NonNull
    public JSONObject startBuildAsync(@NonNull String ownerId, @NonNull String projectId,
                                      @NonNull String buildType, @NonNull String outputFormat) throws Exception {
        JSONObject project = mDb.getProject(projectId, ownerId);
        if (project == null) throw new IllegalArgumentException("Project not found: " + projectId);

        String cleanBuildType = "release".equalsIgnoreCase(buildType) ? "release" : "debug";
        String cleanFormat = "aab".equalsIgnoreCase(outputFormat) ? "aab" : "apk";
        String jobId = "bld_" + UUID.randomUUID().toString().substring(0, 12);
        File logFile = new File(mLogsDir, jobId + ".log");

        mDb.createBuildJob(jobId, projectId, ownerId, cleanBuildType, cleanFormat, logFile.getAbsolutePath());
        String projName = project.optString("name", projectId);
        ActiveJobControl ctrl = new ActiveJobControl(jobId, projectId, projName, cleanBuildType, cleanFormat);
        mActiveJobs.put(jobId, ctrl);

        ApkBuildForegroundService.notifyBuildStarted(mContext, jobId, projName);
        ctrl.future = mPrepExecutor.submit(() -> runFullBuildPipeline(ownerId, project, ctrl, cleanBuildType, cleanFormat, logFile));

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("build_job_id", jobId);
        resp.put("project_id", projectId);
        resp.put("status", BuildPipelineState.CREATED.name());
        return resp;
    }

    @NonNull
    public JSONObject runBuildSynchronously(@NonNull String ownerId, @NonNull String projectId,
                                            @NonNull String buildType, @NonNull String outputFormat) throws Exception {
        JSONObject project = mDb.getProject(projectId, ownerId);
        if (project == null) throw new IllegalArgumentException("Project not found: " + projectId);

        String cleanBuildType = "release".equalsIgnoreCase(buildType) ? "release" : "debug";
        String cleanFormat = "aab".equalsIgnoreCase(outputFormat) ? "aab" : "apk";
        String jobId = "bld_" + UUID.randomUUID().toString().substring(0, 12);
        File logFile = new File(mLogsDir, jobId + ".log");

        mDb.createBuildJob(jobId, projectId, ownerId, cleanBuildType, cleanFormat, logFile.getAbsolutePath());
        ActiveJobControl ctrl = new ActiveJobControl(jobId, projectId, project.optString("name", projectId), cleanBuildType, cleanFormat);
        mActiveJobs.put(jobId, ctrl);
        runFullBuildPipeline(ownerId, project, ctrl, cleanBuildType, cleanFormat, logFile);
        JSONObject job = mDb.getBuildJob(jobId);
        return job != null ? job : new JSONObject().put("id", jobId).put("status", ctrl.currentState.name());
    }

    public boolean hasActiveBuilds() {
        for (ActiveJobControl ctrl : mActiveJobs.values()) {
            if (!ctrl.currentState.isTerminal()) return true;
        }
        return false;
    }

    @NonNull
    public List<JSONObject> getActiveBuildSnapshots() {
        List<JSONObject> out = new ArrayList<>();
        for (ActiveJobControl ctrl : mActiveJobs.values()) {
            if (!ctrl.currentState.isTerminal()) {
                out.add(ctrl.toSnapshotJson());
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.optLong("started_at", 0L), a.optLong("started_at", 0L)));
        return out;
    }

    public boolean cancelBuild(@NonNull String buildJobId) {
        ActiveJobControl ctrl = mActiveJobs.get(buildJobId);
        if (ctrl == null) return false;
        ctrl.cancelFlag.set(true);
        Process liveProc = ACTIVE_GRADLE_PROCESSES.remove(buildJobId);
        if (liveProc != null) {
            try { liveProc.destroyForcibly(); } catch (Exception ignored) {}
        }
        if (ctrl.activeProcess != null) {
            try { ctrl.activeProcess.destroyForcibly(); } catch (Exception ignored) {}
        }
        if (ctrl.future != null) ctrl.future.cancel(true);
        if (!ctrl.currentState.isTerminal()) {
            transitionState(ctrl, BuildPipelineState.CANCELLED, "CANCELLED", "Cancelled by user");
        }
        return true;
    }

    @NonNull
    public String readBuildLog(@NonNull String buildJobId) {
        JSONObject job = mDb.getBuildJob(buildJobId);
        if (job == null) return "";
        String path = job.optString("log_path", "");
        if (path.isEmpty()) return "";
        return readFullLogEndToEnd(new File(path));
    }

    /**
     * Reads the complete build log end-to-end (up to 4 MB). If a log ever exceeds 4 MB,
     * preserves the start AND the complete tail so the final failure / What went wrong block
     * is never truncated.
     */
    @NonNull
    public static String readFullLogEndToEnd(@NonNull File logFile) {
        if (!logFile.isFile()) return "";
        final long maxTotalBytes = 4L * 1024L * 1024L;
        final int headKeep = 512 * 1024;
        final int tailKeep = 3 * 1024 * 1024;
        long len = logFile.length();
        try (FileInputStream fis = new FileInputStream(logFile)) {
            if (len <= maxTotalBytes) {
                byte[] buf = new byte[(int) len];
                int off = 0;
                while (off < buf.length) {
                    int r = fis.read(buf, off, buf.length - off);
                    if (r <= 0) break;
                    off += r;
                }
                return new String(buf, 0, off, StandardCharsets.UTF_8);
            }
            byte[] head = new byte[headKeep];
            int hOff = 0;
            while (hOff < headKeep) {
                int r = fis.read(head, hOff, headKeep - hOff);
                if (r <= 0) break;
                hOff += r;
            }
            long skipBytes = len - headKeep - tailKeep;
            if (skipBytes > 0) {
                long skipped = 0;
                while (skipped < skipBytes) {
                    long s = fis.skip(skipBytes - skipped);
                    if (s <= 0) break;
                    skipped += s;
                }
            }
            byte[] tail = new byte[tailKeep];
            int tOff = 0;
            while (tOff < tailKeep) {
                int r = fis.read(tail, tOff, tailKeep - tOff);
                if (r <= 0) break;
                tOff += r;
            }
            return new String(head, 0, hOff, StandardCharsets.UTF_8)
                + "\n... [middle " + (skipBytes / 1024) + " KB omitted; showing full start & end] ...\n"
                + new String(tail, 0, tOff, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Extracts the complete "What went wrong" diagnostic block from a build log:
     * failed tasks, compiler/AAPT/linker errors, FAILURE header, * Where:, full * What went wrong:,
     * * Exception is:, [ERROR] lines, and BUILD FAILED summary.
     */
    @NonNull
    public static String extractWhatWentWrong(@Nullable String fullLog, @Nullable String errorSummary) {
        StringBuilder out = new StringBuilder();
        String raw = fullLog != null ? fullLog : "";
        String[] lines = raw.split("\\r?\\n");

        List<String> compilerAndTaskErrors = new ArrayList<>();
        int failureStartIdx = -1;
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            String stripped = ln.replaceFirst("^\\[[A-Z0-9:_-]+\\]\\s*", "");
            if (stripped.startsWith("FAILURE: Build failed with an exception")
                    || stripped.startsWith("* What went wrong:")
                    || stripped.startsWith("* Where:")) {
                if (failureStartIdx < 0) failureStartIdx = i;
            }
        }

        int scanEnd = failureStartIdx >= 0 ? failureStartIdx : lines.length;
        for (int i = 0; i < scanEnd; i++) {
            String ln = lines[i];
            String stripped = ln.replaceFirst("^\\[[A-Z0-9:_-]+\\]\\s*", "");
            String low = stripped.toLowerCase(Locale.US);
            boolean isFailedTask = stripped.startsWith("> Task ") && stripped.endsWith("FAILED");
            boolean isCompilerErr = stripped.startsWith("e: ")
                || stripped.matches("^/.+\\.(?:java|kt|c|cpp|h|hpp|xml):\\d+.*(?:error:|ERROR:|fatal error:).*")
                || low.contains("cannot link executable")
                || low.contains("syntax error:")
                || stripped.startsWith("ERROR:")
                || ln.startsWith("[ERROR]")
                || ln.startsWith("[COMPAT:ERROR]");
            if (isFailedTask || isCompilerErr) {
                compilerAndTaskErrors.add(ln);
                if (isCompilerErr && !isFailedTask) {
                    for (int k = 1; k <= 3 && (i + k) < scanEnd; k++) {
                        String nextLn = lines[i + k];
                        String nextStripped = nextLn.replaceFirst("^\\[[A-Z0-9:_-]+\\]\\s*", "");
                        if (nextStripped.trim().isEmpty() || nextStripped.startsWith("> Task ") || nextStripped.startsWith("FAILURE:")) {
                            break;
                        }
                        if (nextStripped.contains("^") || nextStripped.startsWith("  ") || nextStripped.startsWith("\t")
                                || nextStripped.startsWith("symbol:") || nextStripped.startsWith("location:")) {
                            compilerAndTaskErrors.add(nextLn);
                            i++;
                        } else {
                            break;
                        }
                    }
                }
            }
        }

        if (!compilerAndTaskErrors.isEmpty()) {
            for (String el : compilerAndTaskErrors) {
                out.append(el).append('\n');
            }
        }

        if (failureStartIdx >= 0) {
            if (out.length() > 0) out.append('\n');
            for (int i = failureStartIdx; i < lines.length; i++) {
                out.append(lines[i]).append('\n');
            }
        } else {
            for (String ln : lines) {
                if (ln.startsWith("[ERROR]") || ln.contains("FAILED") || ln.contains("Exception:")) {
                    if (out.indexOf(ln) < 0) out.append(ln).append('\n');
                }
            }
        }

        String summary = errorSummary != null ? errorSummary.trim() : "";
        if (!summary.isEmpty() && out.indexOf(summary) < 0) {
            if (out.length() > 0) out.append('\n');
            out.append("[ERROR] ").append(summary).append('\n');
        }
        return out.toString().trim();
    }

    private void runFullBuildPipeline(@NonNull String ownerId, @NonNull JSONObject project,
                                      @NonNull ActiveJobControl ctrl, @NonNull String buildType,
                                      @NonNull String outputFormat, @NonNull File logFile) {
        List<String> leasedIds = Collections.emptyList();
        PowerManager.WakeLock pipelineWakeLock = acquirePipelineWakeLock();
        final long[] lastNotifUpdateMs = new long[]{0L};
        final int[] gradleTasksSeen = new int[]{0};
        try (PrintWriter logWriter = new PrintWriter(new FileWriter(logFile, true))) {
            LogSink sink = (level, line) -> {
                synchronized (logWriter) {
                    logWriter.println("[" + level + "] " + line);
                    logWriter.flush();
                }
                BuildEventBus.publishBuildLog(ctrl.buildJobId, level, line);
                maybeReportLiveCompileProgress(ctrl, level, line, lastNotifUpdateMs, gradleTasksSeen);
            };

            File projectDir = new File(project.optString("source_location"));
            if (!projectDir.isDirectory()) {
                throw new IOException("Project source directory does not exist: " + projectDir.getAbsolutePath());
            }

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.ANALYZING_REQUIREMENTS, "ANALYZING",
                "Inspecting Gradle, AGP, JDK, Android SDK, native tools, and project dependencies");
            sink.log("PIPELINE", "Analyzing project: " + project.optString("name"));

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.GENERATING_MANIFEST, "GENERATING_MANIFEST",
                "Building reproducible Build Requirements Manifest");
            JSONObject manifest = BuildRequirementDetector.analyzeProject(
                ctrl.projectId, projectDir, buildType, outputFormat, mCache);

            String manifestId = manifest.optString("manifest_id", "mf_" + ctrl.buildJobId);
            GlobalResourceCacheManager.writeAtomicText(
                new File(mCache.getCacheRoot(), "manifests/" + manifestId + ".json"), manifest.toString(2));
            sink.log("MANIFEST", "Generated " + manifestId
                + " | JDK=" + manifest.optJSONObject("java").optString("required_version")
                + " | Gradle=" + manifest.optJSONObject("gradle").optString("required_version")
                + " | AGP=" + manifest.optJSONObject("android_gradle_plugin").optString("required_version")
                + " | SDK=" + manifest.optJSONObject("android_sdk").optInt("compile_sdk"));

            JSONArray compat = manifest.optJSONArray("compatibility_issues");
            if (compat != null) {
                for (int i = 0; i < compat.length(); i++) {
                    JSONObject issue = compat.optJSONObject(i);
                    if (issue == null) continue;
                    sink.log("COMPAT:" + issue.optString("severity"), issue.optString("message"));
                    if ("ERROR".equals(issue.optString("severity"))) {
                        throw new IllegalStateException("Compatibility check failed: " + issue.optString("message"));
                    }
                }
            }

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.CHECKING_GLOBAL_CACHE, "CHECKING_CACHE",
                "Matching project requirements against global persistent build cache");

            ResourceDownloaderAndProvisioner.PreparationResult prep = mProvisioner.prepareForBuild(
                ctrl.buildJobId, ctrl.projectId, manifest, ctrl.cancelFlag,
                (nextState, detail) -> {
                    sink.log("PREP", nextState.name() + ": " + detail);
                    transitionState(ctrl, nextState, nextState.name(), detail);
                }
            );
            leasedIds = prep.leasedCacheIds;

            boolean useOffline = prep.offlineCompatible && mPreferOfflineWhenCached;
            manifest.put("ready_to_build", prep.readyToBuild);
            manifest.put("download_required", prep.cacheMisses > 0);
            manifest.put("offline_mode_used", useOffline);
            mDb.updateBuildJobManifest(ctrl.buildJobId, manifestId, manifest.toString(),
                prep.cacheHits, prep.cacheMisses, useOffline);

            if (!prep.readyToBuild || ctrl.currentState != BuildPipelineState.READY_TO_BUILD) {
                throw new IllegalStateException("Pre-build resource preparation failed — compilation aborted before starting: " + prep.errorSummary);
            }

            sink.log("READY", "BUILD ENVIRONMENT READY | Reused=" + prep.cacheHits + ", Newly cached=" + prep.cacheMisses + ", Offline=" + useOffline);

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.QUEUED, "READY", "Queued on dedicated build worker");

            Future<File> compileFuture = mCompileQueue.submit(() -> {
                checkCancelled(ctrl);
                transitionState(ctrl, BuildPipelineState.COMPILING, "READY",
                    "Executing Gradle " + buildType + " " + outputFormat.toUpperCase(Locale.US) + " build");
                return mCompilerBackend.compile(
                    ctrl.buildJobId, projectDir, buildType, outputFormat, manifest,
                    buildSharedCacheEnvironment(manifest), useOffline, ctrl.cancelFlag, sink);
            });

            File compiledArtifact = compileFuture.get(mBuildTimeoutSeconds, TimeUnit.SECONDS);

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.PACKAGING, "READY", "Packaging build output");
            if (!compiledArtifact.isFile() || compiledArtifact.length() == 0) {
                throw new IOException("Compilation completed but no valid artifact was produced");
            }

            File outDir = new File(mSigningAndAnalyzer.getArtifactsRoot(), ownerId + "/" + ctrl.projectId + "/" + ctrl.buildJobId);
            if (!outDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                outDir.mkdirs();
            }
            long buildCompletedMs = System.currentTimeMillis();
            String timestampedName = buildTimestampedArtifactName(compiledArtifact.getName(), outputFormat, buildCompletedMs);
            File finalArtifact = new File(outDir, timestampedName);
            copyFile(compiledArtifact, finalArtifact);

            if ("release".equals(buildType)) {
                checkCancelled(ctrl);
                transitionState(ctrl, BuildPipelineState.SIGNING, "READY",
                    "Signing release " + outputFormat.toUpperCase(Locale.US) + " using isolated project keystore");
                finalArtifact = mSigningAndAnalyzer.signReleaseArtifact(ownerId, ctrl.projectId, finalArtifact, outputFormat);
                sink.log("SIGN", "Signed release artifact: " + finalArtifact.getName());
            }

            checkCancelled(ctrl);
            transitionState(ctrl, BuildPipelineState.VERIFYING_ARTIFACT, "READY",
                "Inspecting APK/AAB structure, manifest, permissions, certificate, and SHA-256");
            JSONObject artifactMeta = mSigningAndAnalyzer.analyzeArtifact(finalArtifact, outputFormat);
            if (!artifactMeta.optBoolean("verified_structure", false)) {
                throw new IOException("Artifact verification failed: missing AndroidManifest.xml inside " + finalArtifact.getName());
            }
            String formattedTs = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(buildCompletedMs));
            artifactMeta.put("build_timestamp", formattedTs);
            artifactMeta.put("build_timestamp_ms", buildCompletedMs);

            JSONObject artifactRec = new JSONObject();
            artifactRec.put("id", "art_" + UUID.randomUUID().toString().substring(0, 10));
            artifactRec.put("build_job_id", ctrl.buildJobId);
            artifactRec.put("project_id", ctrl.projectId);
            artifactRec.put("owner_id", ownerId);
            artifactRec.put("artifact_type", outputFormat);
            artifactRec.put("storage_location", finalArtifact.getAbsolutePath());
            artifactRec.put("file_size", finalArtifact.length());
            artifactRec.put("sha256", artifactMeta.optString("sha256"));
            artifactRec.put("verification_status", "VERIFIED");
            artifactRec.put("metadata", artifactMeta);
            artifactRec.put("created_at", buildCompletedMs);
            mDb.insertArtifact(artifactRec);

            transitionState(ctrl, BuildPipelineState.SUCCESS, "READY",
                "Verified " + outputFormat.toUpperCase(Locale.US) + " ready (" + finalArtifact.getName() + ")");
            sink.log("SUCCESS", "Build succeeded! Artifact=" + finalArtifact.getAbsolutePath());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (!ctrl.currentState.isTerminal()) transitionState(ctrl, BuildPipelineState.CANCELLED, "CANCELLED", "Build cancelled");
        } catch (Exception e) {
            String err = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            if (ctrl.cancelFlag.get()) {
                if (!ctrl.currentState.isTerminal()) transitionState(ctrl, BuildPipelineState.CANCELLED, "CANCELLED", "Build cancelled by user");
            } else if (!ctrl.currentState.isTerminal()) {
                transitionState(ctrl, BuildPipelineState.FAILED, "FAILED", err);
            }
            BuildEventBus.publishBuildLog(ctrl.buildJobId, "ERROR", err);
        } finally {
            ACTIVE_GRADLE_PROCESSES.remove(ctrl.buildJobId);
            for (String cid : leasedIds) mCache.releaseLease(cid);
            mActiveJobs.remove(ctrl.buildJobId);
            ApkBuildForegroundService.notifyBuildFinished(
                mContext, ctrl.buildJobId, ctrl.projectName, ctrl.currentState.name(), ctrl.lastDetail);
            releasePipelineWakeLock(pipelineWakeLock);
        }
    }

    @Nullable
    private PowerManager.WakeLock acquirePipelineWakeLock() {
        try {
            PowerManager pm = (PowerManager) mContext.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "termux:apkbuilder-pipeline-wl");
                wl.setReferenceCounted(false);
                wl.acquire(Math.max(300_000L, (mBuildTimeoutSeconds + 120L) * 1000L));
                return wl;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void releasePipelineWakeLock(@Nullable PowerManager.WakeLock wl) {
        if (wl == null) return;
        try {
            if (wl.isHeld()) wl.release();
        } catch (Exception ignored) {
        }
    }

    private void maybeReportLiveCompileProgress(@NonNull ActiveJobControl ctrl,
                                                @NonNull String level,
                                                @NonNull String line,
                                                @NonNull long[] lastNotifMs,
                                                @NonNull int[] gradleTasksSeen) {
        if (!"GRADLE".equals(level) || ctrl.currentState != BuildPipelineState.COMPILING) return;
        String trimmed = line.trim();
        String liveDetail = null;
        int pct = ctrl.lastProgress;

        if (trimmed.startsWith("> Task ")) {
            gradleTasksSeen[0]++;
            liveDetail = trimmed.substring("> Task ".length()).trim();
            pct = Math.min(93, 70 + (gradleTasksSeen[0] / 6));
        } else if (trimmed.startsWith("[") && trimmed.contains("/")) {
            int close = trimmed.indexOf(']');
            int slash = trimmed.indexOf('/');
            if (close > slash && slash > 1 && close < 14) {
                try {
                    int cur = Integer.parseInt(trimmed.substring(1, slash).trim());
                    int tot = Integer.parseInt(trimmed.substring(slash + 1, close).trim());
                    if (tot > 0 && cur >= 0 && cur <= tot) {
                        pct = Math.min(93, 74 + Math.round((cur * 16.0f) / tot));
                        liveDetail = "Native C/C++ " + trimmed.substring(0, close + 1);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (liveDetail == null) return;

        long now = System.currentTimeMillis();
        if (now - lastNotifMs[0] < 1200L) return;
        lastNotifMs[0] = now;
        synchronized (ctrl) {
            ctrl.lastDetail = liveDetail;
            ctrl.lastProgress = Math.max(ctrl.lastProgress, pct);
        }
        ApkBuildForegroundService.notifyBuildProgress(mContext, ctrl.buildJobId, liveDetail, ctrl.lastProgress);
    }

    private void checkCancelled(@NonNull ActiveJobControl ctrl) throws InterruptedException {
        if (ctrl.cancelFlag.get() || Thread.currentThread().isInterrupted()) throw new InterruptedException("Build cancelled");
    }

    private void transitionState(@NonNull ActiveJobControl ctrl, @NonNull BuildPipelineState next,
                                 @NonNull String prepStatus, @NonNull String detail) {
        synchronized (ctrl) {
            ctrl.currentState = ctrl.currentState.requireTransitionTo(next);
            ctrl.lastDetail = detail;
            ctrl.lastProgress = next.getNominalProgress();
        }
        String errSummary = (next == BuildPipelineState.FAILED || next == BuildPipelineState.CANCELLED) ? detail : "";
        mDb.updateBuildJobState(ctrl.buildJobId, next, prepStatus, errSummary);
        BuildEventBus.publishBuildState(ctrl.buildJobId, ctrl.projectId, next, detail);
        ApkBuildForegroundService.notifyBuildProgress(mContext, ctrl.buildJobId, next.getDisplayLabel(), next.getNominalProgress());
    }

    @NonNull
    public Map<String, String> buildSharedCacheEnvironment(@NonNull JSONObject manifest) {
        Map<String, String> env = new LinkedHashMap<>();
        File cacheRoot = mCache.getCacheRoot();
        File sdkRoot = new File(cacheRoot, "android-sdk");
        File gradleHome = new File(cacheRoot, "gradle");
        int javaVer = 17;
        JSONObject jObj = manifest.optJSONObject("java");
        if (jObj != null) {
            try { javaVer = Integer.parseInt(jObj.optString("required_version", "17")); } catch (NumberFormatException ignored) {}
        }
        String javaHome = BuildRequirementDetector.resolveJavaHome(javaVer);
        String prefix = TermuxConstants.TERMUX_PREFIX_DIR_PATH;

        env.put("PREFIX", prefix);
        env.put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
        env.put("TMPDIR", TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH);
        env.put("APKBUILDER_CACHE_DIR", cacheRoot.getAbsolutePath());
        env.put("ANDROID_HOME", sdkRoot.getAbsolutePath());
        env.put("ANDROID_SDK_ROOT", sdkRoot.getAbsolutePath());
        env.put("GRADLE_USER_HOME", gradleHome.getAbsolutePath());
        env.put("JAVA_HOME", javaHome);
        env.put("PATH", javaHome + "/bin:" + sdkRoot.getAbsolutePath() + "/platform-tools:"
            + prefix + "/bin:" + (System.getenv("PATH") != null ? System.getenv("PATH") : "/usr/bin:/bin"));
        return env;
    }

    /**
     * Ensures every exported APK/AAB filename carries a sortable yyyyMMdd_HHmmss build timestamp
     * before its extension (without double-stamping filenames that already end with a timestamp).
     */
    @NonNull
    public static String buildTimestampedArtifactName(@NonNull String originalName,
                                                      @NonNull String outputFormat,
                                                      long epochMs) {
        String clean = originalName.trim();
        String expectedExt = "aab".equalsIgnoreCase(outputFormat) ? ".aab" : ".apk";
        if (clean.isEmpty()) {
            clean = "app" + expectedExt;
        }
        String base = clean;
        String ext = expectedExt;
        int dot = clean.lastIndexOf('.');
        if (dot > 0) {
            base = clean.substring(0, dot);
            ext = clean.substring(dot);
        }
        // Avoid double-stamping if Gradle already appended _yyyyMMdd_HHmmss or -yyyyMMdd-HHmmss
        if (base.matches(".*[_-]\\d{8}[_-]\\d{6}(?:[_-]signed)?$")) {
            return base + ext;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(epochMs));
        return base + "_" + stamp + ext;
    }

    private static void copyFile(@NonNull File src, @NonNull File dst) throws IOException {
        try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
            fos.flush();
        }
    }

    public static final class RealTermuxGradleCompiler implements GradleCompilerBackend {
        @NonNull
        @Override
        public File compile(@NonNull String buildJobId, @NonNull File projectDir, @NonNull String buildType,
                            @NonNull String outputFormat, @NonNull JSONObject manifest, @NonNull Map<String, String> buildEnv,
                            boolean useOfflineFlag, @NonNull AtomicBoolean cancelFlag, @NonNull LogSink logSink) throws Exception {
            long compileStartMs = System.currentTimeMillis() - 1000L;
            String task = resolveGradleBuildTask(projectDir, buildType, outputFormat);

            File gradlew = new File(projectDir, "gradlew");
            File termuxSh = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin/sh");
            List<String> args = new ArrayList<>();
            if (gradlew.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                gradlew.setExecutable(true, false);
                if (termuxSh.isFile() && termuxSh.canExecute()) {
                    args.add(termuxSh.getAbsolutePath());
                    args.add("./gradlew");
                } else {
                    args.add("./gradlew");
                }
            } else {
                File termuxGradle = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin/gradle");
                args.add(termuxGradle.isFile() ? termuxGradle.getAbsolutePath() : "gradle");
            }
            args.add(task);
            args.add("--no-daemon");
            args.add("--build-cache");
            args.add("--console=plain");

            boolean canUseGradleOffline = useOfflineFlag && hasCachedGradleArtifacts(buildEnv.get("GRADLE_USER_HOME"), manifest);
            if (canUseGradleOffline) {
                args.add("--offline");
            } else if (useOfflineFlag) {
                String agpVer = manifest.optJSONObject("android_gradle_plugin") != null
                    ? manifest.optJSONObject("android_gradle_plugin").optString("required_version", "") : "";
                logSink.log("GRADLE", "AGP/Maven artifacts for " + agpVer
                    + " are not yet populated in GRADLE_USER_HOME/caches/modules-2; running online to populate persistent global cache.");
            }

            File termuxAapt2 = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "bin/aapt2");
            if (termuxAapt2.isFile()) {
                if (!GlobalResourceCacheManager.isBinaryRunnable(termuxAapt2, "version")) {
                    logSink.log("GRADLE", "Detected non-runnable Termux aapt2 (likely outdated libc++); auto-upgrading libc++ & aapt2...");
                    try {
                        ProcessBuilder healPb = new ProcessBuilder(
                            TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/bin/bash", "-c",
                            ResourceDownloaderAndProvisioner.DefaultTermuxHttpTransport.buildAapt2VerifyAndHealCommand()
                        );
                        healPb.redirectErrorStream(true);
                        healPb.environment().putAll(buildEnv);
                        healPb.environment().put("DEBIAN_FRONTEND", "noninteractive");
                        Process hp = healPb.start();
                        try { hp.getOutputStream().close(); } catch (IOException ignored) {}
                        try (BufferedReader hbr = new BufferedReader(new InputStreamReader(hp.getInputStream(), StandardCharsets.UTF_8))) {
                            String hl;
                            while ((hl = hbr.readLine()) != null) logSink.log("AAPT2-HEAL", hl);
                        }
                        hp.waitFor();
                    } catch (Exception healEx) {
                        logSink.log("GRADLE", "aapt2 auto-heal warning: " + healEx.getMessage());
                    }
                }
                if (GlobalResourceCacheManager.isBinaryRunnable(termuxAapt2, "version")) {
                    args.add("-Pandroid.aapt2FromMavenOverride=" + termuxAapt2.getAbsolutePath());
                } else {
                    logSink.log("GRADLE", "Skipping broken Termux aapt2 override; letting Gradle resolve aapt2.");
                }
            }

            String sdkDir = buildEnv.get("ANDROID_HOME");
            if (sdkDir != null && !sdkDir.isEmpty()) {
                ProjectManagerAndScaffolder.writeText(new File(projectDir, "local.properties"),
                    "sdk.dir=" + sdkDir.replace("\\", "\\\\") + "\n");
                bridgeArm64NdkToolsIfNeeded(new File(sdkDir), logSink);
            }

            GradleRunResult runRes = runGradleProcess(buildJobId, args, projectDir, buildEnv, cancelFlag, logSink);
            if (runRes.exitCode != 0 && canUseGradleOffline && isOfflineCacheMissFailure(runRes.outputTail)) {
                logSink.log("GRADLE", "Offline build missed uncached transitive Maven/AAR dependencies; retrying online once to populate global cache...");
                List<String> onlineArgs = new ArrayList<>(args);
                onlineArgs.remove("--offline");
                runRes = runGradleProcess(buildJobId, onlineArgs, projectDir, buildEnv, cancelFlag, logSink);
            }
            if (runRes.exitCode != 0) {
                throw new IOException("Gradle task '" + task + "' failed with exit code " + runRes.exitCode);
            }

            File outputDir = new File(projectDir, "aab".equalsIgnoreCase(outputFormat)
                ? "app/build/outputs/bundle" : "app/build/outputs/apk");
            String ext = "aab".equalsIgnoreCase(outputFormat) ? ".aab" : ".apk";
            File newest = findNewestArtifact(outputDir, ext, compileStartMs);
            if (newest == null) {
                throw new IOException("Gradle succeeded but no newly compiled " + ext + " was found under " + outputDir.getAbsolutePath());
            }
            return newest;
        }

        private static final class GradleRunResult {
            final int exitCode;
            final String outputTail;

            GradleRunResult(int exitCode, @NonNull String outputTail) {
                this.exitCode = exitCode;
                this.outputTail = outputTail;
            }
        }

        @NonNull
        private static GradleRunResult runGradleProcess(@NonNull String buildJobId,
                                                        @NonNull List<String> args,
                                                        @NonNull File projectDir,
                                                        @NonNull Map<String, String> buildEnv,
                                                        @NonNull AtomicBoolean cancelFlag,
                                                        @NonNull LogSink logSink) throws Exception {
            logSink.log("GRADLE", "Running: " + String.join(" ", args));
            ProcessBuilder pb = new ProcessBuilder(args);
            pb.directory(projectDir);
            pb.redirectErrorStream(true);
            pb.environment().putAll(buildEnv);
            Process process = pb.start();
            ACTIVE_GRADLE_PROCESSES.put(buildJobId, process);
            try { process.getOutputStream().close(); } catch (IOException ignored) {}

            StringBuilder tail = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (cancelFlag.get()) {
                        process.destroyForcibly();
                        throw new InterruptedException("Gradle build cancelled by user");
                    }
                    logSink.log("GRADLE", line);
                    if (tail.length() > 16384) tail.delete(0, 8192);
                    tail.append(line).append('\n');
                }
                return new GradleRunResult(process.waitFor(), tail.toString());
            } finally {
                ACTIVE_GRADLE_PROCESSES.remove(buildJobId, process);
            }
        }

        public static boolean isOfflineCacheMissFailure(@Nullable String logOutput) {
            if (logOutput == null || logOutput.isEmpty()) return false;
            String lower = logOutput.toLowerCase(Locale.US);
            return lower.contains("available for offline mode")
                || lower.contains("no cached version")
                || lower.contains("offline mode");
        }

        public static boolean isX86_64Elf(@NonNull File file) {
            if (!file.isFile() || file.length() < 20) return false;
            byte[] hdr = new byte[20];
            try (FileInputStream fis = new FileInputStream(file)) {
                if (fis.read(hdr) < 20) return false;
            } catch (IOException e) {
                return false;
            }
            boolean isElf = hdr[0] == 0x7f && hdr[1] == 0x45 && hdr[2] == 0x4c && hdr[3] == 0x46;
            int machine = (hdr[18] & 0xff) | ((hdr[19] & 0xff) << 8);
            return isElf && machine == 62;
        }

        /**
         * Replaces x86_64 NDK llvm-strip binaries with a lightweight wrapper delegating to
         * Termux's native ARM64 llvm-strip so AGP stripDebugDebugSymbols succeeds cleanly
         * without `syntax error: unexpected '('` on ARM64 Android hosts.
         */
        public static boolean bridgeArm64NdkStripBinary(@NonNull File ndkStripBin,
                                                        @NonNull File nativeStripBin,
                                                        @NonNull String shPath) throws IOException {
            if (!ndkStripBin.isFile() || !isX86_64Elf(ndkStripBin) || !nativeStripBin.isFile()) {
                return false;
            }
            File backup = new File(ndkStripBin.getParentFile(), ndkStripBin.getName() + ".x86_64.bak");
            if (!backup.exists()) {
                //noinspection ResultOfMethodCallIgnored
                ndkStripBin.renameTo(backup);
            } else {
                //noinspection ResultOfMethodCallIgnored
                ndkStripBin.delete();
            }
            String wrapper = "#!" + shPath + "\nexec \"" + nativeStripBin.getAbsolutePath() + "\" \"$@\"\n";
            ProjectManagerAndScaffolder.writeText(ndkStripBin, wrapper);
            //noinspection ResultOfMethodCallIgnored
            ndkStripBin.setExecutable(true, false);
            return true;
        }

        /**
         * Resolves the targeted Gradle task. When a multi-module project contains an `app/`
         * Gradle module, prefixes with `:app:` so unrelated companion library modules (e.g.
         * `:shell-loader`) are not unnecessarily built during APK/AAB compilation.
         */
        @NonNull
        public static String resolveGradleBuildTask(@NonNull File projectDir,
                                                    @NonNull String buildType,
                                                    @NonNull String outputFormat) {
            String baseTask = "aab".equalsIgnoreCase(outputFormat)
                ? ("release".equalsIgnoreCase(buildType) ? "bundleRelease" : "bundleDebug")
                : ("release".equalsIgnoreCase(buildType) ? "assembleRelease" : "assembleDebug");
            File appDir = new File(projectDir, "app");
            if (new File(appDir, "build.gradle").isFile() || new File(appDir, "build.gradle.kts").isFile()) {
                return ":app:" + baseTask;
            }
            return baseTask;
        }

        private static void bridgeArm64NdkToolsIfNeeded(@NonNull File sdkRoot, @NonNull LogSink logSink) {
            String arch = System.getProperty("os.arch", "").toLowerCase(Locale.US);
            if (!arch.contains("aarch64") && !arch.contains("arm64")) return;
            String prefix = TermuxConstants.TERMUX_PREFIX_DIR_PATH;
            String shPath = new File(prefix, "bin/sh").isFile() ? (prefix + "/bin/sh") : "/system/bin/sh";
            bridgeArm64SdkAndNdkTools(sdkRoot, new File(prefix, "bin"), shPath, logSink);
        }

        /**
         * Bridges all x86_64 ELF NDK LLVM binutils (llvm-strip, llvm-objcopy, etc.) and
         * Android SDK CMake/Ninja binaries to their native ARM64 Termux equivalents.
         */
        public static int bridgeArm64SdkAndNdkTools(@NonNull File sdkRoot,
                                                    @NonNull File nativeBinDir,
                                                    @NonNull String shPath,
                                                    @Nullable LogSink logSink) {
            int bridgedCount = 0;

            // 1. Bridge NDK x86_64 LLVM binutils (llvm-strip, llvm-objcopy, etc.)
            File ndkParent = new File(sdkRoot, "ndk");
            if (ndkParent.isDirectory()) {
                String[][] ndkTools = new String[][] {
                    {"llvm-strip", "llvm-strip", "strip"},
                    {"llvm-objcopy", "llvm-objcopy", "objcopy"},
                    {"llvm-ar", "llvm-ar", "ar"},
                    {"llvm-ranlib", "llvm-ranlib", "ranlib"},
                    {"llvm-nm", "llvm-nm", "nm"},
                    {"llvm-readelf", "llvm-readelf", "readelf"},
                    {"llvm-objdump", "llvm-objdump", "objdump"}
                };
                File[] ndkDirs = ndkParent.listFiles();
                if (ndkDirs != null) {
                    for (File nd : ndkDirs) {
                        if (!nd.isDirectory()) continue;
                        File binDir = new File(nd, "toolchains/llvm/prebuilt/linux-x86_64/bin");
                        if (!binDir.isDirectory()) continue;
                        for (String[] spec : ndkTools) {
                            File targetBin = new File(binDir, spec[0]);
                            if (!targetBin.isFile() || !isX86_64Elf(targetBin)) continue;
                            File nativeBin = findFirstExistingFile(nativeBinDir, spec[1], spec[2]);
                            if (nativeBin == null) continue;
                            try {
                                if (bridgeArm64NdkStripBinary(targetBin, nativeBin, shPath)) {
                                    bridgedCount++;
                                    if (logSink != null) {
                                        logSink.log("GRADLE", "Bridged x86_64 NDK " + spec[0] + " (" + nd.getName() + ") -> " + nativeBin.getAbsolutePath());
                                    }
                                }
                            } catch (Exception e) {
                                if (logSink != null) {
                                    logSink.log("GRADLE", "NDK " + spec[0] + " bridge warning: " + e.getMessage());
                                }
                            }
                        }
                    }
                }
            }

            // 2. Bridge Android SDK CMake/Ninja x86_64 binaries (cmake/<ver>/bin/{cmake,ninja,ctest,cpack})
            File cmakeParent = new File(sdkRoot, "cmake");
            if (cmakeParent.isDirectory()) {
                String[] cmakeTools = new String[] {"cmake", "ninja", "ctest", "cpack"};
                File[] verDirs = cmakeParent.listFiles();
                if (verDirs != null) {
                    for (File vd : verDirs) {
                        if (!vd.isDirectory()) continue;
                        File binDir = new File(vd, "bin");
                        if (!binDir.isDirectory()) continue;
                        for (String tool : cmakeTools) {
                            File targetBin = new File(binDir, tool);
                            if (!targetBin.isFile() || !isX86_64Elf(targetBin)) continue;
                            File nativeBin = new File(nativeBinDir, tool);
                            if (!nativeBin.isFile()) continue;
                            try {
                                if (bridgeArm64NdkStripBinary(targetBin, nativeBin, shPath)) {
                                    bridgedCount++;
                                    if (logSink != null) {
                                        logSink.log("GRADLE", "Bridged x86_64 SDK " + tool + " (" + vd.getName() + ") -> " + nativeBin.getAbsolutePath());
                                    }
                                }
                            } catch (Exception e) {
                                if (logSink != null) {
                                    logSink.log("GRADLE", "SDK " + tool + " bridge warning: " + e.getMessage());
                                }
                            }
                        }
                    }
                }
            }
            return bridgedCount;
        }

        @Nullable
        private static File findFirstExistingFile(@NonNull File dir, @NonNull String primary, @NonNull String fallback) {
            File f1 = new File(dir, primary);
            if (f1.isFile()) return f1;
            File f2 = new File(dir, fallback);
            if (f2.isFile()) return f2;
            return null;
        }

        /**
         * Verifies that Gradle's persistent modules-2 cache actually contains the required
         * Android Gradle Plugin artifacts before enabling --offline mode.
         */
        public static boolean hasCachedGradleArtifacts(@Nullable String gradleUserHome, @NonNull JSONObject manifest) {
            if (gradleUserHome == null || gradleUserHome.trim().isEmpty()) return false;
            JSONObject agpObj = manifest.optJSONObject("android_gradle_plugin");
            String agpVer = agpObj != null ? agpObj.optString("required_version", "").trim() : "";
            if (agpVer.isEmpty()) return false;
            File agpDir = new File(gradleUserHome, "caches/modules-2/files-2.1/com.android.tools.build/gradle/" + agpVer);
            if (!agpDir.isDirectory()) return false;
            return containsJarOrPom(agpDir, 0);
        }

        private static boolean containsJarOrPom(@NonNull File dir, int depth) {
            if (depth > 4) return false;
            File[] kids = dir.listFiles();
            if (kids == null) return false;
            for (File k : kids) {
                if (k.isDirectory()) {
                    if (containsJarOrPom(k, depth + 1)) return true;
                } else if (k.length() > 0 && (k.getName().endsWith(".jar") || k.getName().endsWith(".pom"))) {
                    return true;
                }
            }
            return false;
        }

        @Nullable
        private static File findNewestArtifact(@NonNull File dir, @NonNull String ext, long minLastModifiedMs) {
            if (!dir.isDirectory()) return null;
            List<File> matches = new ArrayList<>();
            collectMatching(dir, ext, minLastModifiedMs, matches);
            if (matches.isEmpty()) return null;
            Collections.sort(matches, Comparator.comparingLong(File::lastModified).reversed());
            return matches.get(0);
        }

        private static void collectMatching(@NonNull File dir, @NonNull String ext, long minMs, @NonNull List<File> out) {
            File[] kids = dir.listFiles();
            if (kids == null) return;
            for (File k : kids) {
                if (k.isDirectory()) collectMatching(k, ext, minMs, out);
                else if (k.getName().endsWith(ext) && k.lastModified() >= minMs && k.length() > 0) out.add(k);
            }
        }
    }
}
