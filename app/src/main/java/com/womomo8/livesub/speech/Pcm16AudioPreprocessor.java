
package com.womomo8.livesub.speech;

import com.womomo8.livesub.audio.AudioFrame;

/**
 * Converts 48kHz stereo PCM16 into 16kHz mono float audio for ASR.
 *
 * The original AudioFrame is never modified.
 * A streaming FIR filter preserves state across frame boundaries.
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

    private long inputFramesSeen;

    /**
     * Process one interleaved stereo PCM16 frame.
     *
     * Returns normalized mono float samples at 16kHz.
     */
    public synchronized float[] process(AudioFrame frame) {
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

        if ((frame.pcm16.length % INPUT_CHANNELS) != 0) {
            throw new IllegalArgumentException(
                    "Incomplete stereo sample frame");
        }

        int inputFrameCount =
                frame.pcm16.length / INPUT_CHANNELS;

        float[] output =
                new float[(inputFrameCount + 2) / 3];

        int outputCount = 0;

        for (int i = 0; i < frame.pcm16.length; i += 2) {

            // Downmix only at the ASR input boundary.
            float left = frame.pcm16[i] / 32768.0f;
            float right = frame.pcm16[i + 1] / 32768.0f;

            float mono = (left + right) * 0.5f;

            // Shift streaming FIR history.
            System.arraycopy(
                    history, 0,
                    history, 1,
                    history.length - 1);

            history[0] = mono;
            inputFramesSeen++;

            // Wait until the FIR history is filled.
            if (inputFramesSeen < FIR.length) {
                continue;
            }

            // Decimate by exactly 3.
            if ((inputFramesSeen - FIR.length) % 3 != 0) {
                continue;
            }

            float filtered = 0.0f;

            for (int tap = 0; tap < FIR.length; tap++) {
                filtered += FIR[tap] * history[FIR.length - 1 - tap];
            }

            // Keep normalized PCM in the valid float range.
            if (filtered > 1.0f) filtered = 1.0f;
            if (filtered < -1.0f) filtered = -1.0f;

            output[outputCount++] = filtered;
        }

        if (outputCount == output.length) {
            return output;
        }

        float[] exact = new float[outputCount];
        System.arraycopy(output, 0, exact, 0, outputCount);
        return exact;
    }

    /**
     * Reset filter history at a new audio session.
     */
    public synchronized void reset() {
        for (int i = 0; i < history.length; i++) {
            history[i] = 0.0f;
        }

        inputFramesSeen = 0L;
    }
}
