package com.womomo8.livesub.audio;

/**
 * PCM16 audio block.
 *
 * timestampUs is elapsedRealtime-based capture-arrival time,
 * not hardware sample time or media PTS.
 *
 * sampleCount is the number of sample frames per channel.
 * sourceSampleFrameIndex is the first sample-frame position
 * within the current continuous source timeline.
 */
public final class AudioFrame {

    public final String sessionId;
    public final long generation;
    public final String sourceId;
    public final long sequence;

    public final long timestampUs;

    public final int sampleRate;
    public final int channels;
    public final int encoding;

    public final short[] pcm16;

    /** Number of sample frames per channel. */
    public final int sampleCount;

    /** First sample-frame position in the source timeline. */
    public final long sourceSampleFrameIndex;

    /** True when this frame starts after a known audio gap. */
    public final boolean discontinuity;

    public AudioFrame(
            String sessionId,
            long generation,
            String sourceId,
            long sequence,
            long timestampUs,
            int sampleRate,
            int channels,
            int encoding,
            short[] pcm16,
            int sampleCount,
            long sourceSampleFrameIndex,
            boolean discontinuity) {

        if (sessionId == null || sourceId == null) {
            throw new IllegalArgumentException("Invalid audio identity");
        }

        if (channels < 1 || sampleRate < 1) {
            throw new IllegalArgumentException("Invalid audio format");
        }

        if (pcm16 == null) {
            throw new IllegalArgumentException("PCM data is null");
        }

        if (sequence < 0L) {
            throw new IllegalArgumentException("Invalid frame sequence");
        }

        if (sampleCount <= 0 || sourceSampleFrameIndex < 0L) {
            throw new IllegalArgumentException("Invalid sample position");
        }

        if ((long) sampleCount * channels != pcm16.length) {
            throw new IllegalArgumentException(
                    "PCM length does not match sampleCount and channels");
        }

        this.sessionId = sessionId;
        this.generation = generation;
        this.sourceId = sourceId;
        this.sequence = sequence;
        this.timestampUs = timestampUs;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.encoding = encoding;
        this.pcm16 = pcm16;
        this.sampleCount = sampleCount;
        this.sourceSampleFrameIndex = sourceSampleFrameIndex;
        this.discontinuity = discontinuity;
    }
}
