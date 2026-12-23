
package com.womomo8.livesub.speech;

/**
 * Immutable recognition result emitted by a SpeechEngine.
 *
 * A SpeechResult represents one revision of one recognition segment.
 * Timeline information is kept separate from recognition identity.
 */
public final class SpeechResult {

    public enum Stability {
        PARTIAL,
        STABLE,
        FINAL
    }

    public static final long UNKNOWN_TIME_US = -1L;

    public final String sessionId;
    public final long generation;

    /**
     * Continuous audio timeline segment identity.
     * Null means that the upstream timeline identity is unavailable.
     */
    public final String timelineSegmentId;

    /**
     * Continuous ASR recognition segment identity.
     */
    public final String segmentId;

    /**
     * Text revision within this segment, starting at 1.
     */
    public final long revision;

    public final String text;
    public final Stability stability;
    public final boolean isFinal;

    /**
     * Audio capture-arrival timestamp.
     * This is not media playback time.
     */
    public final long captureArrivalTimeUs;

    /**
     * Compatibility alias for the previous timestampUs field.
     *
     * @deprecated Use captureArrivalTimeUs.
     */
    @Deprecated
    public final long timestampUs;

    public SpeechResult(
            String sessionId,
            long generation,
            String timelineSegmentId,
            String segmentId,
            long revision,
            String text,
            Stability stability,
            boolean isFinal,
            long captureArrivalTimeUs) {

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException("sessionId");
        }

        if (generation < 0L) {
            throw new IllegalArgumentException("generation");
        }

        if (timelineSegmentId != null
                && timelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "timelineSegmentId must be null or non-empty");
        }

        if (segmentId == null || segmentId.length() == 0) {
            throw new IllegalArgumentException("segmentId");
        }

        if (revision < 1L) {
            throw new IllegalArgumentException("revision");
        }

        if (text == null || text.trim().length() == 0) {
            throw new IllegalArgumentException("text");
        }

        if (stability == null) {
            throw new IllegalArgumentException("stability");
        }

        if (captureArrivalTimeUs < UNKNOWN_TIME_US) {
            throw new IllegalArgumentException(
                    "captureArrivalTimeUs");
        }

        boolean expectedFinal = stability == Stability.FINAL;

        if (isFinal != expectedFinal) {
            throw new IllegalArgumentException(
                    "isFinal does not match stability");
        }

        this.sessionId = sessionId;
        this.generation = generation;
        this.timelineSegmentId = timelineSegmentId;
        this.segmentId = segmentId;
        this.revision = revision;
        this.text = text;
        this.stability = stability;
        this.isFinal = isFinal;
        this.captureArrivalTimeUs = captureArrivalTimeUs;

        // Preserve the old field name during migration.
        this.timestampUs = captureArrivalTimeUs;
    }
}
