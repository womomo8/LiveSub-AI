
package com.womomo8.livesub.translation;

import android.util.Log;

import com.womomo8.livesub.subtitle.SubtitleRecord;
import com.womomo8.livesub.subtitle.SubtitleRecordManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Coordinates asynchronous Chinese translation tasks.
 *
 * English subtitle records remain independent from this component.
 * Every translation task is bound to a session, generation,
 * subtitle ID, and English text version.
 */
public final class TranslationCoordinator implements AutoCloseable {

    private static final String TAG = "LiveSubTranslation";

    private static final String SOURCE_LANGUAGE = "en";
    private static final String TARGET_LANGUAGE = "zh-Hans";

    private static final int MAX_PENDING_TASKS = 2;

    /**
     * Replaceable translation engine boundary.
     *
     * The concrete implementation will be connected to the
     * VoxNexus native translation engine.
     */
    public interface Engine {

        String translate(
                String sourceText,
                String sourceLanguage,
                String targetLanguage
        ) throws Exception;

        void cancel();

        void close();
    }

    /**
     * Receives successfully persisted subtitle updates.
     *
     * The listener must not modify subtitle records directly.
     */
    public interface Listener {

        void onRecordUpdated(SubtitleRecord record);

        void onTranslationError(
                String taskId,
                String message
        );
    }

    private final Object lock = new Object();

    private final SubtitleRecordManager records;
    private final Engine engine;
    private final Listener listener;

    private final ThreadPoolExecutor executor;

    private final Map<String, TranslationTask> tasksBySubtitle =
            new HashMap<>();

    private String activeSessionId;
    private long activeGeneration = -1L;

    private boolean closed;

    public TranslationCoordinator(
            SubtitleRecordManager records,
            Engine engine,
            Listener listener) {

        if (records == null) {
            throw new IllegalArgumentException("records");
        }

        if (engine == null) {
            throw new IllegalArgumentException("engine");
        }

        if (listener == null) {
            throw new IllegalArgumentException("listener");
        }

        this.records = records;
        this.engine = engine;
        this.listener = listener;

        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "LiveSub-Translation"
            );

            thread.setDaemon(true);
            return thread;
        };

        executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(
                        MAX_PENDING_TASKS
                ),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * Activates one exact playback session.
     *
     * Tasks belonging to the previous session are cancelled.
     */
    public void setActiveSession(
            String sessionId,
            long generation) {

        if (sessionId == null
                || sessionId.trim().isEmpty()
                || generation < 0L) {
            throw new IllegalArgumentException(
                    "Invalid translation session"
            );
        }

        List<SubtitleRecord> changedRecords =
                new ArrayList<>();

        synchronized (lock) {
            if (closed) {
                return;
            }

            cancelAllTasksLocked(changedRecords);

            activeSessionId = sessionId;
            activeGeneration = generation;
        }

        notifyRecordsUpdated(changedRecords);
    }

    /**
     * Clears a session only when both identity fields match.
     */
    public void clearActiveSession(
            String sessionId,
            long generation) {

        List<SubtitleRecord> changedRecords =
                new ArrayList<>();

        synchronized (lock) {
            if (closed || activeSessionId == null) {
                return;
            }

            if (!activeSessionId.equals(sessionId)
                    || activeGeneration != generation) {
                return;
            }

            cancelAllTasksLocked(changedRecords);

            activeSessionId = null;
            activeGeneration = -1L;
        }

        notifyRecordsUpdated(changedRecords);
    }

    /**
     * Submits one stable or final English subtitle.
     *
     * Partial recognition text is deliberately excluded to avoid
     * wasting inference resources on rapidly changing text.
     */
    public boolean submit(SubtitleRecord record) {

        if (record == null) {
            return false;
        }

        if (record.englishText == null
                || record.englishText.trim().isEmpty()) {
            return false;
        }

        if (record.englishStatus
                != SubtitleRecord.EnglishStatus.STABLE
                && record.englishStatus
                != SubtitleRecord.EnglishStatus.FINAL) {
            return false;
        }

        if (record.chineseStatus
                == SubtitleRecord.ChineseStatus.SUCCESS
                && record.chineseText != null
                && !record.chineseText.trim().isEmpty()) {
            return false;
        }

        SubtitleRecord current =
                records.getById(record.subtitleId);

        if (!matchesRecord(current, record)) {
            return false;
        }

        SubtitleRecord queuedRecord = null;
        TranslationTask task;

        synchronized (lock) {

            if (closed
                    || activeSessionId == null
                    || !activeSessionId.equals(record.sessionId)
                    || activeGeneration != record.generation) {
                return false;
            }

            TranslationTask existing =
                    tasksBySubtitle.get(record.subtitleId);

            if (existing != null
                    && existing.subtitleVersion
                            == record.subtitleVersion
                    && existing.sourceText.equals(record.englishText)) {
                return true;
            }

            if (existing != null) {
                cancelTaskLocked(existing, true);
            }

            task = new TranslationTask(
                    UUID.randomUUID().toString(),
                    record.sessionId,
                    record.generation,
                    record.subtitleId,
                    record.subtitleVersion,
                    record.englishText,
                    SOURCE_LANGUAGE,
                    TARGET_LANGUAGE
            );

            boolean queued = records.applyTranslationResult(
                    task.sessionId,
                    task.generation,
                    task.subtitleId,
                    task.subtitleVersion,
                    null,
                    SubtitleRecord.ChineseStatus.QUEUED
            );

            if (!queued) {
                return false;
            }

            queuedRecord = records.getById(task.subtitleId);

            FutureTask<Void> future = new FutureTask<>(
                    () -> {
                        executeTask(task);
                        return null;
                    }
            );

            task.future = future;

            tasksBySubtitle.put(
                    task.subtitleId,
                    task
            );

            try {
                executor.execute(future);

            } catch (RejectedExecutionException error) {

                tasksBySubtitle.remove(task.subtitleId);

                records.applyTranslationResult(
                        task.sessionId,
                        task.generation,
                        task.subtitleId,
                        task.subtitleVersion,
                        null,
                        SubtitleRecord.ChineseStatus.FAILED
                );

                queuedRecord = records.getById(task.subtitleId);

                Log.w(TAG,
                        "Translation queue is full: "
                                + task.taskId,
                        error);

                notifyRecordUpdated(queuedRecord);

                notifyTranslationError(
                        task.taskId,
                        "TRANSLATION_QUEUE_FULL"
                );

                return false;
            }
        }

        notifyRecordUpdated(queuedRecord);

        Log.d(TAG,
                "Translation queued: taskId="
                        + task.taskId
                        + " subtitleId="
                        + task.subtitleId
                        + " version="
                        + task.subtitleVersion);

        return true;
    }

    private void executeTask(TranslationTask task) {

        synchronized (lock) {

            if (!isCurrentTaskLocked(task)) {
                return;
            }

            task.running = true;
        }

        SubtitleRecord current =
                records.getById(task.subtitleId);

        if (!matchesTask(current, task)) {
            removeTask(task);
            return;
        }

        boolean started = records.applyTranslationResult(
                task.sessionId,
                task.generation,
                task.subtitleId,
                task.subtitleVersion,
                nul
