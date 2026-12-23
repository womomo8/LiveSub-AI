package com.womomo8.livesub.speech;

import java.io.File;

/**
 * Common interface for streaming speech recognition engines.
 *
 * Audio input must be 16kHz mono normalized float samples.
 */
public interface SpeechEngine {

    interface Listener {

        /**
         * Called when partial or final recognition text is available.
         */
        void onResult(SpeechResult result);

        /**
         * Called when the recognition engine encounters an error.
         */
        void onError(
                String sessionId,
                long generation,
                Throwable error);
    }

    /**
     * Set the result listener.
     */
    void setListener(Listener listener);

    /**
     * Load the recognition model from an external directory.
     */
    void initialize(File modelDirectory) throws Exception;

    /**
     * Start a new recognition session.
     */
    void startSession(
            String sessionId,
            long generation);

    /**
     * Notify the engine that the audio timeline has a discontinuity.
     *
     * The current recognition segment must be finalized as far as
     * possible, and subsequent audio must use a fresh recognition
     * stream.
     *
     * This does not end the playback session and must preserve
     * sessionId and generation.
     *
     * Implementations should serialize this boundary with audio
     * submission so that audio before and after the gap cannot
     * enter the same recognition stream.
     */
    default void signalDiscontinuity() {
        // Optional for engines that do not support streaming segments.
    }

    /**
     * Submit 16kHz mono float samples.
     *
     * timestampUs is the capture-arrival timestamp.
     *
     * Returns false if the engine cannot accept the audio.
     * The caller must not silently discard rejected audio.
     */
    boolean acceptAudio(
            float[] samples,
            long timestampUs);

    /**
     * Finish the current session and process remaining audio.
     */
    void finishSession();

    /**
     * Release all engine resources.
     */
    void close();
}
