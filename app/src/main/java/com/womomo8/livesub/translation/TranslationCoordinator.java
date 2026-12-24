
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

    public interface Engine {

        String translate(
                String sourceText,
                String sourceLanguage,
                String targetLanguage
        ) throws Exception;

        void cancel();

        void close();
    }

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

    /*
     * Signals that the complete close operation has finished,
     * including executor termination and engine resource release.
     */
    private final CountDownLatch closeCompleted =
            new CountDownLatch(1);

    /*
     * Identifies the executor worker so it can never wait for itself.
     */
    private final AtomicReference<Thread> workerThread =
            new AtomicReference<>();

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
            workerThread.set(thread);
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
        boolean queueRejected = false;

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

                queueRejected = true;
            }
        }

        if (queueRejected) {
            notifyRecordUpdated(queuedRecord);

            notifyTranslationError(
                    task.taskId,
                    "TRANSLATION_QUEUE_FULL"
            );

            return false;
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
                null,
                SubtitleRecord.ChineseStatus.TRANSLATING
        );

        if (!started) {
            removeTask(task);
            return;
        }

        notifyRecordUpdated(
                records.getById(task.subtitleId)
        );

        try {

            String translatedText = engine.translate(
                    task.sourceText,
                    task.sourceLanguage,
                    task.targetLanguage
            );

            if (translatedText == null
                    || translatedText.trim().isEmpty()) {
                throw new IllegalStateException(
                        "Translation engine returned empty text"
                );
            }

            finishSuccess(task, translatedText.trim());

        } catch (InterruptedException error) {

            Thread.currentThread().interrupt();

            finishCancelled(task);

        } catch (Throwable error) {

            Log.e(TAG,
                    "Translation failed: taskId="
                            + task.taskId,
                    error);

            finishFailed(
                    task,
                    error.getMessage() == null
                            ? error.getClass().getSimpleName()
                            : error.getMessage()
            );
        }
    }

    private void finishSuccess(
            TranslationTask task,
            String translatedText) {

        SubtitleRecord updated = null;

        synchronized (lock) {

            if (!isCurrentTaskLocked(task)) {
                return;
            }

            SubtitleRecord current =
                    records.getById(task.subtitleId);

            if (!matchesTask(current, task)) {
                tasksBySubtitle.remove(task.subtitleId);
                return;
            }

            boolean saved = records.applyTranslationResult(
                    task.sessionId,
                    task.generation,
                    task.subtitleId,
                    task.subtitleVersion,
                    translatedText,
                    SubtitleRecord.ChineseStatus.SUCCESS
            );

            tasksBySubtitle.remove(task.subtitleId);

            if (saved) {
                updated = records.getById(task.subtitleId);
            }
        }

        notifyRecordUpdated(updated);

        Log.i(TAG,
                "Translation completed: taskId="
                        + task.taskId
                        + " subtitleId="
                        + task.subtitleId
                        + " version="
                        + task.subtitleVersion);
    }

    private void finishFailed(
            TranslationTask task,
            String errorMessage) {

        SubtitleRecord updated = null;
        boolean accepted = false;

        synchronized (lock) {

            if (!isCurrentTaskLocked(task)) {
                return;
            }

            SubtitleRecord current =
                    records.getById(task.subtitleId);

            if (matchesTask(current, task)) {

                accepted = records.applyTranslationResult(
                        task.sessionId,
                        task.generation,
                        task.subtitleId,
                        task.subtitleVersion,
                        null,
                        SubtitleRecord.ChineseStatus.FAILED
                );

                if (accepted) {
                    updated = records.getById(task.subtitleId);
                }
            }

            tasksBySubtitle.remove(task.subtitleId);
        }

        notifyRecordUpdated(updated);

        if (accepted) {
            notifyTranslationError(
                    task.taskId,
                    errorMessage
            );
        }
    }

    private void finishCancelled(TranslationTask task) {

        SubtitleRecord updated = null;

        synchronized (lock) {

            if (!isCurrentTaskLocked(task)) {
                return;
            }

            SubtitleRecord current =
                    records.getById(task.subtitleId);

            if (matchesTask(current, task)) {

                records.applyTranslationResult(
                        task.sessionId,
                        task.generation,
                        task.subtitleId,
                        task.subtitleVersion,
                        null,
                        SubtitleRecord.ChineseStatus.CANCELLED
                );

                updated = records.getById(task.subtitleId);
            }

            tasksBySubtitle.remove(task.subtitleId);
        }

        notifyRecordUpdated(updated);
    }

    private void removeTask(TranslationTask task) {

        synchronized (lock) {
            if (isCurrentTaskLocked(task)) {
                tasksBySubtitle.remove(task.subtitleId);
            }
        }
    }

    private boolean isCurrentTaskLocked(
            TranslationTask task) {

        if (closed
                || task == null
                || activeSessionId == null
                || !activeSessionId.equals(task.sessionId)
                || activeGeneration != task.generation) {
            return false;
        }

        return tasksBySubtitle.get(task.subtitleId) == task;
    }

    private static boolean matchesRecord(
            SubtitleRecord current,
            SubtitleRecord expected) {

        return current != null
                && current.sessionId.equals(expected.sessionId)
                && current.generation == expected.generation
                && current.subtitleId.equals(expected.subtitleId)
                && current.subtitleVersion == expected.subtitleVersion
                && current.englishText.equals(expected.englishText);
    }

    private static boolean matchesTask(
            SubtitleRecord current,
            TranslationTask task) {

        return current != null
                && current.sessionId.equals(task.sessionId)
                && current.generation == task.generation
                && current.subtitleId.equals(task.subtitleId)
                && current.subtitleVersion == task.subtitleVersion
                && current.englishText.equals(task.sourceText);
    }

    private void cancelTaskLocked(
            TranslationTask task,
            boolean persistCancelled) {

        if (task == null) {
            return;
        }

        /*
         * Remove the task from the coordinator before touching external
         * components. The caller holds lock, so no new task can replace it
         * during this operation.
         */
        tasksBySubtitle.remove(task.subtitleId);

        FutureTask<Void> future = task.future;

        if (future != null) {
            try {
                future.cancel(true);
            } catch (Throwable error) {
                Log.w(TAG,
                        "Unable to interrupt translation task: "
                                + task.taskId,
                        error);
            }

            try {
                executor.remove(future);
            } catch (Throwable error) {
                Log.w(TAG,
                        "Unable to remove queued translation task: "
                                + task.taskId,
                        error);
            }
        }

        /*
         * Native cancellation is independent of database persistence.
         * A database exception must never prevent the native cancel call.
         */
        if (task.running) {
            try {
                engine.cancel();
            } catch (Throwable error) {
                Log.w(TAG,
                        "Unable to cancel native translation",
                        error);
            }
        }

        if (persistCancelled) {
            try {
                records.applyTranslationResult(
                        task.sessionId,
                        task.generation,
                        task.subtitleId,
                        task.subtitleVersion,
                        null,
                        SubtitleRecord.ChineseStatus.CANCELLED
                );
            } catch (Throwable error) {
                Log.e(TAG,
                        "Unable to persist cancelled translation: "
                                + task.taskId,
                        error);
            }
        }
    }

    private void cancelAllTasksLocked(
            List<SubtitleRecord> changedRecords) {

        List<TranslationTask> pending =
                new ArrayList<>(tasksBySubtitle.values());

        /*
         * Cancel each task independently. One failed database operation
         * must not prevent later tasks from being interrupted.
         */
        for (TranslationTask task : pending) {
            cancelTaskLocked(task, true);

            try {
                SubtitleRecord updated =
                        records.getById(task.subtitleId);

                if (updated != null) {
                    changedRecords.add(updated);
                }
            } catch (Throwable error) {
                Log.e(TAG,
                        "Unable to reload cancelled subtitle: "
                                + task.subtitleId,
                        error);
            }
        }

        /*
         * Always issue a final engine-wide cancellation, including when
         * task bookkeeping or database persistence failed.
         */
        try {
            engine.cancel();
        } catch (Throwable error) {
            Log.w(TAG,
                    "Unable to cancel translation engine",
                    error);
        } finally {
            tasksBySubtitle.clear();
        }
    }

    private void notifyRecordsUpdated(
            List<SubtitleRecord> changedRecords) {

        for (SubtitleRecord record : changedRecords) {
            notifyRecordUpdated(record);
        }
    }

    private void notifyRecordUpdated(
            SubtitleRecord record) {

        if (record == null) {
            return;
        }

        try {
            listener.onRecordUpdated(record);
        } catch (Throwable error) {
            Log.e(TAG,
                    "Translation update listener failed",
                    error);
        }
    }

    private void notifyTranslationError(
            String taskId,
            String message) {

        try {
            listener.onTranslationError(
                    taskId,
                    message == null ? "UNKNOWN_ERROR" : message
            );
        } catch (Throwable error) {
            Log.e(TAG,
                    "Translation error listener failed",
                    error);
        }
    }

    /**
     * Closes the coordinator and releases the native engine.
     *
     * This method must only be called from a background shutdown
     * thread, never from the Android main thread or translation worker.
     *
     * The subtitle database must remain open until this method returns.
     */
    @Override
    public void close() {

        /*
         * The executor worker cannot close its own coordinator:
         * waiting for executor termination from that thread would
         * deadlock. Reject this call before changing coordinator state.
         */
        if (Thread.currentThread() == workerThread.get()) {
            throw new IllegalStateException(
                    "TranslationCoordinator.close() must not run "
                            + "on its translation worker"
            );
        }

        boolean performClose = false;

        synchronized (lock) {
            if (!closed) {
                closed = true;
                performClose = true;

                activeSessionId = null;
                activeGeneration = -1L;

                /*
                 * cancelAllTasksLocked isolates failures per task and
                 * always attempts engine.cancel(). Keep this outer guard
                 * as a final protection against unexpected runtime errors.
                 */
                try {
                    cancelAllTasksLocked(new ArrayList<>());
                } catch (Throwable error) {
                    Log.e(TAG,
                            "Unexpected error while cancelling translation tasks",
                            error);

                    /*
                     * Even if task bookkeeping failed, do not skip native
                     * cancellation. It is safe to issue this more than once.
                     */
                    try {
                        engine.cancel();
                    } catch (Throwable cancelError) {
                        Log.e(TAG,
                                "Unable to cancel native engine during close",
                                cancelError);
                    } finally {
                        tasksBySubtitle.clear();
                    }
                }
            }
        }

        /*
         * Only the first caller performs shutdown. Concurrent callers
         * wait until the executor has terminated and engine cleanup ended.
         */
        if (!performClose) {
            boolean interrupted = false;

            while (true) {
                try {
                    closeCompleted.await();
                    break;
                } catch (InterruptedException error) {
                    interrupted = true;
                }
            }

            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            return;
        }

        boolean interrupted = false;

        /*
         * Keep retrying shutdown until the executor confirms termination.
         * A shutdown API failure must never release closeCompleted while
         * a worker may still be using SubtitleRecordManager.
         */
        while (!executor.isTerminated()) {

            if (!executor.isShutdown()) {
                boolean shutdownRequested = false;

                try {
                    executor.shutdownNow();
                    shutdownRequested = true;

                } catch (Throwable shutdownError) {
                    Log.e(TAG,
                            "shutdownNow failed; attempting orderly shutdown",
                            shutdownError);
                }

                if (!shutdownRequested) {
                    try {
                        executor.shutdown();
                        shutdownRequested = true;

                    } catch (Throwable fallbackError) {
                        Log.e(TAG,
                                "Executor shutdown request failed; will retry",
                                fallbackError);
                    }
                }
            }

            if (!executor.isShutdown()) {
                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException error) {
                    interrupted = true;
                }

                continue;
            }
            
            try {
                executor.awaitTermination(1L, TimeUnit.SECONDS);

            } catch (InterruptedException error) {
                interrupted = true;

            } catch (Throwable waitError) {
                Log.e(TAG,
                        "Unable to await translation executor termination; retrying",
                        waitError);

                try {
                    Thread.sleep(1000L);
                } catch (InterruptedException error) {
                    interrupted = true;
                }
            }
        }

        /*
         * The executor has positively reported termination.
         */
        try {
            engine.close();
        } catch (Throwable error) {
            Log.e(TAG,
                    "Unable to close translation engine",
                    error);
        }

        Log.i(TAG, "Translation coordinator close completed");

        /*
         * Signal completion only after executor termination.
         */
        closeCompleted.countDown();

        if (interrupted) {
            Thread.currentThread().interrupt();
        }

    }

    private static final class TranslationTask {

        final String taskId;
        final String sessionId;
        final long generation;
        final String subtitleId;
        final long subtitleVersion;
        final String sourceText;
        final String sourceLanguage;
        final String targetLanguage;

        FutureTask<Void> future;

        boolean running;

        TranslationTask(
                String taskId,
                String sessionId,
                long generation,
                String subtitleId,
                long subtitleVersion,
                String sourceText,
                String sourceLanguage,
                String targetLanguage) {

            this.taskId = taskId;
            this.sessionId = sessionId;
            this.generation = generation;
            this.subtitleId = subtitleId;
            this.subtitleVersion = subtitleVersion;
            this.sourceText = sourceText;
            this.sourceLanguage = sourceLanguage;
            this.targetLanguage = targetLanguage;
        }
    }
}
