package com.womomo8.livesub.audio.ipc;

import android.content.Context;

import com.womomo8.livesub.audio.BoundedAudioFrameQueue;
import com.womomo8.livesub.audio.DirectAudioInputClient;
import com.womomo8.livesub.core.AudioSession;

public final class AudioCaptureClient {

    public interface Listener {
        void onError(String stage, Throwable error);

        default void onFirstFrame(AudioSession session) {
        }

        void onStopped(AudioSession session);
    }

    private final DirectAudioInputClient directClient;

    private boolean startUsed;

    public AudioCaptureClient(
            Context context,
            BoundedAudioFrameQueue frames,
            Listener listener) {

        if (context == null || frames == null || listener == null) {
            throw new IllegalArgumentException(
                    "Context, audio frame queue and listener are required");
        }

        this.directClient = new DirectAudioInputClient(
                context,
                frames,
                new DirectAudioInputClient.Listener() {

                    @Override
                    public void onError(String stage, Throwable error) {
                        listener.onError(stage, error);
                    }

                    @Override
                    public void onFirstFrame(AudioSession session) {
                        listener.onFirstFrame(session);
                    }

                    @Override
                    public void onStopped(AudioSession session) {
                        listener.onStopped(session);
                    }
                }
        );
    }

    public synchronized boolean start(
            AudioSession session,
            String timelineSegmentId) {

        if (startUsed) {
            throw new IllegalStateException(
                    "Audio capture client can only be used once");
        }

        startUsed = true;

        directClient.start(session, timelineSegmentId);

        return true;
    }

    public void stop(String sessionId, long generation) {
        directClient.stop(sessionId, generation);
    }

    public boolean isStarted() {
        return directClient.isRunning();
    }
}
