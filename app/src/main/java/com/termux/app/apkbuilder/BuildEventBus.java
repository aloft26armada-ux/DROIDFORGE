package com.termux.app.apkbuilder;

import androidx.annotation.NonNull;

import org.json.JSONObject;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Thread-safe, strictly non-blocking real-time event bus publishing backend build,
 * requirement, resource download, cache registration, and Gradle compilation events
 * to SSE clients and native Android listeners.
 *
 * CRITICAL: {@link #publish(String, JSONObject)} NEVER performs socket I/O or waits
 * on slow/paused background WebView listeners—preventing TCP backpressure from ever
 * stalling Gradle's stdout reader thread when the app is backgrounded or closed.
 */
public final class BuildEventBus {

    public interface EventListener {
        void onEvent(@NonNull String eventType, @NonNull JSONObject payload);
    }

    private static final class BusEvent {
        final String eventType;
        final JSONObject payload;

        BusEvent(@NonNull String eventType, @NonNull JSONObject payload) {
            this.eventType = eventType;
            this.payload = payload;
        }
    }

    private static final int MAX_QUEUE_SIZE = 2048;
    private static final CopyOnWriteArrayList<EventListener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final LinkedBlockingDeque<BusEvent> DISPATCH_QUEUE = new LinkedBlockingDeque<>(MAX_QUEUE_SIZE);
    private static volatile boolean sDispatcherStarted = false;

    private BuildEventBus() {}

    private static void ensureDispatcherStarted() {
        if (sDispatcherStarted) return;
        synchronized (BuildEventBus.class) {
            if (sDispatcherStarted) return;
            Thread t = new Thread(() -> {
                while (true) {
                    try {
                        BusEvent ev = DISPATCH_QUEUE.takeFirst();
                        for (EventListener listener : LISTENERS) {
                            try {
                                listener.onEvent(ev.eventType, ev.payload);
                            } catch (Exception ignored) {
                            }
                        }
                    } catch (InterruptedException ignored) {
                        // Keep bus alive for future background builds
                    } catch (Throwable ignored) {
                    }
                }
            }, "ApkBuilder-EventBus");
            t.setDaemon(true);
            t.start();
            sDispatcherStarted = true;
        }
    }

    public static void subscribe(@NonNull EventListener listener) {
        ensureDispatcherStarted();
        LISTENERS.addIfAbsent(listener);
    }

    public static void unsubscribe(@NonNull EventListener listener) {
        LISTENERS.remove(listener);
    }

    public static void publish(@NonNull String eventType, @NonNull JSONObject payload) {
        if (LISTENERS.isEmpty()) return;
        ensureDispatcherStarted();
        try {
            if (!payload.has("timestamp")) {
                payload.put("timestamp", System.currentTimeMillis());
            }
            if (!payload.has("event_type")) {
                payload.put("event_type", eventType);
            }
        } catch (Exception ignored) {
        }
        BusEvent ev = new BusEvent(eventType, payload);
        if (!DISPATCH_QUEUE.offerLast(ev)) {
            // Queue saturated (e.g. heavy background output): never block the build thread.
            // Drop oldest queued event to keep state transitions fresh.
            DISPATCH_QUEUE.pollFirst();
            DISPATCH_QUEUE.offerLast(ev);
        }
    }

    public static void publishBuildState(@NonNull String buildJobId,
                                         @NonNull String projectId,
                                         @NonNull BuildPipelineState state,
                                         @NonNull String detail) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("build_job_id", buildJobId);
            obj.put("project_id", projectId);
            obj.put("state", state.name());
            obj.put("label", state.getDisplayLabel());
            obj.put("progress", state.getNominalProgress());
            obj.put("detail", detail);
            publish("build_state", obj);
        } catch (Exception ignored) {
        }
    }

    public static void publishResourcePrep(@NonNull String buildJobId,
                                           @NonNull String resourceType,
                                           @NonNull String resourceName,
                                           @NonNull String version,
                                           @NonNull String status,
                                           long bytesDownloaded,
                                           long totalBytes,
                                           @NonNull String message) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("build_job_id", buildJobId);
            obj.put("resource_type", resourceType);
            obj.put("resource_name", resourceName);
            obj.put("version", version);
            obj.put("status", status);
            obj.put("bytes_downloaded", bytesDownloaded);
            obj.put("total_bytes", totalBytes);
            obj.put("message", message);
            publish("resource_prep", obj);
        } catch (Exception ignored) {
        }
    }

    public static void publishBuildLog(@NonNull String buildJobId,
                                       @NonNull String level,
                                       @NonNull String line) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("build_job_id", buildJobId);
            obj.put("level", level);
            obj.put("line", line);
            publish("build_log", obj);
        } catch (Exception ignored) {
        }
    }

    public static void publishGithubPushProgress(@NonNull String pushJobId,
                                                 @NonNull String ownerId,
                                                 @NonNull String phase,
                                                 int filesDone,
                                                 int filesTotal,
                                                 long bytesDone,
                                                 long bytesTotal,
                                                 int progressPercent,
                                                 @NonNull String message) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("push_job_id", pushJobId);
            obj.put("owner_id", ownerId);
            obj.put("phase", phase);
            obj.put("files_done", filesDone);
            obj.put("files_total", filesTotal);
            obj.put("bytes_done", bytesDone);
            obj.put("bytes_total", bytesTotal);
            obj.put("progress", Math.max(0, Math.min(100, progressPercent)));
            obj.put("message", message);
            publish("github_push", obj);
        } catch (Exception ignored) {
        }
    }

    public static void publishAiAgentEvent(@NonNull String sessionId,
                                           @NonNull String ownerId,
                                           @NonNull String kind,
                                           @NonNull JSONObject data) {
        try {
            JSONObject obj = new JSONObject(data.toString());
            obj.put("session_id", sessionId);
            obj.put("owner_id", ownerId);
            obj.put("kind", kind);
            publish("ai_agent_event", obj);
        } catch (Exception ignored) {
        }
    }
}
