package com.womomo8.livesub.speech;

/**
 * Immutable result emitted by the speech recognition engine.
 */
public final class SpeechResult {

    public final String sessionId;
    public final long generation;
    public final long timestampUs;
    public final String text;
    public final boolean isFinal;

    public SpeechResult(
            String sessionId,
            long generation,
            long timestampUs,
            String text,
            boolean isFinal) {

        if (sessionId == null || text == null) {
            throw new IllegalArgumentException("Invalid speech result");
        }

        this.sessionId = sessionId;
        this.generation = generation;
        this.timestampUs = timestampUs;
        this.text = text;
        this.isFinal = isFinal;
    }
}
