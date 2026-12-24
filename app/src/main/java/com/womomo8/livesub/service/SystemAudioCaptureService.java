
package com.womomo8.livesub.service;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.util.Log;

import com.womomo8.livesub.audio.AudioFrame;
import com.womomo8.livesub.audio.AudioInput;
import com.womomo8.livesub.audio.SystemAudioPolicyInput;
import com.womomo8.livesub.audio.ipc.IAudioCaptureCallback;
import com.womomo8.livesub.audio.ipc.IAudioCaptureService;
import com.womomo8.livesub.audio.ipc.SharedPcmBuffer;
import com.womomo8.livesub.core.AudioSession;

public final class SystemAudioCaptureService extends Service {

    private static final String TAG = "LiveSubCapture";

    private static final String SYSTEM_AUDIO_SOURCE =
            "system-audio";

    private final Object lock = new Object();

    private volatile SystemAudioPolicyInput input;
    private volatile SharedPcmBuffer pcmBuffer;
    private volatile IAudioCaptureCallback callback;

    private volatile AudioSession activeSession;
    private volatile String activeSourceId;
    private volatile String activeTimelineSegmentId;

    private volatile boolean stopping;

    private final IAudioCaptureService.Stub binder =
            new IAudioCaptureService.Stub() {

        @Override
        public boolean startCapture(
                SharedMemory sharedMemory,
                IAudioCaptureCallback newCallback,
                String sessionId,
                long generation,
                String sourceId,
                String timelineSegmentId) {

            return startCaptureInternal(
                    sharedMemory,
                    newCallback,
                    sessionId,
                    generation,
                    sourceId,
                    timelineSegmentId
            );
        }

        @Override
        public void stopCapture(
                String sessionId,
                long generation) {

            stopCaptureInternal(sessionId, generation);
        }

        @Override
        public boolean isCapturing(
                String sessionId,
                long generation) {

            synchronized (lock) {
                return matchesSession(sessionId, generation)
                        && input != null
                        && input.isRunning()
                        && !stopping;
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "System audio capture service created");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    private boolean startCaptureInternal(
            SharedMemory sharedMemory,
            IAudioCaptureCallback newCallback,
            String sessionId,
            long generation,
            String sourceId,
            String timelineSegmentId) {

        if (sharedMemory == null
                || newCallback == null
                || !isValidIdentity(sessionId)
                || !isValidIdentity(sourceId)
                || !isValidIdentity(timelineSegmentId)
                || generation < 0L) {

            closeSharedMemory(sharedMemory);

            Log.e(TAG, "Rejected capture request: invalid arguments");
            return false;
        }

        /*
         * 当前 SystemAudioPolicyInput 的真实来源标识
         * 固定为 system-audio。
         * 不允许接口参数与实际 AudioFrame 身份不一致。
         */
        if (!SYSTEM_AUDIO_SOURCE.equals(sourceId)) {
            closeSharedMemory(sharedMemory);

            Log.e(TAG, "Rejected unsupported audio source: " + sourceId);
            return false;
        }

        /*
         * 在打开共享内存和创建 AudioPolicy 之前，
         * 先检查系统音频采集所需权限。
         *
         * 这里直接使用本次 Binder 请求的 callback 和身份，
         * 不依赖尚未建立的全局会话字段。
         */
        String missingPermissions = getMissingRequiredPermissions();

        if (!missingPermissions.isEmpty()) {
            reportStartupError(
                    newCallback,
                    sessionId,
                    generation,
                    "permission-preflight",
                    "Missing required system-audio permissions: "
                            + missingPermissions
            );

            closeSharedMemory(sharedMemory);
            return false;
        }

        synchronized (lock) {

            if (input != null || pcmBuffer != null) {
                closeSharedMemory(sharedMemory);

                Log.w(TAG, "Capture is already active");
                return false;
            }

            SharedPcmBuffer createdBuffer = null;
            SystemAudioPolicyInput createdInput = null;

            try {
                /*
                 * 核心进程创建共享内存。
                 * 采集进程在这里建立读写映射。
                 */
                createdBuffer = SharedPcmBuffer.openWriter(
                        sharedMemory,
                        SharedPcmBuffer.DEFAULT_CAPACITY_SHORTS
                );

                if (createdBuffer.getCapacityShorts()
                        < SharedPcmBuffer.DEFAULT_CAPACITY_SHORTS) {
                    throw new IllegalStateException(
                            "Shared PCM buffer capacity is insufficient");
                }

                AudioSession session =
                        new AudioSession(sessionId, generation);

                createdInput =
                        new SystemAudioPolicyInput(
                                getApplicationContext()
                        );

                pcmBuffer = createdBuffer;
                callback = newCallback;
                activeSession = session;
                activeSourceId = sourceId;
                activeTimelineSegmentId = timelineSegmentId;
                input = createdInput;
                stopping = false;

                /*
                 * 保留原有系统音频采集实现。
                 * 只改变 PCM 帧离开采集进程的方式。
                 */
                createdInput.start(
                        session,
                        timelineSegmentId,
                        new AudioInput.Listener() {

                    @Override
                    public void onFrame(AudioFrame frame) {
                        deliverFrame(frame);
                    }

                    @Override
                    public void onError(
                            String stage,
                            Throwable error) {

                        notifyError(
                                stage,
                                error == null
                                        ? "Unknown audio input error"
                                        : error.toString()
                        );
                    }

                    @Override
                    public void onStopped(AudioSession ended) {
                        handleInputStopped(ended);
                    }
                });

                Log.i(TAG,
                        "Capture accepted: session=" + sessionId
                                + " generation=" + generation
                                + " source=" + sourceId
                                + " timeline=" + timelineSegmentId);

                return true;

            } catch (Throwable error) {

                Log.e(TAG, "Unable to start system audio capture", error);

                /*
                 * 在清空 callback 和会话字段之前，
                 * 把启动失败原因报告给核心进程。
                 */
                String stage = createdBuffer == null
                        ? "shared-memory-open"
                        : "audio-policy-start";

                String message = error.getMessage();

                if (message == null || message.trim().isEmpty()) {
                    message = error.toString();
                }

                reportStartupError(
                        newCallback,
                        sessionId,
                        generation,
                        stage,
                        message
                );

                stopping = true;

                input = null;
                callback = null;
                activeSession = null;
                activeSourceId = null;
                activeTimelineSegmentId = null;

                if (createdInput != null) {
                    try {
                        createdInput.stop();
                    } catch (Throwable ignored) {
                    }
                }

                if (createdBuffer != null) {
                    createdBuffer.close();
                } else {
                    closeSharedMemory(sharedMemory);
                }

                pcmBuffer = null;
                stopping = false;

                return false;
            }
        }
    }

    /**
     * 检查系统音频采集所需权限。
     */
    private String getMissingRequiredPermissions() {

        StringBuilder missing = new StringBuilder();

        appendMissingPermission(
                missing,
                "android.permission.MODIFY_AUDIO_ROUTING"
        );

        appendMissingPermission(
                missing,
                "android.permission.CAPTURE_AUDIO_OUTPUT"
        );

        appendMissingPermission(
                missing,
                "android.permission.RECORD_AUDIO"
        );

        return missing.toString();
    }

    private void appendMissingPermission(
            StringBuilder missing,
            String permission) {

        if (checkSelfPermission(permission)
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }

        if (missing.length() > 0) {
            missing.append(", ");
        }

        missing.append(permission);
    }

    /**
     * 报告启动阶段错误。
     *
     * 必须使用本次请求的 callback 和身份，
     * 不依赖可能尚未设置或已经清理的全局字段。
     */
    private void reportStartupError(
            IAudioCaptureCallback target,
            String sessionId,
            long generation,
            String stage,
            String message) {

        if (target == null) {
            return;
        }

        try {
            target.onError(
                    sessionId,
                    generation,
                    stage,
                    message
            );
        } catch (RemoteException callbackError) {
            Log.w(TAG,
                    "Unable to report capture startup error",
                    callbackError);
        }
    }

    /**
     * 将 PCM 写入共享内存，再通过同步 Binder 回调
     * 通知核心进程读取。
     */
    private void deliverFrame(AudioFrame frame) {

        if (frame == null || stopping) {
            return;
        }

        SharedPcmBuffer buffer = pcmBuffer;
        IAudioCaptureCallback target = callback;
        AudioSession session = activeSession;

        if (buffer == null || target == null || session == null) {
            return;
        }

        if (!session.sessionId.equals(frame.sessionId)
                || session.generation != frame.generation
                || !activeSourceId.equals(frame.sourceId)
                || !activeTimelineSegmentId.equals(
                        frame.timelineSegmentId)) {

            Log.w(TAG, "Rejected frame with mismatched identity");
            stopCurrentCapture();
            return;
        }

        try {
            if (frame.encoding != AudioFormat.ENCODING_PCM_16BIT
                    || frame.channels != 2
                    || frame.sampleRate != 48000) {

                throw new IllegalArgumentException(
                        "Unexpected system audio format");
            }

            /*
             * 单槽共享内存：
             * 写入完成后必须等待同步 Binder 回调返回，
             * 才能继续接收下一帧。
             */
            buffer.write(
                    frame.pcm16,
                    frame.sampleCount,
                    frame.channels
            );

            boolean accepted = target.onFrameReady(
                    frame.sessionId,
                    frame.generation,
                    frame.sourceId,
                    frame.sequence,
                    frame.timestampUs,
                    frame.sampleRate,
                    frame.channels,
                    frame.encoding,
                    frame.sampleCount,
                    frame.sourceSampleFrameIndex,
                    frame.timelineSegmentId,
                    frame.discontinuity,
                    frame.discontinuityReason
            );

            if (!accepted) {
                Log.w(TAG,
                        "Core process rejected frame: sequence="
                                + frame.sequence);

                stopCurrentCapture();
            }

        } catch (RemoteException error) {

            Log.e(TAG, "Core process Binder connection lost", error);
            stopCurrentCapture();

        } catch (Throwable error) {

            Log.e(TAG, "Unable to deliver PCM frame", error);
            notifyError("pcm-delivery", error.toString());
            stopCurrentCapture();
        }
    }

    private void stopCaptureInternal(
            String sessionId,
            long generation) {

        synchronized (lock) {

            if (!matchesSession(sessionId, generation)) {
                return;
            }

            stopping = true;

            SystemAudioPolicyInput activeInput = input;

            if (activeInput != null) {
                activeInput.stop();
            }
        }
    }

    private void stopCurrentCapture() {

        SystemAudioPolicyInput activeInput = input;

        if (activeInput == null) {
            return;
        }

        stopping = true;

        try {
            activeInput.stop();
        } catch (Throwable error) {
            Log.e(TAG, "Unable to stop capture", error);
        }
    }

    private void notifyError(String stage, String message) {

        IAudioCaptureCallback target = callback;
        AudioSession session = activeSession;

        if (target == null || session == null) {
            return;
        }

        try {
            target.onError(
                    session.sessionId,
                    session.generation,
                    stage,
                    message
            );
        } catch (RemoteException error) {
            Log.w(TAG, "Unable to report capture error", error);
        }
    }

    private void handleInputStopped(AudioSession ended) {

        if (ended == null) {
            return;
        }

        IAudioCaptureCallback target;
        SharedPcmBuffer buffer;

        synchronized (lock) {

            if (!matchesSession(
                    ended.sessionId,
                    ended.generation)) {
                return;
            }

            stopping = true;

            target = callback;
            buffer = pcmBuffer;

            input = null;
            pcmBuffer = null;
            callback = null;

            activeSession = null;
            activeSourceId = null;
            activeTimelineSegmentId = null;
        }

        /*
         * 通知核心进程采集已经结束。
         * 通知完成后再释放采集进程的映射。
         */
        if (target != null) {
            try {
                target.onStopped(
                        ended.sessionId,
                        ended.generation
                );
            } catch (RemoteException error) {
                Log.w(TAG, "Unable to report capture stopped", error);
            }
        }

        if (buffer != null) {
            buffer.close();
        }

        stopping = false;

        Log.i(TAG,
                "Capture stopped: session=" + ended.sessionId
                        + " generation=" + ended.generation);
    }

    private boolean matchesSession(
            String sessionId,
            long generation) {

        AudioSession session = activeSession;

        return session != null
                && session.sessionId.equals(sessionId)
                && session.generation == generation;
    }

    private static boolean isValidIdentity(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static void closeSharedMemory(SharedMemory memory) {
        if (memory == null) {
            return;
        }

        try {
            memory.close();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {

        Log.i(TAG, "System audio capture service destroying");

        SystemAudioPolicyInput activeInput = input;

        if (activeInput != null) {
            stopping = true;

            try {
                activeInput.stop();
            } catch (Throwable error) {
                Log.e(TAG, "Unable to stop input during destruction", error);
            }
        } else {
            SharedPcmBuffer buffer = pcmBuffer;
            pcmBuffer = null;

            if (buffer != null) {
                buffer.close();
            }
        }

        super.onDestroy();
    }
}
