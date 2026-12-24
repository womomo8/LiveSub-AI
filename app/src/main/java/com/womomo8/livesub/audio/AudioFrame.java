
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
 *
 * timelineSegmentId identifies the continuous audio timeline
 * to which this frame belongs.
 */
public final class AudioFrame {

    public static final String DISCONTINUITY_REASON_NONE = "";

    public static final String DISCONTINUITY_REASON_QUEUE_OVERFLOW =
            "QUEUE_OVERFLOW_DROP_OLDEST";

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

    /** Continuous audio timeline identity. */
    public final String timelineSegmentId;

    /** True when this frame starts after a known audio gap. */
    public final boolean discontinuity;

    /** Reason for the discontinuity; empty when there is no discontinuity. */
    public final String discontinuityReason;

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
            String timelineSegmentId,
            boolean discontinuity,
            String discontinuityReason) {

        if (sessionId == null || sessionId.isEmpty()
                || sourceId == null || sourceId.isEmpty()
                || timelineSegmentId == null
                || timelineSegmentId.isEmpty()) {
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

        String normalizedReason = discontinuityReason == null
                ? DISCONTINUITY_REASON_NONE
                : discontinuityReason;

        if (!discontinuity
                && !DISCONTINUITY_REASON_NONE.equals(normalizedReason)) {
            throw new IllegalArgumentException(
                    "Discontinuity reason requires discontinuity=true");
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
        this.timelineSegmentId = timelineSegmentId;
        this.discontinuity = discontinuity;
        this.discontinuityReason = normalizedReason;
    }

    /**
     * Creates a new frame with updated timeline identity and
     * discontinuity metadata.
     *
     * The original AudioFrame is not modified.
     * PCM data is shared with the original frame.
     */
    public AudioFrame copyWithTimelineSegment(
            String newTimelineSegmentId,
            boolean newDiscontinuity,
            String newDiscontinuityReason) {

        return new AudioFrame(
                sessionId,
                generation,
                sourceId,
                sequence,
                timestampUs,
                sampleRate,
                channels,
                encoding,
                pcm16,
                sampleCount,
                sourceSampleFrameIndex,
                newTimelineSegmentId,
                newDiscontinuity,
                newDiscontinuityReason);
    }
}
