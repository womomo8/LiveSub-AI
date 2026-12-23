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

public final class LiveSubAudioService extends Service {
    public static final String ACTION_START =
            "com.womomo8.livesub.action.START";
    public static final String ACTION_STOP =
            "com.womomo8.livesub.action.STOP";

    private static final String TAG = "LiveSubAudio";
    private static final String CHANNEL_ID = "livesub_audio";
    private static final int NOTIFICATION_ID = 2801;

    private final BoundedAudioFrameQueue frames =
            new BoundedAudioFrameQueue(24);

    private final SessionManager sessions = new SessionManager();
    private final Handler main =
            new Handler(Looper.getMainLooper());

    private volatile boolean stopRequested;
    private volatile boolean inputStopped = true;

    private volatile SystemAudioPolicyInput input;
    private volatile Thread drainThread;

    private boolean pipelineStarted;

    private long receivedFrames;
    private long receivedSamples;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null
                ? ACTION_START : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            requestStop(true);

            if (drainThread == null) {
                stopForeground(true);
                stopSelf(startId);
            }

            return START_NOT_STICKY;
        }

        createChannel();
        startForeground(
                NOTIFICATION_ID,
                notification("正在启动系统音频入口")
        );

        startPipeline();
        return START_NOT_STICKY;
    }

    private void startPipeline() {
        final AudioSession session;
        final SystemAudioPolicyInput createdInput;

        synchronized (this) {
            // 一个 Service 实例只负责一个音频会话。
            if (pipelineStarted) {
                return;
            }

            pipelineStarted = true;
            stopRequested = false;
            inputStopped = false;

            frames.clear();
            receivedFrames = 0L;
            receivedSamples = 0L;

            session = sessions.begin();

            createdInput = new SystemAudioPolicyInput(this);
            input = createdInput;

            Thread thread = new Thread(
                    this::drainFrames,
                    "LiveSub-FrameQueue"
            );

            drainThread = thread;
            thread.start();
        }

        try {
            createdInput.start(session, new AudioInput.Listener() {
                @Override
                public void onFrame(AudioFrame frame) {
                    if (frame != null) {
                        frames.offer(frame);
                    }
                }

                @Override
                public void onError(String stage, Throwable error) {
                    Log.e(TAG,
                            "Audio input error at " + stage,
                            error);

                    updateNotification(
                            "音频输入异常：" + stage
                    );
                }

                @Override
                public void onStopped(AudioSession ended) {
                    Log.i(TAG,
                            "Audio input stopped for session "
                                    + (ended == null
                                    ? "unknown"
                                    : ended.sessionId));

                    // onStopped 在最后一个 onFrame 之后执行。
                    // 此后不再有新的帧进入队列。
                    stopRequested = true;
                    inputStopped = true;
                }
            });

            updateNotification(
                    "系统音频入口运行中（48kHz 双声道）"
            );

            Log.i(TAG,
                    "AudioPolicy input started: 48kHz stereo PCM16");

        } catch (Throwable error) {
            Log.e(TAG,
                    "Unable to start AudioPolicy input",
                    error);

            stopRequested = true;
            inputStopped = true;

            updateNotification(
                    "音频入口启动失败；请检查系统特权权限"
            );
        }
    }

    /**
     * 唯一的队列消费者和会话收尾者。
     *
     * 只有输入停止，并且队列完全排空后，
     * 才结束会话和停止 Service。
     */
    private void drainFrames() {
        long lastLog = System.currentTimeMillis();

        while (!inputStopped || frames.size() > 0) {
            AudioFrame frame = frames.poll();

            if (frame != null) {
                if (sessions.isCurrent(
                        frame.sessionId,
                        frame.generation)) {

                    receivedFrames++;
                    receivedSamples += frame.pcm16.length;
                }
            } else {
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ignored) {
                    // 不提前退出；重新检查停止状态和队列。
                }
            }

            long now = System.currentTimeMillis();

            if (now - lastLog >= 5000L) {
                Log.i(TAG,
                        "frames=" + receivedFrames
                                + " samples=" + receivedSamples
                                + " queue=" + frames.size()
                                + " dropped=" + frames.droppedCount());

                lastLog = now;
            }
        }

        Log.i(TAG,
                "Audio frame drain completed. frames="
                        + receivedFrames
                        + " samples=" + receivedSamples
                        + " dropped=" + frames.droppedCount());

        // 只有这个线程负责结束会话，避免重复 sessions.end()。
        sessions.end();

        input = null;
        drainThread = null;

        main.post(() -> {
            stopForeground(true);
            stopSelf();
        });
    }

    /**
     * 更新停止状态和获取输入对象在锁内完成；
     * 真正调用 input.stop() 必须在锁外执行。
     */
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
            updateNotification("正在停止并清空音频队列");
        }

        if (activeInput != null) {
            try {
                activeInput.stop();
            } catch (Throwable error) {
                Log.e(TAG, "Unable to stop audio input", error);
            }
        }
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
