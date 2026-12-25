
package com.womomo8.livesub.audio.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.SharedMemory;
import android.util.Log;

import com.womomo8.livesub.audio.AudioFrame;
import com.womomo8.livesub.audio.BoundedAudioFrameQueue;
import com.womomo8.livesub.core.AudioSession;
import com.womomo8.livesub.service.SystemAudioCaptureService;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * LiveSub AI 核心进程的系统音频采集客户端。
 *
 * PCM 通过 SharedMemory 传输。
 * Binder 只负责启动、停止和帧元数据通知。
 *
 * 本类只允许使用一次。一次会话结束后应创建新的客户端实例。
 */
public final class AudioCaptureClient {

    private static final String TAG = "LiveSubCaptureClient";

    private static final long BIND_TIMEOUT_SECONDS = 15L;

    private static final String CAPTURE_SOURCE_ID = "system-audio";

    public interface Listener {
        void onError(String stage, Throwable error);

        void onFirstFrame(AudioSession session);

        void onStopped(AudioSession session);
    }

    private final Context context;
    private final BoundedAudioFrameQueue frames;
    private final Listener listener;

    /**
     * 所有会话状态均由 lock 保护。
     */
    private final Object lock = new Object();

    private final CountDownLatch connectedLatch = new CountDownLatch(1);

    private boolean startUsed;
    private boolean startRequestInFlight;
    private boolean remoteStartAccepted;
    private boolean remoteStopped;
    private boolean stopRequested;
    private boolean stopRequestSent;
    private boolean stopNotified;
    private boolean firstFrameNotified;

    /*
     * 缓存启动 Binder 请求期间收到的远程错误。
     *
     * 这些字段必须由 lock 保护。
     */
    private String pendingRemoteErrorStage;
    private Throwable pendingRemoteError;

    private boolean bound;
    private boolean started;

    private IAudioCaptureService remoteService;
    private SharedPcmBuffer pcmBuffer;

    private AudioSession activeSession;
    private String activeTimelineSegmentId;

    private final ServiceConnection connection = new ServiceConnection() {

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {

            synchronized (lock) {
                if (!stopRequested && activeSession != null) {
                    remoteService =
                            IAudioCaptureService.Stub.asInterface(service);
                }
            }

            connectedLatch.countDown();

            Log.i(TAG, "Capture service connected: " + name);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {

            Log.e(TAG, "Capture service disconnected: " + name);

            synchronized (lock) {
                remoteService = null;
            }

            terminateSession(
                    "binder-disconnected",
                    new IllegalStateException(
                            "System audio capture service disconnected")
            );
        }

        @Override
        public void onBindingDied(ComponentName name) {

            Log.e(TAG, "Capture service binding died: " + name);

            synchronized (lock) {
                remoteService = null;
            }

            connectedLatch.countDown();

            terminateSession(
                    "binder-binding-died",
                    new IllegalStateException(
                            "System audio capture binding died")
            );
        }

        @Override
        public void onNullBinding(ComponentName name) {

            Log.e(TAG, "Capture service returned a null binding");

            synchronized (lock) {
                remoteService = null;
            }

            connectedLatch.countDown();

            terminateSession(
                    "binder-null-binding",
                    new IllegalStateException(
                            "System audio capture service returned null binding")
            );
        }
    };

    private final IAudioCaptureCallback callback =
            new IAudioCaptureCallback.Stub() {

        @Override
        public boolean onFrameReady(
                String sessionId,
                long generation,
                String sourceId,
                long sequence,
                long timestampUs,
                int sampleRate,
                int channels,
                int encoding,
                int sampleCount,
                long sourceSampleFrameIndex,
                String timelineSegmentId,
                boolean discontinuity,
                String discontinuityReason) {

            String errorStage = null;
            Throwable frameError = null;
            AudioSession firstFrameSession = null;

            /*
             * 共享内存读取和队列提交在 lock 内完成。
             * 这样清理线程不会在读取过程中关闭映射。
             */
            synchronized (lock) {

                if (stopRequested || activeSession == null
                        || pcmBuffer == null) {
                    return false;
                }

                AudioSession session = activeSession;

                if (!session.sessionId.equals(sessionId)
                        || session.generation != generation
                        || !CAPTURE_SOURCE_ID.equals(sourceId)
                        || timelineSegmentId == null
                        || !timelineSegmentId.equals(
                                activeTimelineSegmentId)) {

                    errorStage = "frame-identity";
                    frameError = new IllegalStateException(
                            "Received PCM frame with mismatched identity");

                } else {
                    try {
                        if (sampleRate != 48000
                                || channels != 2
                                || sampleCount <= 0
                                || sequence < 0L
                                || sourceSampleFrameIndex < 0L) {

                            throw new IllegalArgumentException(
                                    "Invalid PCM frame metadata");
                        }

                        short[] pcm16 = pcmBuffer.read(
                                sampleCount,
                                channels
                        );

                        AudioFrame frame = new AudioFrame(
                                sessionId,
                                generation,
                                sourceId,
                                sequence,
                                timestampUs,
                                sampleRate,
                                channels,
                                encoding,
                                pcm16,
                                sampleCount,
                                sourceSampleFrameIndex,
                                timelineSegmentId,
                                discontinuity,
                                discontinuityReason
                        );

                        frames.offer(frame);

                        if (!firstFrameNotified) {
                            firstFrameNotified = true;
                            firstFrameSession = session;
                        }

                    } catch (Throwable error) {
                        errorStage = "pcm-receive";
                        frameError = error;
                    }
                }
            }

            if (frameError != null) {
                reportError(errorStage, frameError);
                return false;
            }

            if (firstFrameSession != null) {
                notifyFirstFrame(firstFrameSession);
            }

            return true;
        }

        @Override
        public void onError(
                String sessionId,
                long generation,
                String stage,
                String message) {

            boolean deferUntilStartReturns;

            synchronized (lock) {
                if (!matchesActiveSessionLocked(sessionId, generation)) {
                    return;
                }

                /*
                 * startCapture() 尚未返回时，不立即把错误交给
                 * 上层启动流程，也不提前清理资源。
                 *
                 * 先缓存错误，由 start() 在 Binder 返回后统一处理。
                 */
                deferUntilStartReturns = startRequestInFlight;

                if (deferUntilStartReturns) {
                    if (pendingRemoteError == null) {
                        pendingRemoteErrorStage =
                                stage == null ? "remote-capture" : stage;

                        pendingRemoteError = new IllegalStateException(
                                message == null
                                        ? "Unknown capture error"
                                        : message
                        );
                    }
                }
            }

            if (deferUntilStartReturns) {
                Log.w(TAG,
                        "Deferred remote capture error during startup: "
                                + stage + ": " + message);
                return;
            }

            reportError(
                    stage,
                    new IllegalStateException(
                            message == null ? "Unknown capture error" : message)
            );
        }

        @Override
        public void onStopped(String sessionId, long generation) {

            AudioSession session;

            synchronized (lock) {
                if (!matchesActiveSessionLocked(sessionId, generation)) {
                    return;
                }

                remoteStopped = true;
                stopRequested = true;
                started = false;

                session = activeSession;
            }

            connectedLatch.countDown();

            /*
             * 如果 startCapture() 的 Binder 调用尚未返回，
             * 不能在这里关闭共享内存。
             * start() 返回后会完成延迟清理。
             */
            completeTermination(true);

            Log.i(TAG,
                    "Remote capture stopped: session=" + session.sessionId
                            + " generation=" + session.generation);
        }
    };

    public AudioCaptureClient(
            Context context,
            BoundedAudioFrameQueue frames,
            Listener listener) {

        if (context == null || frames == null) {
            throw new IllegalArgumentException(
                    "Context and audio frame queue are required");
        }

        Context applicationContext = context.getApplicationContext();

        this.context = applicationContext != null
                ? applicationContext
                : context;

        this.frames = frames;
        this.listener = listener;
    }

    /**
     * 绑定采集服务并启动指定会话。
     *
     * 必须从工作线程调用，不能从主线程调用。
     *
     * 返回 true 表示远程服务接受了启动请求，
     * 且客户端在返回前没有观察到会话终止。
     */
    public boolean start(
            AudioSession session,
            String timelineSegmentId) throws Exception {

        if (session == null
                || timelineSegmentId == null
                || timelineSegmentId.trim().isEmpty()) {

            throw new IllegalArgumentException(
                    "Invalid audio capture session");
        }

        /*
         * 单次使用检查放在资源初始化 try/catch 之外。
         * 重复调用不能进入异常清理流程，否则可能误清理已有会话。
         */
        synchronized (lock) {
            if (startUsed) {
                throw new IllegalStateException(
                        "Audio capture client can only be used once");
            }

            startUsed = true;
            activeSession = session;
            activeTimelineSegmentId = timelineSegmentId;
        }

        /*
         * 初始化和 bindService 调用在同一把锁内。
         * bound 与 bindService 的返回结果一起更新，
         * 避免 stop 与 bind 返回之间出现解绑竞态。
         */
        try {
            synchronized (lock) {
                pcmBuffer = SharedPcmBuffer.createReaderOwner(
                        "LiveSub-PCM-" + session.generation,
                        SharedPcmBuffer.DEFAULT_CAPACITY_SHORTS
                );

                Intent intent = new Intent(
                        context,
                        SystemAudioCaptureService.class
                );

                boolean bindResult = context.bindService(
                        intent,
                        connection,
                        Context.BIND_AUTO_CREATE
                );

                bound = bindResult;

                if (!bindResult) {
                    throw new IllegalStateException(
                            "Unable to bind system audio capture service");
                }
            }

        } catch (Throwable error) {
            completeTermination(true);
            rethrow(error);
            return false;
        }

        boolean connected;

        try {
            connected = connectedLatch.await(
                    BIND_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS
            );

        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            completeTermination(true);
            throw error;
        }

        if (!connected) {
            completeTermination(true);

            throw new IllegalStateException(
                    "Timed out waiting for capture service connection");
        }

        final IAudioCaptureService service;
        final SharedPcmBuffer buffer;

        /*
         * 在调用 Binder 前标记请求正在进行。
         * 从此刻开始，stop 和 onStopped 都不能提前释放共享内存。
         */
        synchronized (lock) {

            if (stopRequested
                    || activeSession == null
                    || remoteService == null
                    || pcmBuffer == null) {

                service = null;
                buffer = null;

            } else {
                service = remoteService;
                buffer = pcmBuffer;
                startRequestInFlight = true;
            }
        }

        if (service == null || buffer == null) {

            completeTermination(true);

            throw new IllegalStateException(
                    "Capture service or shared memory is unavailable");
        }

        boolean accepted = false;
        Throwable startError = null;

        try {
            SharedMemory sharedMemory =
                    buffer.getSharedMemoryForTransfer();

            accepted = service.startCapture(
                    sharedMemory,
                    callback,
                    session.sessionId,
                    session.generation,
                    CAPTURE_SOURCE_ID,
                    timelineSegmentId
            );

        } catch (Throwable error) {
            startError = error;
        }

        boolean shouldSendStop;
        boolean shouldFailStart;
        boolean remoteAlreadyStopped;

        String deferredErrorStage;
        Throwable deferredError;

        synchronized (lock) {

            startRequestInFlight = false;

            if (startError == null && accepted) {
                remoteStartAccepted = true;
            }

            /*
             * 取出并清除启动期间缓存的异步错误。
             * 这一步与 onError() 使用同一把锁，避免丢失回调。
             */
            deferredErrorStage = pendingRemoteErrorStage;
            deferredError = pendingRemoteError;

            pendingRemoteErrorStage = null;
            pendingRemoteError = null;

            /*
             * 如果远程服务在 Binder 返回前报告了真实采集错误，
             * 将本地会话标记为需要停止。
             *
             * 这不是用户主动停止，而是启动期间发生了远程故障。
             */
            if (deferredError != null) {
                stopRequested = true;
                started = false;
            }

            remoteAlreadyStopped = remoteStopped;

            shouldSendStop = startError == null
                    && accepted
                    && stopRequested
                    && !remoteStopped;

            shouldFailStart = startError != null
                    || !accepted
                    || stopRequested
                    || remoteStopped
                    || activeSession == null;

            if (!shouldFailStart) {
                started = true;
            }
        }

        /*
         * 如果停止请求发生在 Binder start 调用期间，
         * 必须等 startCapture 返回后才能发送远程 stop。
         */
        if (shouldSendStop) {
            sendRemoteStop();
        }

        /*
         * 优先处理启动期间收到的远程异步错误。
         *
         * 如果远程服务已经接受启动请求，但尚未发送 onStopped，
         * sendRemoteStop() 已负责请求远程停止。
         *
         * 此处不能提前关闭共享内存；正常情况下等待 onStopped
         * 回调后由 completeTermination() 统一清理。
         */
        if (deferredError != null) {

            reportError(deferredErrorStage, deferredError);

            if (!accepted || startError != null || remoteAlreadyStopped) {
                completeTermination(true);
            }

            throw new IllegalStateException(
                    "Remote capture failed during startup",
                    deferredError
            );
        }

        if (startError != null || !accepted) {

            if (startError != null) {
                reportError("binder-start", startError);
            }

            completeTermination(true);

            if (startError != null) {
                rethrow(startError);
            }

            throw new IllegalStateException(
                    "Capture service rejected the start request");
        }

        if (shouldFailStart) {

            completeTermination(true);

            throw new IllegalStateException(
                    "Capture session ended during startup");
        }

        Log.i(TAG,
                "Capture started: session=" + session.sessionId
                        + " generation=" + session.generation
                        + " timeline=" + timelineSegmentId);

        return true;
    }

    /**
     * 停止当前会话。
     *
     * 只处理匹配的 sessionId 和 generation。
     */
    public void stop(String sessionId, long generation) {

        boolean sendStop;
        boolean finishNow;

        synchronized (lock) {

            if (!matchesActiveSessionLocked(sessionId, generation)) {
                return;
            }

            stopRequested = true;
            started = false;

            /*
             * startCapture Binder 事务还没返回：
             * 只记录停止意图，不释放共享内存，也不发送远程 stop。
             */
            if (startRequestInFlight) {
                connectedLatch.countDown();
                return;
            }

            sendStop = remoteStartAccepted
                    && !remoteStopped
                    && !stopRequestSent
                    && remoteService != null;

            finishNow = !remoteStartAccepted || remoteStopped;
        }

        connectedLatch.countDown();

        if (sendStop) {
            sendRemoteStop();
        } else if (finishNow) {
            completeTermination(true);
        }
    }

    public boolean isStarted() {
        synchronized (lock) {
            return started && !stopRequested && activeSession != null;
        }
    }

    /**
     * 发送远程停止请求。
     *
     * stopRequestSent 在锁内先行设置，保证最多发送一次。
     * 正常情况下等待服务端 onStopped 回调后再释放共享内存。
     */
    private void sendRemoteStop() {

        final IAudioCaptureService service;
        final AudioSession session;

        synchronized (lock) {

            if (startRequestInFlight
                    || !stopRequested
                    || !remoteStartAccepted
                    || remoteStopped
                    || stopRequestSent
                    || activeSession == null) {
                return;
            }

            service = remoteService;
            session = activeSession;

            if (service != null) {
                stopRequestSent = true;
            }
        }

        if (service == null) {
            completeTermination(true);
            return;
        }

        try {
            service.stopCapture(
                    session.sessionId,
                    session.generation
            );

        } catch (Throwable error) {

            Log.e(TAG, "Unable to send capture stop request", error);

            reportError("binder-stop", error);

            /*
             * 远程停止请求失败，不能继续等待一个可能永远不会到来的回调。
             */
            completeTermination(true);
        }
    }

    /**
     * 处理服务断开、绑定死亡等意外终止。
     */
    private void terminateSession(String stage, Throwable error) {

        AudioSession session;

        synchronized (lock) {

            session = activeSession;

            if (session == null) {
                stopRequested = true;
            } else {
                stopRequested = true;
                started = false;
            }
        }

        connectedLatch.countDown();

        if (session != null) {
            reportError(stage, error);
        }

        /*
         * 若启动 Binder 事务仍在进行，completeTermination
         * 会延迟资源释放，待 start() 收到事务结果后再清理。
         */
        completeTermination(session != null);
    }

    /**
     * 统一清理本地资源。
     *
     * startCapture Binder 调用未返回时绝不释放共享内存。
     * 资源先在锁内摘除，再在锁外 close/unbind。
     */
    private void completeTermination(boolean notify) {

        final SharedPcmBuffer bufferToClose;
        final boolean shouldUnbind;
        final AudioSession sessionToNotify;

        synchronized (lock) {

            stopRequested = true;
            started = false;

            if (startRequestInFlight) {
                return;
            }

            sessionToNotify = activeSession;

            bufferToClose = pcmBuffer;
            pcmBuffer = null;

            remoteService = null;

            shouldUnbind = bound;
            bound = false;

            activeSession = null;
            activeTimelineSegmentId = null;

            remoteStartAccepted = false;
            stopRequestSent = false;

            pendingRemoteErrorStage = null;
            pendingRemoteError = null;
        }

        connectedLatch.countDown();

        if (bufferToClose != null) {
            try {
                bufferToClose.close();
            } catch (Throwable error) {
                Log.w(TAG, "Unable to close local PCM shared memory", error);
            }
        }

        if (shouldUnbind) {
            try {
                context.unbindService(connection);
            } catch (Throwable error) {
                Log.w(TAG, "Unable to unbind capture service", error);
            }
        }

        if (notify && sessionToNotify != null) {
            notifyStopped(sessionToNotify);
        }
    }

    private boolean matchesActiveSessionLocked(
            String sessionId,
            long generation) {

        return activeSession != null
                && activeSession.sessionId.equals(sessionId)
                && activeSession.generation == generation;
    }

    /**
     * 首帧 PCM 已成功进入音频帧队列后通知上层。
     * 回调必须在 lock 外执行，避免上层回调反向调用 stop() 时死锁。
     */
    private void notifyFirstFrame(AudioSession session) {
        Listener target = listener;

        if (target != null) {
            try {
                target.onFirstFrame(session);
            } catch (Throwable callbackError) {
                Log.e(TAG,
                        "Capture first-frame listener failed",
                        callbackError);
            }
        }
    }

    /**
     * 确保主服务最多收到一次停止通知。
     */
    private void notifyStopped(AudioSession session) {

        synchronized (lock) {
            if (stopNotified) {
                return;
            }

            stopNotified = true;
        }

        Listener target = listener;

        if (target != null) {
            try {
                target.onStopped(session);
            } catch (Throwable callbackError) {
                Log.e(TAG,
                        "Capture stopped listener failed",
                        callbackError);
            }
        }
    }

    private void reportError(String stage, Throwable error) {

        Listener target = listener;

        if (target != null) {
            try {
                target.onError(stage, error);
            } catch (Throwable callbackError) {
                Log.e(TAG,
                        "Capture error listener failed",
                        callbackError);
            }
        }
    }

    private static void rethrow(Throwable error) throws Exception {

        if (error instanceof Exception) {
            throw (Exception) error;
        }

        if (error instanceof Error) {
            throw (Error) error;
        }

        throw new RuntimeException(error);
    }
}
