
package com.womomo8.livesub.speech;

import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerResult;
import com.k2fsa.sherpa.onnx.OnlineStream;

import java.io.File;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;

/**
 * Streaming English ASR engine based on sherpa-onnx v1.12.40.
 *
 * All recognizer and stream operations run on one worker thread.
 * Audio input is 16kHz mono normalized float samples.
 */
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

    private String acceptedSessionId;
    private long acceptedGeneration;
    private boolean acceptingAudio;

    // Accessed only by the worker thread.
    private OnlineRecognizer recognizer;
    private OnlineStream stream;
    private String workerSessionId;
    private long workerGeneration;
    private long latestTimestampUs;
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

    /**
     * Load the external model.
     * Model loading is synchronous; recognition remains on the worker.
     */
    @Override
    public synchronized void initialize(File modelDirectory)
            throws Exception {

        if (closed) {
            throw new IllegalStateException("Engine is closed");
        }

        if (initialized) {
            throw new IllegalStateException(
                    "Engine is already initialized");
        }

        OnlineRecognizerConfig config =
                SherpaOnnxModelConfigFactory.create(modelDirectory);

        OnlineRecognizer loaded =
                new OnlineRecognizer(null, config);

        recognizer = loaded;
        initialized = true;
    }

    @Override
    public void startSession(
            String sessionId,
            long generation) {

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException(
                    "Session ID is empty");
        }

        if (!initialized || closed) {
            throw new IllegalStateException(
                    "Engine is not ready");
        }

        synchronized (stateLock) {
            acceptedSessionId = sessionId;
            acceptedGeneration = generation;
            acceptingAudio = true;

            commands.add(new StartCommand(
                    sessionId,
                    generation));
        }
    }

    @Override
    public boolean acceptAudio(
            float[] samples,
            long timestampUs) {

        if (samples == null || samples.length == 0) {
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

                // Copy because the caller may reuse its input buffer.
                float[] copy = samples.clone();

                commands.add(new AudioCommand(
                        acceptedSessionId,
                        acceptedGeneration,
                        timestampUs,
                        copy));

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

                if (command instanceof CloseCommand) {
                    break;
                }

                if (command instanceof StartCommand) {
                    handleStart((StartCommand) command);
                    continue;
                }

                if (command instanceof AudioCommand) {
                    AudioCommand audio = (AudioCommand) command;

                    try {
                        handleAudio(audio);
                    } finally {
                        audioSlots.release();
                    }

                    continue;
                }

                if (command instanceof FinishCommand) {
                    handleFinish((FinishCommand) command);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            releaseStream();
            releaseRecognizer();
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
            stream = recognizer.createStream();

            if (stream == null) {
                throw new IllegalStateException(
                        "Failed to create recognition stream");
            }

            workerSessionId = command.sessionId;
            workerGeneration = command.generation;
            latestTimestampUs = 0L;
            lastPartialText = "";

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
                lastPartialText = "";
            }

        } catch (Throwable error) {
            reportError(
                    command.sessionId,
                    command.generation,
                    error);
        }
    }

    private void decodeAvailable() {
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream);

            OnlineRecognizerResult result =
                    recognizer.getResult(stream);

            String text = normalizeText(result.text);

            if (text.length() > 0
                    && !text.equals(lastPartialText)) {

                lastPartialText = text;

                emitResult(
                        workerSessionId,
                        workerGeneration,
                        latestTimestampUs,
                        text,
                        false);
            }
        }
    }

    private void emitFinalResult() {
        OnlineRecognizerResult result =
                recognizer.getResult(stream);

        String text = normalizeText(result.text);

        if (text.length() == 0) {
            return;
        }

        emitResult(
                workerSessionId,
                workerGeneration,
                latestTimestampUs,
                text,
                true);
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

            // Process all remaining encoder input.
            decodeAvailable();

            // Emit the remaining text as a final result.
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
                && sessionId.
