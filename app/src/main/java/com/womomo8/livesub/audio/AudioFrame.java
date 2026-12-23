package com.womomo8.livesub.audio;

/** PCM16 audio block. timestampUs is elapsedRealtime-based capture-arrival time, not media PTS. */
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

    public AudioFrame(String sessionId, long generation, String sourceId,
                      long sequence, long timestampUs, int sampleRate,
                      int channels, int encoding, short[] pcm16) {
        this.sessionId = sessionId;
        this.generation = generation;
        this.sourceId = sourceId;
        this.sequence = sequence;
        this.timestampUs = timestampUs;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.encoding = encoding;
        this.pcm16 = pcm16;
    }
}
