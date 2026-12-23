package com.womomo8.livesub.audio;

import com.womomo8.livesub.core.AudioSession;

public interface AudioInput {
    interface Listener {
        void onFrame(AudioFrame frame);
        void onError(String stage, Throwable error);
        void onStopped(AudioSession session);
    }
    void start(AudioSession session, Listener listener) throws Exception;
    void stop();
    boolean isRunning();
}
