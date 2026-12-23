
package com.womomo8.livesub.speech;

import com.womomo8.livesub.audio.AudioFrame;

/**
 * Converts 48kHz stereo PCM16 into 16kHz mono float audio for ASR.
 *
 * The original AudioFrame is never modified.
 * A streaming FIR filter preserves state across continuous frames.
 *
 * When a discontinuity is detected, FIR history is cleared.
 * Decimation phase remains aligned to the source sample timeline.
 */
public final class Pcm16AudioPreprocessor {

    public static final int INPUT_SAMPLE_RATE = 48000;
    public static final int OUTPUT_SAMPLE_RATE = 16000;

    private static final int INPUT_CHANNELS = 2;
    private static final int PCM16_ENCODING = 2;

    private static final float[] FIR = {
        0.0011182952f,
        -0.0038947648f,
        -0.016034918f,
        -0.020363772f,
        0.020951808f,
        0.124497816f,
        0.24450684f,
        0.29843742f,
        0.24450684f,
        0.124497816f,
        0.020951808f,
        -0.020363772f,
        -0.016034918f,
        -0.0038947648f,
        0.0011182952f
    };

    private final float[] history = new float[FIR.length];

    /** Number of input sample frames since the last filter reset. */
    private long inputFramesSeen;

    /** Expected source position immediately after the previous frame. */
    private long expectedNextSourceSampleFrameIndex;

    private boolean hasExpectedSourcePosition;

    /**
     * Process one interleaved stereo PCM16 frame.
     *
     * Returns normalized mono float samples at 16kHz.
     */
    public synchronized float[] process(AudioFrame frame) {
        validateFrame(frame);

        long frameStart = frame.sourceSampleFrameIndex;

        // A queue drop or unexpected source-position change means
        // the previous FIR history must not be reused.
        if (frame.discontinuity
                || (hasExpectedSourcePosition
                && frameStart != expectedNextSourceSampleFrameIndex)) {
            resetFilterHistory();
        }

        int inputFrameCount = frame.sampleCount;

        float[] output =
                new float[(inputFrameCount + 2) / 3];

        int outputCount = 0;

        for (int sample = 0; sample < inputFrameCount; sample++) {
            int pcmIndex = sample * INPUT_CHANNELS;

            // Downmix only at the ASR input boundary.
            float left = frame.pcm16[pcmIndex] / 32768.0f;
            float right = frame.pcm16[pcmIndex + 1] / 32768.0f;

            float mono = (left + right) * 0.5f;

            // Shift streaming FIR history.
            System.arraycopy(
                    history, 0,
                    history, 1,
                    history.length - 1);

            history[0] = mono;
            inputFramesSeen++;

            // Do not filter with incomplete history after a reset.
            if (inputFramesSeen < FIR.length) {
                continue;
            }

            long sourceSampleIndex = frameStart + sample;

            // Keep the original source-timeline decimation phase.
            // The original continuous stream emits at positions
            // 14, 17, 20, ... (zero-based).
            if ((sourceSampleIndex - (FIR.length - 1)) % 3 != 0) {
                continue;
            }

            float filtered = 0.0f;

            for (int tap = 0; tap < FIR.length; tap++) {
                filtered += FIR[tap]
                        * history[FIR.length - 1 - tap];
            }

            // Keep normalized PCM in the valid float range.
            if (filtered > 1.0f) filtered = 1.0f;
            if (filtered < -1.0f) filtered = -1.0f;

            output[outputCount++] = filtered;
        }

        expectedNextSourceSampleFrameIndex =
                frameStart + inputFrameCount;

        hasExpectedSourcePosition = true;

        if (outputCount == output.length) {
            return output;
        }

        float[] exact = new float[outputCount];

        System.arraycopy(
                output, 0,
                exact, 0,
                outputCount);

        return exact;
    }

    private void validateFrame(AudioFrame frame) {
        if (frame == null || frame.pcm16 == null) {
            throw new IllegalArgumentException("AudioFrame is null");
        }

        if (frame.sampleRate != INPUT_SAMPLE_RATE) {
            throw new IllegalArgumentException(
                    "Expected 48000Hz, got " + frame.sampleRate);
        }

        if (frame.channels != INPUT_CHANNELS) {
            throw new IllegalArgumentException(
                    "Expected stereo input, got " + frame.channels);
        }

        if (frame.encoding != PCM16_ENCODING) {
            throw new IllegalArgumentException(
                    "Expected PCM16 input");
        }

        if (frame.sampleCount <= 0
                || (long) frame.sampleCount * INPUT_CHANNELS != frame.pcm16.length) {
            throw new IllegalArgumentException(
                    "PCM length does not match sampleCount");
        }

        if (frame.sourceSampleFrameIndex < 0L) {
            throw new IllegalArgumentException(
                    "Invalid source sample position");
        }
    }

    /**
     * Clears FIR history without changing source timeline tracking.
     *
     * Call this when the audio timeline manager detects a
     * discontinuity that is not necessarily marked on AudioFrame,
     * such as a source change or an ASR input rejection.
     *
     * The original source-position tracking is preserved so that
     * decimation remains aligned to the source sample timeline.
     */
    public synchronized void signalDiscontinuity() {
        resetFilterHistory();
    }

    /**
     * Clears FIR history without changing source timeline tracking.
     */
    private void resetFilterHistory() {
        for (int i = 0; i < history.length; i++) {
            history[i] = 0.0f;
        }

        inputFramesSeen = 0L;
    }

    /**
     * Reset all state at a new audio session.
     */
    public synchronized void reset() {
        resetFilterHistory();

        expectedNextSourceSampleFrameIndex = 0L;
        hasExpectedSourcePosition = false;
    }
}
