
package com.womomo8.livesub.speech;

import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;

import java.io.File;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

public final class SherpaOnnxStreamingEngine implements SpeechEngine {

    private static final int MAX_PENDING_AUDIO_BLOCKS = 64;
    private static final int SAMPLE_RATE = 16000;

    private final LinkedBlockingQueue<Command> commands =
            new LinkedBlockingQueue<>();

    private final Semaphore audioSlots =
            new Semaphore(MAX_PENDING_AUDIO_BLOCKS);

    private final Object stateLock = new Object();
    private final Thread worker;

    private volatile Listener listener;
    private volatile boolean initialized;
    private volatile boolean closed;

    private boolean initializing;
    private String acceptedSessionId;
    private long acceptedGeneration;
    private boolean acceptingAudio;

    // Protected by stateLock. Coalesces consecutive pending
    // discontinuities when no audio command exists between them.
    private DiscontinuityCommand pendingDiscontinuityCommand;

    // Native objects are accessed only by the worker thread.
    private OnlineRecognizer recognizer;
    private OnlineStream stream;

    private String workerSessionId;
    private long workerGeneration;

    // Supplied by the upstream audio timeline manager.
    private String workerTimelineSegmentId;

    private long latestTimestampUs =
            SpeechResult.UNKNOWN_TIME_US;

    // Identity and revision belong to the current ASR segment.
    private String currentSegmentId;
    private long currentRevision;
    private String lastPartialText = "";

    public SherpaOnnxStreamingEngine() {
        worker = new Thread(
                this::runWorker,
                "LiveSub-Sherpa-ASR");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public void initialize(File modelDirectory) throws Exception {
        if (modelDirectory == null) {
            throw new IllegalArgumentException(
                    "Model directory is null");
        }

        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Throwable> failure =
                new AtomicReference<>();

        synchronized (stateLock) {
            if (closed) {
                throw new IllegalStateException("Engine is closed");
            }

            if (initialized || initializing) {
                throw new IllegalStateException(
                        "Engine is already initialized or initializing");
            }

            initializing = true;

            commands.add(new InitializeCommand(
                    modelDirectory,
                    completed,
                    failure));
        }

        boolean interrupted = false;

        while (true) {
            try {
                completed.await();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }

        synchronized (stateLock) {
            initializing = false;

            if (closed) {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }

                throw new IllegalStateException(
                        "Engine was closed during initialization");
            }
        }

        if (interrupted) {
            Thread.currentThread().interrupt();
        }

        Throwable error = failure.get();

        if (error != null) {
            if (error instanceof Exception) {
                throw (Exception) error;
            }

            if (error instanceof Error) {
                throw (Error) error;
            }

            throw new RuntimeException(
                    "Recognizer initialization failed",
                    error);
        }

        if (!initialized) {
            throw new IllegalStateException(
                    "Recognizer initialization did not complete");
        }
    }

    /**
     * Compatibility entry point.
     *
     * The old interface does not provide timeline identity,
     * so results from this entry point retain a null timeline ID.
     */
    @Override
    public void startSession(
            String sessionId,
            long generation) {

        startSessionInternal(
                sessionId,
                generation,
                null);
    }

    /**
     * Start a session with an upstream timeline identity.
     */
    @Override
    public void startSession(
            String sessionId,
            long generation,
            String timelineSegmentId) {

        if (timelineSegmentId == null
                || timelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "timelineSegmentId must not be empty");
        }

        startSessionInternal(
                sessionId,
                generation,
                timelineSegmentId);
    }

    private void startSessionInternal(
            String sessionId,
            long generation,
            String timelineSegmentId) {

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException(
                    "Session ID is empty");
        }

        if (generation < 0L) {
            throw new IllegalArgumentException(
                    "Generation must not be negative");
        }

        synchronized (stateLock) {
            if (closed || !initialized) {
                throw new IllegalStateException(
                        "Engine is not ready");
            }

            acceptedSessionId = sessionId;
            acceptedGeneration = generation;
            acceptingAudio = true;
            pendingDiscontinuityCommand = null;

            commands.add(new StartCommand(
                    sessionId,
                    generation,
                    timelineSegmentId));
        }
    }

    /**
     * Compatibility entry point.
     *
     * A legacy discontinuity keeps the current timeline identity.
     */
    @Override
    public void signalDiscontinuity() {
        enqueueDiscontinuity(null);
    }

    /**
     * Start a new upstream timeline segment after a discontinuity.
     */
    @Override
    public void signalDiscontinuity(
            String nextTimelineSegmentId) {

        if (nextTimelineSegmentId == null
                || nextTimelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "nextTimelineSegmentId must not be empty");
        }

        enqueueDiscontinuity(nextTimelineSegmentId);
    }

    private void enqueueDiscontinuity(
            String nextTimelineSegmentId) {

        synchronized (stateLock) {
            if (closed
                    || !acceptingAudio
                    || acceptedSessionId == null) {
                return;
            }

            if (pendingDiscontinuityCommand != null) {
                if (nextTimelineSegmentId != null) {
                    pendingDiscontinuityCommand.nextTimelineSegmentId =
                            nextTimelineSegmentId;
                }
                return;
            }

            DiscontinuityCommand command =
                    new DiscontinuityCommand(
                            acceptedSessionId,
                            acceptedGeneration,
                            nextTimelineSegmentId);

            pendingDiscontinuityCommand = command;
            commands.add(command);
        }
    }

    @Override
    public boolean acceptAudio(
            float[] samples,
            long timestampUs) {

        if (samples == null || samples.length == 0) {
            return false;
        }

        if (timestampUs < SpeechResult.UNKNOWN_TIME_US) {
            return false;
        }

        if (closed || !initialized) {
            return false;
        }

        if (!audioSlots.tryAcquire()) {
            return false;
        }

        boolean queued = false;

        try {
            synchronized (stateLock) {
                if (!acceptingAudio
                        || acceptedSessionId == null
                        || closed) {
                    return false;
                }

                float[] copy = samples.clone();

                commands.add(new AudioCommand(
                        acceptedSessionId,
                        acceptedGeneration,
                        timestampUs,
                        copy));

                pendingDiscontinuityCommand = null;

                queued = true;
                return true;
            }
        } finally {
            if (!queued) {
                audioSlots.release();
            }
        }
    }

    @Override
    public void finishSession() {
        synchronized (stateLock) {
            if (!acceptingAudio || acceptedSessionId == null) {
                return;
            }

            acceptingAudio = false;
            pendingDiscontinuityCommand = null;

            commands.add(new FinishCommand(
                    acceptedSessionId,
                    acceptedGeneration));
        }
    }

    @Override
    public void close() {
        synchronized (stateLock) {
            if (closed) {
                return;
            }

            closed = true;
            acceptingAudio = false;
            acceptedSessionId = null;
            pendingDiscontinuityCommand = null;

            commands.add(new CloseCommand());
        }

        if (Thread.currentThread() != worker) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runWorker() {
        try {
            while (true) {
                Command command = commands.take();

                synchronized (stateLock) {
                    if (pendingDiscontinuityCommand == command) {
                        pendingDiscontinuityCommand = null;
                    }
                }

                if (command instanceof CloseCommand) {
                    break;
                }

                if (command instanceof InitializeCommand) {
                    handleInitialize((InitializeCommand) command);
                    continue;
                }

                try {
                    if (command instanceof StartCommand) {
                        handleStart((StartCommand) command);

                    } else if (command instanceof AudioCommand) {
                        handleAudio((AudioCommand) command);

                    } else if (command instanceof DiscontinuityCommand) {
                        handleDiscontinuity(
                                (DiscontinuityCommand) command);

                    } else if (command instanceof FinishCommand) {
                        handleFinish((FinishCommand) command);
                    }

                } catch (Throwable error) {
                    reportCommandError(command, error);

                } finally {
                    if (command instanceof AudioCommand) {
                        audioSlots.release();
                    }
                }
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

        } finally {
            releaseStream();
            releaseRecognizer();
        }
    }

    private void handleInitialize(InitializeCommand command) {
        try {
            OnlineRecognizerConfig config =
                    SherpaOnnxModelConfigFactory.create(
                            command.modelDirectory);

            // sherpa-onnx v1.12.40:
            // OnlineRecognizer(OnlineRecognizerConfig config)
            recognizer = new OnlineRecognizer(config);

            initialized = true;

        } catch (Throwable error) {
            releaseRecognizer();
            command.failure.set(error);

        } finally {
            command.completed.countDown();
        }
    }

    private void handleStart(StartCommand command) {
        releaseStream();

        if (recognizer == null) {
            reportError(
                    command.sessionId,
                    command.generation,
                    new IllegalStateException(
                            "Recognizer is not initialized"));
            return;
        }

        try {
            // sherpa-onnx v1.12.40 exposes createStream() without arguments.
            OnlineStream newStream = recognizer.createStream();

            if (newStream == null) {
                throw new IllegalStateException(
                        "Failed to create recognition stream");
            }

            stream = newStream;

            workerSessionId = command.sessionId;
            workerGeneration = command.generation;
            workerTimelineSegmentId =
                    command.timelineSegmentId;

            beginNewSegment();

        } catch (Throwable error) {
            releaseStream();

            reportError(
                    command.sessionId,
                    command.generation,
                    error);
        }
    }

    private void handleAudio(AudioCommand command) {
        if (stream == null
                || !sameSession(
                        command.sessionId,
                        command.generation)) {
            return;
        }

        try {
            stream.acceptWaveform(
                    command.samples,
                    SAMPLE_RATE);

            latestTimestampUs = command.timestampUs;

            decodeAvailable();

            if (recognizer.isEndpoint(stream)) {
                emitFinalResult();

                recognizer.reset(stream);

                // Endpoint creates a new ASR segment only.
                // The upstream timeline identity remains unchanged.
                beginNewSegment();
            }

        } catch (Throwable error) {
            reportError(
                    command.sessionId,
                    command.generation,
                    error);
        }
    }

    /**
     * Finish the old recognition segment and start a fresh stream.
     *
     * The old segment is finalized using its old timeline identity.
     * The new timeline identity is applied only after finalization.
     */
    private void handleDiscontinuity(
            DiscontinuityCommand command) {

        if (stream == null
                || !sameSession(
                        command.sessionId,
                        command.generation)) {
            return;
        }

        String sessionId = workerSessionId;
        long generation = workerGeneration;

        String nextTimelineSegmentId =
                command.nextTimelineSegmentId != null
                        ? command.nextTimelineSegmentId
                        : workerTimelineSegmentId;

        // Finalize as much of the old segment as possible.
        try {
            stream.inputFinished();
            decodeAvailable();
            emitFinalResult();

        } catch (Throwable error) {
            reportError(sessionId, generation, error);

        } finally {
            releaseStream();
        }

        if (recognizer == null) {
            reportError(
                    sessionId,
                    generation,
                    new IllegalStateException(
                            "Recognizer is unavailable after discontinuity"));
            return;
        }

        try {
            OnlineStream newStream = recognizer.createStream();

            if (newStream == null) {
                throw new IllegalStateException(
                        "Failed to create stream after discontinuity");
            }

            stream = newStream;

            workerSessionId = sessionId;
            workerGeneration = generation;
            workerTimelineSegmentId =
                    nextTimelineSegmentId;

            beginNewSegment();

        } catch (Throwable error) {
            releaseStream();

            reportError(
                    sessionId,
                    generation,
                    error);
        }
    }

    private void decodeAvailable() {
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream);

            OnlineRecognizerResult result =
                    recognizer.getResult(stream);

            String text = normalizeText(result.getText());

            if (text.length() > 0
                    && !text.equals(lastPartialText)) {

                lastPartialText = text;
                currentRevision++;

                emitResult(
                        SpeechResult.Stability.PARTIAL);
            }
        }
    }

    private void emitFinalResult() {
        OnlineRecognizerResult result =
                recognizer.getResult(stream);

        String text = normalizeText(result.getText());

        if (text.length() == 0) {
            return;
        }

        if (!text.equals(lastPartialText)) {
            lastPartialText = text;
            currentRevision++;
        }

        if (currentRevision < 1L) {
            currentRevision = 1L;
        }

        emitResult(SpeechResult.Stability.FINAL);
    }

    private void handleFinish(FinishCommand command) {
        if (stream == null
                || !sameSession(
                        command.sessionId,
                        command.generation)) {
            return;
        }

        try {
            stream.inputFinished();
            decodeAvailable();
            emitFinalResult();

        } catch (Throwable error) {
            reportError(
                    command.sessionId,
                    command.generation,
                    error);

        } finally {
            releaseStream();
        }
    }

    private boolean sameSession(
            String sessionId,
            long generation) {

        return sessionId != null
                && sessionId.equals(workerSessionId)
                && generation == workerGeneration;
    }

    /**
     * Create a new ASR recognition segment.
     *
     * timelineSegmentId is not changed here.
     * It belongs to the upstream audio timeline.
     */
    private void beginNewSegment() {
        currentSegmentId = UUID.randomUUID().toString();
        currentRevision = 0L;
        lastPartialText = "";

        latestTimestampUs =
                SpeechResult.UNKNOWN_TIME_US;
    }

    private void emitResult(
            SpeechResult.Stability stability) {

        Listener current = listener;

        if (current == null
                || workerSessionId == null
                || currentSegmentId == null
                || currentRevision < 1L) {
            return;
        }

        try {
            current.onResult(new SpeechResult(
                    workerSessionId,
                    workerGeneration,
                    workerTimelineSegmentId,
                    currentSegmentId,
                    currentRevision,
                    lastPartialText,
                    stability,
                    stability == SpeechResult.Stability.FINAL,
                    latestTimestampUs));

        } catch (Throwable ignored) {
            // Listener failure must not terminate the worker.
        }
    }

    private void reportError(
            String sessionId,
            long generation,
            Throwable error) {

        Listener current = listener;

        if (current == null) {
            return;
        }

        try {
            current.onError(
                    sessionId,
                    generation,
                    error);

        } catch (Throwable ignored) {
            // Error callback failure must not terminate the worker.
        }
    }

    private void reportCommandError(
            Command command,
            Throwable error) {

        if (command instanceof StartCommand) {
            StartCommand c = (StartCommand) command;
            reportError(c.sessionId, c.generation, error);

        } else if (command instanceof AudioCommand) {
            AudioCommand c = (AudioCommand) command;
            reportError(c.sessionId, c.generation, error);

        } else if (command instanceof DiscontinuityCommand) {
            DiscontinuityCommand c =
                    (DiscontinuityCommand) command;
            reportError(c.sessionId, c.generation, error);

        } else if (command instanceof FinishCommand) {
            FinishCommand c = (FinishCommand) command;
            reportError(c.sessionId, c.generation, error);
        }
    }

    private String normalizeText(String text) {
        if (text == null) {
            return "";
        }

        return text.trim().replaceAll("\\s+", " ");
    }

    private void releaseStream() {
        OnlineStream oldStream = stream;
        stream = null;

        workerSessionId = null;
        workerGeneration = 0L;
        workerTimelineSegmentId = null;

        currentSegmentId = null;
        currentRevision = 0L;
        lastPartialText = "";

        latestTimestampUs =
                SpeechResult.UNKNOWN_TIME_US;

        if (oldStream != null) {
            try {
                oldStream.release();
            } catch (Throwable ignored) {
                // Continue cleanup.
            }
        }
    }

    private void releaseRecognizer() {
        OnlineRecognizer oldRecognizer = recognizer;
        recognizer = null;
        initialized = false;

        if (oldRecognizer != null) {
            try {
                oldRecognizer.release();
            } catch (Throwable ignored) {
                // Continue cleanup.
            }
        }
    }

    private abstract static class Command {
    }

    private static final class InitializeCommand extends Command {
        final File modelDirectory;
        final CountDownLatch completed;
        final AtomicReference<Throwable> failure;

        InitializeCommand(
                File modelDirectory,
                CountDownLatch completed,
                AtomicReference<Throwable> failure) {

            this.modelDirectory = modelDirectory;
            this.completed = completed;
            this.failure = failure;
        }
    }

    private static final class StartCommand extends Command {
        final String sessionId;
        final long generation;
        final String timelineSegmentId;

        StartCommand(
                String sessionId,
                long generation,
                String timelineSegmentId) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.timelineSegmentId = timelineSegmentId;
        }
    }

    private static final class AudioCommand extends Command {
        final String sessionId;
        final long generation;
        final long timestampUs;
        final float[] samples;

        AudioCommand(
                String sessionId,
                long generation,
                long timestampUs,
                float[] samples) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.timestampUs = timestampUs;
            this.samples = samples;
        }
    }

    private static final class DiscontinuityCommand extends Command {
        final String sessionId;
        final long generation;
        String nextTimelineSegmentId;

        DiscontinuityCommand(
                String sessionId,
                long generation,
                String nextTimelineSegmentId) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.nextTimelineSegmentId =
                    nextTimelineSegmentId;
        }
    }

    private static final class FinishCommand extends Command {
        final String sessionId;
        final long generation;

        FinishCommand(String sessionId, long generation) {
            this.sessionId = sessionId;
            this.generation = generation;
        }
    }

    private static final class CloseCommand extends Command {
    }
}
