
package com.womomo8.livesub.audio.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.util.Log;

import com.womomo8.livesub.audio.AudioFrame;
import com.womomo8.livesub.audio.BoundedAudioFrameQueue;
import com.womomo8.livesub.core.AudioSession;
import com.womomo8.livesub.service.SystemAudioCaptureService;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LiveSub AI 核心进程的系统音频采集客户端。
 *
 * 职责：
 * 1. 创建核心进程持有的 PCM 共享内存。
 * 2. 绑定独立系统音频采集服务。
 * 3. 通过 Binder 传递共享内存和会话信息。
 * 4. 在同步回调中复制 PCM 并重建 AudioFrame。
 * 5. 将完整 AudioFrame 送入现有有界音频队列。
 * 6. 管理停止、断开和共享内存释放。
 *
 * 本类不执行音频预处理和 ASR。
 */
public final class AudioCaptureClient {

    private static final String TAG = "LiveSubCaptureClient";

    private static final long BIND_TIMEOUT_SECONDS = 15L;

    private static final String CAPTURE_SOURCE_ID =
            "system-audio";

    public interface Listener {

        void onError(String stage, Throwable error);

        void onStopped(AudioSession session);
    }

    private final Context context;
    private final BoundedAudioFrameQueue frames;
    private final Listener listener;

    private final Object lock = new Object();

    private final AtomicBoolean stopped =
            new AtomicBoolean(false);

    private final AtomicBoolean stopNotified =
            new AtomicBoolean(false);

    private final CountDownLatch connectedLatch =
            new CountDownLatch(1);

    private volatile IAudioCaptureService remoteService;

    private volatile SharedPcmBuffer pcmBuffer;

    private volatile AudioSession activeSession;

    private volatile String activeTimelineSegmentId;

    private volatile boolean bound;

    private volatile boolean started;

    private final ServiceConnection connection =
            new ServiceConnection() {

        @Override
        public void onServiceConnected(
                ComponentName name,
                IBinder service) {

            synchronized (lock) {
                if (!stopped.get()) {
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

            remoteService = null;

            terminateSession(
                    "binder-disconnected",
                    new IllegalStateException(
                            "System audio capture service disconnected")
            );
        }

        @Override
        public void onBindingDied(ComponentName name) {

            Log.e(TAG, "Capture service binding died: " + name);

            remoteService = null;

            terminateSession(
                    "binder-binding-died",
                    new IllegalStateException(
                            "System audio capture binding died")
            );
        }

        @Override
        public void onNullBinding(ComponentName name) {

            Log.e(TAG, "Capture service returned a null binding");

            remoteService = null;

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

            if (stopped.get()) {
                return false;
            }

            AudioSession session = activeSession;
            SharedPcmBuffer buffer = pcmBuffer;

            if (session == null || buffer == null) {
                return false;
            }

            if (!session.sessionId.equals(sessionId)
                    || session.generation != generation
                    || !CAPTURE_SOURCE_ID.equals(sourceId)
                    || timelineSegmentId == null
                    || !timelineSegmentId.equals(
                            activeTimelineSegmentId)) {

                reportError(
                        "frame-identity",
                        new IllegalStateException(
                                "Received PCM frame with mismatched identity")
                );

                return false;
            }

            try {
                if (sampleRate != 48000
                        || channels != 2
                        || sampleCount <= 0
                        || sequence < 0L
                        || sourceSampleFrameIndex < 0L) {

                    throw new IllegalArgumentException(
                            "Invalid PCM frame metadata");
                }

                short[] pcm16 = buffer.read(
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

                return true;

            } catch (Throwable error) {

                reportError("pcm-receive", error);

                return false;
            }
        }

        @Override
        public void onError(
                String sessionId,
                long generation,
                String stage,
                String message) {

            AudioSession session = activeSession;

            if (session == null
                    || !session.sessionId.equals(sessionId)
                    || session.generation != generation) {
                return;
            }

            reportError(
                    stage,
                    new IllegalStateException(
                            message == null
                                    ? "Unknown capture error"
                                    : message)
            );
        }

        @Override
        public void onStopped(
                String sessionId,
                long generation) {

            AudioSession session = activeSession;

            if (session == null
                    || !session.sessionId.equals(sessionId)
                    || session.generation != generation) {
                return;
            }

            finishLocalResources();
            notifyStopped(session);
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

        this.context = context.getApplicationContext();
        this.frames = frames;
        this.listener = listener;
    }

    /**
     * 绑定采集服务并启动指定会话。
     *
     * 必须从工作线程调用，不能从主线程调用。
     *
     * 返回 true 表示采集服务接受了启动请求，
     * 且客户端尚未收到会话终止通知。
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

        synchronized (lock) {

            if (started || bound || activeSession != null) {
                throw new IllegalStateException(
                        "Audio capture client is already active");
            }

            stopped.set(false);
            stopNotified.set(false);

            activeSession = session;
            activeTimelineSegmentId = timelineSegmentId;

            pcmBuffer = SharedPcmBuffer.createReaderOwner(
                    "LiveSub-PCM-" + session.generation,
                    SharedPcmBuffer.DEFAULT_CAPACITY_SHORTS
            );
        }

        Intent intent = new Intent(
                context,
                SystemAudioCaptureService.class
        );

        boolean bindResult;

        try {
            bindResult = context.bindService(
                    intent,
                    connection,
                    Context.BIND_AUTO_CREATE
            );

        } catch (Exception error) {
            finishLocalResources();
            throw error;

        } catch (Error error) {
            finishLocalResources();
            throw error;
        }

        if (!bindResult) {
            finishLocalResources();

            throw new IllegalStateException(
                    "Unable to bind system audio capture service");
        }

        bound = true;

        boolean connected;

        try {
            connected = connectedLatch.await(
                    BIND_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS
            );

        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            finishLocalResources();
            throw error;
        }

        if (!connected) {
            finishLocalResources();

            throw new IllegalStateException(
                    "Timed out waiting for capture service connection");
        }

        IAudioCaptureService service = remoteService;
        SharedPcmBuffer buffer = pcmBuffer;

        if (service == null || buffer == null || stopped.get()) {
            finishLocalResources();

            throw new IllegalStateException(
                    "Capture service or shared memory is unavailable");
        }

        boolean accepted;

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

        } catch (RemoteException error) {
            finishLocalResources();
            throw error;
        }

        if (!accepted || stopped.get()) {
            finishLocalResources();

            throw new IllegalStateException(
                    "Capture service rejected or terminated the start request");
        }

        synchronized (lock) {
            if (stopped.get()
                    || activeSession == null
                    || !session.sessionId.equals(
                            activeSession.sessionId)
                    || session.generation
                            != activeSession.generation) {

                finishLocalResources();

                throw new IllegalStateException(
                        "Capture session ended during startup");
            }

            started = true;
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
     * 只停止匹配的 sessionId 和 generation。
     */
    public void stop(
            String sessionId,
            long generation) {

        AudioSession session = activeSession;

        if (session == null
                || !session.sessionId.equals(sessionId)
                || session.generation != generation) {
            return;
        }

        if (!stopped.compareAndSet(false, true)) {
            return;
        }

        connectedLatch.countDown();

        IAudioCaptureService service = remoteService;

        if (service != null) {
            try {
                service.stopCapture(sessionId, generation);

            } catch (RemoteException error) {

                Log.e(TAG,
                        "Unable to send capture stop request",
                        error);

                reportError("binder-stop", error);

                finishLocalResources();
                notifyStopped(session);

            }

        } else {
            finishLocalResources();
            notifyStopped(session);
        }
    }

    public boolean isStarted() {
        return started && !stopped.get();
    }

    private void reportError(
            String stage,
            Throwable error) {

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

    /**
     * 统一处理采集会话意外终止。
     *
     * 先报告错误，再释放本地资源，最后通知主服务输入结束。
     */
    private void terminateSession(
            String stage,
            Throwable error) {

        AudioSession session = activeSession;

        if (session == null) {
            connectedLatch.countDown();
            finishLocalResources();
            return;
        }

        reportError(stage, error);

        finishLocalResources();
        notifyStopped(session);
    }

    /**
     * 确保主服务最多收到一次停止通知。
     */
    private void notifyStopped(AudioSession session) {

        if (session == null
                || !stopNotified.compareAndSet(false, true)) {
            return;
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

    /**
     * 释放核心进程本地资源。
     *
     * 采集端收到停止通知或 Binder 断开后，
     * 核心端不再保留共享内存映射。
     */
    private void finishLocalResources() {

        stopped.set(true);
        connectedLatch.countDown();

        SharedPcmBuffer buffer;

        synchronized (lock) {

            buffer = pcmBuffer;
            pcmBuffer = null;

            remoteService = null;
            started = false;

            activeSession = null;
            activeTimelineSegmentId = null;
        }

        if (buffer != null) {
            buffer.close();
        }

        if (bound) {
            bound = false;

            try {
                context.unbindService(connection);
            } catch (IllegalArgumentException error) {
                Log.w(TAG,
                        "Capture service was already unbound",
                        error);
            }
        }
    }
}
