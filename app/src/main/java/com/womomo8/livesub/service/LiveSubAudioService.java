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
import com.womomo8.livesub.audio.BoundedAudioFrameQueue;
import com.womomo8.livesub.audio.SystemAudioPolicyInput;
import com.womomo8.livesub.core.AudioSession;
import com.womomo8.livesub.core.SessionManager;

public final class LiveSubAudioService extends Service {
    public static final String ACTION_START = "com.womomo8.livesub.action.START";
    public static final String ACTION_STOP = "com.womomo8.livesub.action.STOP";
    private static final String TAG = "LiveSubAudio";
    private static final String CHANNEL_ID = "livesub_audio";
    private static final int NOTIFICATION_ID = 2801;

    private final BoundedAudioFrameQueue frames = new BoundedAudioFrameQueue(24);
    private final SessionManager sessions = new SessionManager();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopRequested;
    private volatile boolean inputStopped = true;
    private volatile boolean draining;
    private SystemAudioPolicyInput input;
    private Thread drainThread;
    private long receivedFrames;
    private long receivedSamples;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            requestStop();
            return START_NOT_STICKY;
        }
        createChannel();
        startForeground(NOTIFICATION_ID, notification("正在启动系统音频入口"));
        startPipeline();
        return START_NOT_STICKY;
    }

    private synchronized void startPipeline() {
        // Do not overlap a new producer with an old producer/drain thread.
        if (input != null || (drainThread != null && drainThread.isAlive())) return;
        stopRequested = false;
        inputStopped = false;
        draining = true;
        frames.clear();
        receivedFrames = 0L;
        receivedSamples = 0L;

        AudioSession session = sessions.begin();
        input = new SystemAudioPolicyInput(this);
        drainThread = new Thread(this::drainFrames, "LiveSub-FrameQueue");
        drainThread.start();

        try {
            input.start(session, new com.womomo8.livesub.audio.AudioInput.Listener() {
                @Override public void onFrame(AudioFrame frame) { frames.offer(frame); }
                @Override public void onError(String stage, Throwable error) {
                    Log.e(TAG, "Audio input error at " + stage, error);
                    updateNotification("音频输入异常：" + stage);
                }
                @Override public void onStopped(AudioSession ended) {
                    inputStopped = true;
                    Log.i(TAG, "Audio input stopped for session " + ended.sessionId);
                    finishDrainIfReady();
                }
            });
            updateNotification("系统音频入口运行中（48kHz 双声道）");
            Log.i(TAG, "AudioPolicy input started: 48kHz stereo PCM16");
        } catch (Throwable error) {
            Log.e(TAG, "Unable to start AudioPolicy input", error);
            inputStopped = true;
            stopRequested = true;
            draining = false;
            sessions.end();
            updateNotification("音频入口启动失败；请检查系统特权权限");
            finishDrainIfReady();
        }
    }

    private void drainFrames() {
        long lastLog = System.currentTimeMillis();
        while (draining || !inputStopped || frames.size() > 0) {
            AudioFrame frame = frames.poll();
            if (frame != null) {
                if (sessions.isCurrent(frame.sessionId, frame.generation)) {
                    receivedFrames++;
                    receivedSamples += frame.pcm16.length;
                }
            } else {
                try { Thread.sleep(20L); }
                catch (InterruptedException ignored) { /* re-check lifecycle flags */ }
            }
            long now = System.currentTimeMillis();
            if (now - lastLog >= 5000L) {
                Log.i(TAG, "frames=" + receivedFrames + " samples=" + receivedSamples
                        + " queue=" + frames.size() + " dropped=" + frames.droppedCount());
                lastLog = now;
            }
        }
        Log.i(TAG, "Audio frame drain completed. frames=" + receivedFrames
                + " samples=" + receivedSamples + " dropped=" + frames.droppedCount());
        main.post(() -> {
            if (stopRequested) {
                sessions.end();
                stopForeground(true);
                stopSelf();
            }
        });
    }

    private synchronized void requestStop() {
        if (stopRequested) return;
        stopRequested = true;
        draining = false;
        updateNotification("正在停止并清空音频队列");
        if (input != null) input.stop();
        else inputStopped = true;
        finishDrainIfReady();
    }

    private void finishDrainIfReady() {
        Thread t = drainThread;
        if (stopRequested && inputStopped && (t == null || !t.isAlive())) {
            main.post(() -> {
                sessions.end();
                stopForeground(true);
                stopSelf();
            });
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "LiveSub AI 音频服务", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private Notification notification(String message) {
        if (Build.VERSION.SDK_INT >= 26) {
            return new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("LiveSub AI")
                    .setContentText(message)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setOngoing(true).build();
        }
        return new Notification.Builder(this)
                .setContentTitle("LiveSub AI")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true).build();
    }

    private void updateNotification(String message) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(NOTIFICATION_ID, notification(message));
    }

    @Override public void onDestroy() {
        requestStop();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
