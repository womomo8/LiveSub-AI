
package com.womomo8.livesub.audio;

import com.womomo8.livesub.core.AudioSession;

/**
 * Common contract for audio input sources.
 *
 * The timeline segment identity is created and managed by
 * LiveSubAudioService, then supplied to the input source when
 * the audio session starts.
 */
public interface AudioInput {

    interface Listener {
        void onFrame(AudioFrame frame);

        void onError(String stage, Throwable error);

        void onStopped(AudioSession session);
    }

    /**
     * Starts audio capture for the given session and initial
     * continuous timeline segment.
     *
     * @param session active audio session
     * @param timelineSegmentId initial timeline identity generated
     *                          by LiveSubAudioService
     * @param listener receives captured audio frames and events
     */
    void start(
            AudioSession session,
            String timelineSegmentId,
            Listener listener) throws Exception;

    void stop();

    boolean isRunning();
}
