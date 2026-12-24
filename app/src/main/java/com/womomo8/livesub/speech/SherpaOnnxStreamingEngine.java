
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
    private String acceptedTimelineSegmentId;
    private boolean acceptingAudio;

    private String failedSessionId;
    private long failedGeneration;
    private boolean sessionFailureReported;

    private DiscontinuityCommand pendingDiscontinuityCommand;

    // Native objects are accessed only by the worker thread.
    private OnlineRecognizer recognizer;
    private OnlineStream stream;

    private String workerSessionId;
    private long workerGeneration;
    private String workerTimelineSegmentId;

    private long latestTimestampUs =
            SpeechResult.UNKNOWN_TIME_US;

    private String currentSegmentId;
    private long currentRevision;
    private String lastPartialText = "";

    // 当前识别段最新的原始 token 数据。
    private String[] latestTokens = new String[0];
    private float[] latestTokenTimestampsSeconds = new float[0];

    // 当前识别段在 ASR 音频流中的原始累计起点，单位秒。
    private float latestAsrSegmentStartTimeSeconds =
            SpeechResult.UNKNOWN_TIME_SECONDS;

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

    @Override
    public void startSession(
            String sessionId,
            long generation) {

        startSessionInternal(sessionId, generation, null);
    }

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
            acceptedTimelineSegmentId = timelineSegmentId;
            acceptingAudio = true;

            failedSessionId = null;
            failedGeneration = 0L;
            sessionFailureReported = false;

            pendingDiscontinuityCommand = null;

            commands.add(new StartCommand(
                    sessionId,
                    generation,
                    timelineSegmentId));
        }
    }

    @Override
    public void signalDiscontinuity() {
        enqueueDiscontinuity(null);
    }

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

                    acceptedTimelineSegmentId =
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

            if (nextTimelineSegmentId != null) {
                acceptedTimelineSegmentId =
                        nextTimelineSegmentId;
            }

            commands.add(command);
        }
    }

    /**
     * 兼容旧接口。
     * 旧调用不提供采样映射，只传递音频和采集到达时间。
     */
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

                AudioCommand command = AudioCommand.createLegacy(
                        acceptedSessionId,
                        acceptedGeneration,
                        acceptedTimelineSegmentId,
                        timestampUs,
                        samples.clone());

                commands.add(command);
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

    /**
     * 新接口：音频与采样映射作为同一个命令进入 FIFO。
     */
    @Override
    public boolean acceptAudio(
            Pcm16AudioPreprocessor.ProcessedAudio audio) {

        if (!isValidProcessedAudio(audio)) {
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
                        || closed
                        || acceptedSessionId == null) {
                    return false;
                }

                if (!acceptedSessionId.equals(audio.sessionId)
                        || acceptedGeneration != audio.generation) {
                    return false;
                }

                if (acceptedTimelineSegmentId == null
                        || !acceptedTimelineSegmentId.equals(
                                audio.timelineSegmentId)) {
                    return false;
                }

                AudioCommand command =
                        AudioCommand.createMapped(audio);

                commands.add(command);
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

    private boolean isValidProcessedAudio(
            Pcm16AudioPreprocessor.ProcessedAudio audio) {

        if (audio == null
                || audio.samples == null
                || audio.samples.length == 0) {
            return false;
        }

        if (audio.sessionId == null
                || audio.sessionId.length() == 0
                || audio.sourceId == null
                || audio.sourceId.length() == 0
                || audio.timelineSegmentId == null
                || audio.timelineSegmentId.length() == 0) {
            return false;
        }

        if (audio.generation < 0L
                || audio.sequence < 0L
                || audio.captureArrivalTimeUs
                < SpeechResult.UNKNOWN_TIME_US) {
            return false;
        }

        if (audio.inputSampleRate <= 0
                || audio.outputSampleRate != SAMPLE_RATE) {
            return false;
        }

        if (audio.inputStartSample < 0L
                || audio.inputEndSample < audio.inputStartSample
                || audio.outputStartSample < 0L
                || audio.outputEndSample < audio.outputStartSample) {
            return false;
        }

        if (audio.filterGroupDelaySamples < 0
                || audio.warmupSamplesSkipped < 0
                || audio.warmupState == null
                || audio.mappingQuality == null) {
            return false;
        }

        return true;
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
            if (!closed) {
                closed = true;
                acceptingAudio = false;
                acceptedSessionId = null;
                acceptedTimelineSegmentId = null;
                pendingDiscontinuityCommand = null;

                commands.add(new CloseCommand());
            }
        }

        if (Thread.currentThread() == worker) {
            return;
        }

        // 即使调用前已经带有中断标记，也必须等待 worker 退出。
        boolean interrupted = Thread.interrupted();

        while (worker.isAlive()) {
            try {
                worker.join();
            } catch (InterruptedException error) {
                interrupted = true;
            }
        }

        // 工作线程真正退出后，再恢复调用线程的中断标记。
        if (interrupted) {
            Thread.currentThread().interrupt();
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

            recognizer = new OnlineRecognizer(config);
            initialized = true;

        } catch (Throwable error) {
            releaseRecognizer();
            command.failure.set(error);

        } finally {
            command.completed.countDown();
        }
    }

private boolean isFailedSession(
        String sessionId,
        long generation) {

    synchronized (stateLock) {
        return sessionId != null
                && sessionId.equals(failedSessionId)
                && generation == failedGeneration;
    }
}

private boolean isAcceptedSession(
        String sessionId,
        long generation) {

    synchronized (stateLock) {
        return sessionId != null
                && sessionId.equals(acceptedSessionId)
                && generation == acceptedGeneration;
    }
}

/**
 * 当前会话发生致命错误时，立即关闭音频接收入口。
 *
 * 只能由 ASR worker 调用本方法。
 * Native 对象仍然只由 worker 线程释放。
 */
private void failSession(
        String sessionId,
        long generation,
        Throwable error) {

    boolean shouldReport = false;

    synchronized (stateLock) {
        if (sessionId == null
                || !sessionId.equals(acceptedSessionId)
                || generation != acceptedGeneration) {
            return;
        }

        acceptingAudio = false;
        pendingDiscontinuityCommand = null;

        if (!sessionFailureReported
                || !sessionId.equals(failedSessionId)
                || generation != failedGeneration) {

            failedSessionId = sessionId;
            failedGeneration = generation;
            sessionFailureReported = true;

            shouldReport = true;
        }
    }

    if (sameSession(sessionId, generation)
            || workerSessionId == null) {
        releaseStream();
    }


    if (shouldReport) {
        reportFatalError(sessionId, generation, error);
    }
}

    
private void handleStart(StartCommand command) {
    releaseStream();

    if (isFailedSession(
            command.sessionId,
            command.generation)) {
        return;
    }

    if (recognizer == null) {
        failSession(
                command.sessionId,
                command.generation,
                new IllegalStateException(
                        "Recognizer is not initialized"));
        return;
    }

    try {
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

        failSession(
                command.sessionId,
                command.generation,
                error);
    }
}

private void handleAudio(AudioCommand command) {
    if (isFailedSession(
            command.sessionId,
            command.generation)) {
        return;
    }

    if (!isAcceptedSession(
            command.sessionId,
            command.generation)) {
        return;
    }

    if (stream == null
            || !sameSession(
                    command.sessionId,
                    command.generation)) {

        failSession(
                command.sessionId,
                command.generation,
                new IllegalStateException(
                        "Recognition stream is unavailable"));
        return;
    }

    if (!sameTimelineSegment(
            command.timelineSegmentId,
            workerTimelineSegmentId)) {

        failSession(
                command.sessionId,
                command.generation,
                new IllegalStateException(
                        "Audio timeline segment does not match "
                                + "the active ASR segment"));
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

            // Endpoint only starts a new ASR segment.
            // It does not create a new ASR input stream.
            beginNewSegment();
        }

    } catch (Throwable error) {
        failSession(
                command.sessionId,
                command.generation,
                error);
    }
}

    private boolean sameTimelineSegment(
            String first,
            String second) {

        if (first == null) {
            return second == null;
        }

        return first.equals(second);
    }

private void handleDiscontinuity(
        DiscontinuityCommand command) {

    if (isFailedSession(
            command.sessionId,
            command.generation)) {
        return;
    }

    if (!isAcceptedSession(
            command.sessionId,
            command.generation)) {
        return;
    }

    if (stream == null
            || !sameSession(
                    command.sessionId,
                    command.generation)) {

        failSession(
                command.sessionId,
                command.generation,
                new IllegalStateException(
                        "Recognition stream is unavailable "
                                + "during discontinuity"));
        return;
    }

    String sessionId = workerSessionId;
    long generation = workerGeneration;

    String nextTimelineSegmentId =
            command.nextTimelineSegmentId != null
                    ? command.nextTimelineSegmentId
                    : workerTimelineSegmentId;

    try {
        stream.inputFinished();
        decodeAvailable();
        emitFinalResult();

    } catch (Throwable error) {
        releaseStream();

        failSession(
                sessionId,
                generation,
                error);
        return;
    }

    releaseStream();

    if (recognizer == null) {
        failSession(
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

        failSession(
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

            updateTokenSnapshot(result);

            String text = normalizeText(result.getText());

            if (text.length() > 0
                    && !text.equals(lastPartialText)) {

                lastPartialText = text;
                currentRevision++;

                emitResult(SpeechResult.Stability.PARTIAL);
            }
        }
    }

    private void updateTokenSnapshot(
            OnlineRecognizerResult result) {

        if (result == null) {
            latestTokens = new String[0];
            latestTokenTimestampsSeconds = new float[0];
            latestAsrSegmentStartTimeSeconds =
                    SpeechResult.UNKNOWN_TIME_SECONDS;
            return;
        }

        String[] tokens = result.getTokens();
        float[] timestamps = result.getTimestamps();

        latestTokens = tokens == null
                ? new String[0]
                : tokens.clone();

        latestTokenTimestampsSeconds = timestamps == null
                ? new float[0]
                : timestamps.clone();

        latestAsrSegmentStartTimeSeconds =
                result.getStartTime();
    }

    private void emitFinalResult() {
        OnlineRecognizerResult result =
                recognizer.getResult(stream);

        updateTokenSnapshot(result);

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

    private void beginNewSegment() {
        currentSegmentId = UUID.randomUUID().toString();
        currentRevision = 0L;
        lastPartialText = "";

        latestTokens = new String[0];
        latestTokenTimestampsSeconds = new float[0];
        latestAsrSegmentStartTimeSeconds =
                SpeechResult.UNKNOWN_TIME_SECONDS;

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
            SpeechResult.TokenTimestampOrigin origin =
                    latestTokenTimestampsSeconds.length > 0
                            ? SpeechResult.TokenTimestampOrigin.SHERPA_SEGMENT_RELATIVE
                            : SpeechResult.TokenTimestampOrigin.UNAVAILABLE;

            current.onResult(new SpeechResult(
                    workerSessionId,
                    workerGeneration,
                    workerTimelineSegmentId,
                    currentSegmentId,
                    currentRevision,
                    lastPartialText,
                    stability,
                    stability == SpeechResult.Stability.FINAL,
                    latestTimestampUs,
                    latestAsrSegmentStartTimeSeconds,
                    latestTokens,
                    latestTokenTimestampsSeconds,
                    origin));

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

    private void reportFatalError(
            String sessionId,
            long generation,
            Throwable error) {

        Listener current = listener;

        if (current == null) {
            return;
        }

        try {
            current.onFatalError(
                    sessionId,
                    generation,
                    error);

        } catch (Throwable ignored) {
            // Fatal error callback failure must not terminate the worker.
        }
    }


private void reportCommandError(
        Command command,
        Throwable error) {

    if (command instanceof StartCommand) {
        StartCommand c = (StartCommand) command;

        failSession(
                c.sessionId,
                c.generation,
                error);

    } else if (command instanceof AudioCommand) {
        AudioCommand c = (AudioCommand) command;

        failSession(
                c.sessionId,
                c.generation,
                error);

    } else if (command instanceof DiscontinuityCommand) {
        DiscontinuityCommand c =
                (DiscontinuityCommand) command;

        failSession(
                c.sessionId,
                c.generation,
                error);

    } else if (command instanceof FinishCommand) {
        FinishCommand c = (FinishCommand) command;

        reportError(
                c.sessionId,
                c.generation,
                error);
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

        latestTokens = new String[0];
        latestTokenTimestampsSeconds = new float[0];
        latestAsrSegmentStartTimeSeconds =
                SpeechResult.UNKNOWN_TIME_SECONDS;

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

    /**
     * 一条命令保存一批音频及其对应的全部采样映射。
     * 映射字段为标量，不额外持有 ProcessedAudio 或原始 PCM。
     */
    private static final class AudioCommand extends Command {

        final String sessionId;
        final long generation;
        final String sourceId;
        final String timelineSegmentId;

        final long sequence;
        final long timestampUs;

        final float[] samples;

        final int inputSampleRate;
        final int outputSampleRate;

        final long inputStartSample;
        final long inputEndSample;

        final long outputStartSample;
        final long outputEndSample;

        final long firstOutputSourceSampleIndex;
        final long lastOutputSourceSampleIndex;

        final int decimationPhase;
        final int filterGroupDelaySamples;
        final int warmupSamplesSkipped;

        final Pcm16AudioPreprocessor.WarmupState warmupState;
        final Pcm16AudioPreprocessor.MappingQuality mappingQuality;

        final boolean discontinuity;
        final boolean hasSampleMapping;

        final long captureArrivalTimeUs;

        private AudioCommand(
                String sessionId,
                long generation,
                String sourceId,
                String timelineSegmentId,
                long sequence,
                long timestampUs,
                float[] samples,
                int inputSampleRate,
                int outputSampleRate,
                long inputStartSample,
                long inputEndSample,
                long outputStartSample,
                long outputEndSample,
                long firstOutputSourceSampleIndex,
                long lastOutputSourceSampleIndex,
                int decimationPhase,
                int filterGroupDelaySamples,
                int warmupSamplesSkipped,
                Pcm16AudioPreprocessor.WarmupState warmupState,
                Pcm16AudioPreprocessor.MappingQuality mappingQuality,
                boolean discontinuity,
                boolean hasSampleMapping,
                long captureArrivalTimeUs) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.sourceId = sourceId;
            this.timelineSegmentId = timelineSegmentId;

            this.sequence = sequence;
            this.timestampUs = timestampUs;
            this.samples = samples;

            this.inputSampleRate = inputSampleRate;
            this.outputSampleRate = outputSampleRate;

            this.inputStartSample = inputStartSample;
            this.inputEndSample = inputEndSample;

            this.outputStartSample = outputStartSample;
            this.outputEndSample = outputEndSample;

            this.firstOutputSourceSampleIndex =
                    firstOutputSourceSampleIndex;

            this.lastOutputSourceSampleIndex =
                    lastOutputSourceSampleIndex;

            this.decimationPhase = decimationPhase;
            this.filterGroupDelaySamples = filterGroupDelaySamples;
            this.warmupSamplesSkipped = warmupSamplesSkipped;

            this.warmupState = warmupState;
            this.mappingQuality = mappingQuality;

            this.discontinuity = discontinuity;
            this.hasSampleMapping = hasSampleMapping;
            this.captureArrivalTimeUs = captureArrivalTimeUs;
        }

        static AudioCommand createLegacy(
                String sessionId,
                long generation,
                String timelineSegmentId,
                long timestampUs,
                float[] samples) {

            return new AudioCommand(
                    sessionId,
                    generation,
                    null,
                    timelineSegmentId,
                    -1L,
                    timestampUs,
                    samples,
                    0,
                    SAMPLE_RATE,
                    -1L,
                    -1L,
                    -1L,
                    -1L,
                    -1L,
                    -1L,
                    -1,
                    -1,
                    0,
                    null,
                    null,
                    false,
                    false,
                    timestampUs);
        }

        static AudioCommand createMapped(
                Pcm16AudioPreprocessor.ProcessedAudio audio) {

            return new AudioCommand(
                    audio.sessionId,
                    audio.generation,
                    audio.sourceId,
                    audio.timelineSegmentId,
                    audio.sequence,
                    audio.captureArrivalTimeUs,
                    audio.samples.clone(),
                    audio.inputSampleRate,
                    audio.outputSampleRate,
                    audio.inputStartSample,
                    audio.inputEndSample,
                    audio.outputStartSample,
                    audio.outputEndSample,
                    audio.firstOutputSourceSampleIndex,
                    audio.lastOutputSourceSampleIndex,
                    audio.decimationPhase,
                    audio.filterGroupDelaySamples,
                    audio.warmupSamplesSkipped,
                    audio.warmupState,
                    audio.mappingQuality,
                    audio.discontinuity,
                    true,
                    audio.captureArrivalTimeUs);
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
