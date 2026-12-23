
package com.womomo8.livesub.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import com.womomo8.livesub.audio.AudioFrame;
import com.womomo8.livesub.audio.AudioInput;
import com.womomo8.livesub.audio.BoundedAudioFrameQueue;
import com.womomo8.livesub.audio.SystemAudioPolicyInput;
import com.womomo8.livesub.core.AudioSession;
import com.womomo8.livesub.core.SessionManager;
import com.womomo8.livesub.speech.Pcm16AudioPreprocessor;
import com.womomo8.livesub.speech.SherpaOnnxStreamingEngine;
import com.womomo8.livesub.speech.SpeechEngine;
import com.womomo8.livesub.speech.SpeechResult;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

public final class LiveSubAudioService extends Service {

    public static final String ACTION_START =
            "com.womomo8.livesub.action.START";
    public static final String ACTION_STOP =
            "com.womomo8.livesub.action.STOP";

    private static final String TAG = "LiveSubAudio";
    private static final String CHANNEL_ID = "livesub_audio";
    private static final int NOTIFICATION_ID = 2801;

    private static final String MODEL_DIRECTORY =
            "models/english-streaming-zipformer";

    private final BoundedAudioFrameQueue frames =
            new BoundedAudioFrameQueue(24);

    private final SessionManager sessions = new SessionManager();
    private final Handler main =
            new Handler(Looper.getMainLooper());

    private final AtomicBoolean pipelineStarted =
            new AtomicBoolean(false);

    private final AtomicBoolean engineClosed =
            new AtomicBoolean(false);

    private volatile boolean stopRequested;
    private volatile boolean inputStopped = true;

    private volatile SystemAudioPolicyInput input;
    private volatile SpeechEngine speechEngine;
    private volatile Thread drainThread;
    private volatile Thread initializationThread;

    private volatile AudioSession activeSession;

    private final Pcm16AudioPreprocessor preprocessor =
            new Pcm16AudioPreprocessor();

    private long receivedFrames;
    private long submittedBlocks;
    private long rejectedBlocks;

    // Audio timeline tracking. Accessed by the drain thread.
    private long expectedNextSourceSampleFrameIndex;
    private boolean hasExpectedSourcePosition;
    private String lastSourceId;

    // True when an audio block was rejected by the ASR engine.
    // The next available frame must begin a fresh ASR segment.
    private boolean asrInputGapPending;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null
                ? ACTION_START : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            requestStop(true);

            if (initializationThread == null && drainThread == null) {
                stopForeground(true);
                stopSelf(startId);
            }

            return START_NOT_STICKY;
        }

        createChannel();

        startForeground(
                NOTIFICATION_ID,
                notification("正在准备英文识别引擎")
        );

        startPipeline();

        return START_NOT_STICKY;
    }

    private void startPipeline() {
        if (!pipelineStarted.compareAndSet(false, true)) {
            return;
        }

        stopRequested = false;
        inputStopped = true;
        engineClosed.set(false);

        frames.clear();
        preprocessor.reset();
        resetAudioTimelineTracking();

        receivedFrames = 0L;
        submittedBlocks = 0L;
        rejectedBlocks = 0L;

        AudioSession session = sessions.begin();
        activeSession = session;

        Thread initializer = new Thread(
                () -> initializeAndStart(session),
                "LiveSub-ASR-Init"
        );

        initializationThread = initializer;
        initializer.start();
    }

    private void resetAudioTimelineTracking() {
        expectedNextSourceSampleFrameIndex = 0L;
        hasExpectedSourcePosition = false;
        lastSourceId = null;
        asrInputGapPending = false;
    }

    private void initializeAndStart(AudioSession session) {
        SherpaOnnxStreamingEngine engine =
                new SherpaOnnxStreamingEngine();

        speechEngine = engine;

        engine.setListener(new SpeechEngine.Listener() {
            @Override
            public void onResult(SpeechResult result) {
                if (result == null) return;

                if (!sessions.isCurrent(
                        result.sessionId,
                        result.generation)) {
                    return;
                }

                Log.i(TAG,
                        (result.isFinal ? "ASR_FINAL: " : "ASR_PARTIAL: ")
                                + result.text);
            }

            @Override
            public void onError(
                    String sessionId,
                    long generation,
                    Throwable error) {

                if (!sessions.isCurrent(sessionId, generation)) {
                    return;
                }

                Log.e(TAG, "ASR engine error", error);

                updateNotification(
                        "英文识别发生错误，请检查运行日志"
                );
            }
        });

        try {
            File modelDirectory = new File(
                    getFilesDir(),
                    MODEL_DIRECTORY
            );

            Log.i(TAG,
                    "Loading English model from: "
                            + modelDirectory.getAbsolutePath());

            engine.initialize(modelDirectory);

            // Serialize the stop decision with ACTION_STOP.
            boolean consumerStarted = false;

            synchronized (this) {
                if (!stopRequested) {
                    engine.startSession(
                            session.sessionId,
                            session.generation
                    );

                    preprocessor.reset();
                    resetAudioTimelineTracking();

                    Thread consumer = new Thread(
                            this::drainFrames,
                            "LiveSub-ASR-Audio"
                    );

                    drainThread = consumer;
                    consumer.start();
                    consumerStarted = true;
                }
            }

            if (!consumerStarted) {
                closeEngine();
                finishWithoutInput();
                return;
            }

            SystemAudioPolicyInput createdInput =
                    new SystemAudioPolicyInput(this);

            // Publish input and stop state atomically.
            synchronized (this) {
                if (stopRequested) {
                    inputStopped = true;
                } else {
                    input = createdInput;
                    inputStopped = false;
                }
            }

            if (stopRequested) {
                inputStopped = true;
                return;
            }

            createdInput.start(session, new AudioInput.Listener() {
                @Override
                public void onFrame(AudioFrame frame) {
                    if (frame != null && !stopRequested) {
                        frames.offer(frame);
                    }
                }

                @Override
                public void onError(String stage, Throwable error) {
                    Log.e(TAG,
                            "Audio input error at " + stage,
                            error);

                    updateNotification(
                            "系统音频输入异常：" + stage
                    );
                }

                @Override
                public void onStopped(AudioSession ended) {
                    Log.i(TAG, "Audio input stopped");

                    inputStopped = true;
                }
            });

            // STOP may have arrived while AudioPolicy/AudioRecord
            // resources were being created. Stop again after start().
            if (stopRequested) {
                createdInput.stop();
                return;
            }

            updateNotification(
                    "英文识别运行中；等待系统播放声音"
            );

            Log.i(TAG,
                    "ASR pipeline started: 48kHz stereo to 16kHz mono");

        } catch (Throwable error) {
            Log.e(TAG,
                    "Unable to initialize or start ASR pipeline",
                    error);

            stopRequested = true;
            inputStopped = true;

            SystemAudioPolicyInput activeInput = input;
            if (activeInput != null) {
                try {
                    activeInput.stop();
                } catch (Throwable stopError) {
                    Log.e(TAG,
                            "Unable to stop partially started audio input",
                            stopError);
                }
            }

            updateNotification(
                    "启动失败：请检查模型文件和系统音频权限"
            );

            Thread consumer = drainThread;

            if (consumer == null) {
                closeEngine();
                finishWithoutInput();
            }

            // If the consumer exists, it owns shutdown:
            // drain queued frames -> finishSession -> closeEngine.
        } finally {
            initializationThread = null;
        }
    }

    private void drainFrames() {
        long lastLog = System.currentTimeMillis();

        while (!inputStopped || frames.size() > 0) {
            AudioFrame frame = frames.poll();

            if (frame != null) {
                processFrame(frame);
            } else {
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException ignored) {
                    // Continue draining until input has stopped.
                }
            }

            long now = System.currentTimeMillis();

            if (now - lastLog >= 5000L) {
                Log.i(TAG,
                        "frames=" + receivedFrames
                                + " submitted=" + submittedBlocks
                                + " rejected=" + rejectedBlocks
                                + " queue=" + frames.size()
                                + " dropped=" + frames.droppedCount());

                lastLog = now;
            }
        }

        SpeechEngine engine = speechEngine;

        if (engine != null) {
            try {
                engine.finishSession();
            } catch (Throwable error) {
                Log.e(TAG, "Unable to finish ASR session", error);
            }
        }

        closeEngine();

        Log.i(TAG,
                "ASR audio drain completed. frames="
                        + receivedFrames
                        + " submitted=" + submittedBlocks
                        + " rejected=" + rejectedBlocks
                        + " dropped=" + frames.droppedCount());

        finishSessionAndStopService();
    }

    private void processFrame(AudioFrame frame) {
        AudioSession session = activeSession;

        if (session == null
                || !sessions.isCurrent(
                        frame.sessionId,
                        frame.generation)) {
            return;
        }

        receivedFrames++;

        SpeechEngine engine = speechEngine;

        try {
            boolean sourceDiscontinuity =
                    frame.discontinuity
                    || (hasExpectedSourcePosition
                    && (frame.sourceSampleFrameIndex
                    != expectedNextSourceSampleFrameIndex
                    || !frame.sourceId.equals(lastSourceId)));

            boolean discontinuity =
                    sourceDiscontinuity || asrInputGapPending;

            // Queue the boundary before submitting any audio from
            // the new segment. This also applies when preprocessing
            // produces zero samples during FIR warm-up.
            if (discontinuity) {
                if (engine != null) {
                    engine.signalDiscontinuity();
                    asrInputGapPending = false;

                    Log.w(TAG,
                            "ASR audio discontinuity: source="
                                    + frame.sourceId
                                    + " sampleIndex="
                                    + frame.sourceSampleFrameIndex);
                } else {
                    asrInputGapPending = true;
                }
            }

            float[] samples = preprocessor.process(frame);

            expectedNextSourceSampleFrameIndex =
                    frame.sourceSampleFrameIndex + frame.sampleCount;

            hasExpectedSourcePosition = true;
            lastSourceId = frame.sourceId;

            if (samples.length == 0) {
                return;
            }

            if (engine == null) {
                Log.e(TAG, "Speech engine is unavailable");
                asrInputGapPending = true;
                return;
            }

            boolean accepted = engine.acceptAudio(
                    samples,
                    frame.timestampUs
            );

            if (accepted) {
                submittedBlocks++;
            } else {
                rejectedBlocks++;
                asrInputGapPending = true;

                if (rejectedBlocks == 1
                        || rejectedBlocks % 20 == 0) {
                    Log.w(TAG,
                            "ASR rejected audio block; total="
                                    + rejectedBlocks);
                }
            }

        } catch (Throwable error) {
            // This frame did not reliably reach ASR. The next
            // valid frame must start a new recognition segment.
            asrInputGapPending = true;

            Log.e(TAG, "Audio preprocessing or submission failed", error);
        }
    }

    private void requestStop(boolean updateStatus) {
        SystemAudioPolicyInput activeInput;

        synchronized (this) {
            if (stopRequested) {
                return;
            }

            stopRequested = true;
            activeInput = input;

            if (activeInput == null) {
                inputStopped = true;
            }
        }

        if (updateStatus) {
            updateNotification(
                    "正在停止音频并处理剩余识别数据"
            );
        }

        if (activeInput != null) {
            try {
                activeInput.stop();
            } catch (Throwable error) {
                Log.e(TAG, "Unable to stop audio input", error);
            }
        }
    }

    private void closeEngine() {
        if (!engineClosed.compareAndSet(false, true)) {
            return;
        }

        SpeechEngine engine = speechEngine;
        speechEngine = null;

        if (engine != null) {
            try {
                engine.close();
            } catch (Throwable error) {
                Log.e(TAG, "Unable to close ASR engine", error);
            }
        }
    }

    private void finishWithoutInput() {
        sessions.end();
        activeSession = null;

        pipelineStarted.set(false);

        main.post(() -> {
            stopForeground(true);
            stopSelf();
        });
    }

    private void finishSessionAndStopService() {
        sessions.end();
        activeSession = null;

        input = null;
        drainThread = null;

        pipelineStarted.set(false);

        main.post(() -> {
            stopForeground(true);
            stopSelf();
        });
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel =
                    new NotificationChannel(
                            CHANNEL_ID,
                            "LiveSub AI 音频服务",
                            NotificationManager.IMPORTANCE_LOW
                    );

            NotificationManager manager =
                    getSystemService(NotificationManager.class);

            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private Notification notification(String message) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("LiveSub AI")
                    .setContentText(message)
                    .setSmallIcon(
                            android.R.drawable.ic_btn_speak_now
                    )
                    .setOngoing(true)
                    .build();
        }

        return new Notification.Builder(this)
                .setContentTitle("LiveSub AI")
                .setContentText(message)
                .setSmallIcon(
                        android.R.drawable.ic_btn_speak_now
                )
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String message) {
        NotificationManager manager =
                (NotificationManager) getSystemService(
                        NOTIFICATION_SERVICE
                );

        if (manager != null) {
            manager.notify(
                    NOTIFICATION_ID,
                    notification(message)
            );
        }
    }

    @Override
    public void onDestroy() {
        requestStop(false);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
