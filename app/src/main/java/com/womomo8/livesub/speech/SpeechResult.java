package com.womomo8.livesub.speech;

import java.util.Arrays;

/**
 * Immutable recognition result emitted by a SpeechEngine.
 *
 * A SpeechResult represents one revision of one recognition segment.
 * Raw token information is preserved when the engine provides it.
 *
 * Token timestamps are raw ASR timestamps.
 * They must not be treated as absolute media time.
 *
 * asrSegmentStartTimeSeconds is the original ASR segment start time.
 * It must not be treated as elapsedRealtime or absolute media time.
 */
public final class SpeechResult {

    public enum Stability {
        PARTIAL,
        STABLE,
        FINAL
    }

    /**
     * 原始 token 时间戳的来源。
     */
    public enum TokenTimestampOrigin {
        UNKNOWN,
        UNAVAILABLE,
        SHERPA_SEGMENT_RELATIVE
    }

    /**
     * 原始 token 时间戳的有效状态。
     */
    public enum TokenTimestampValidity {
        UNAVAILABLE,
        VALID,
        MISSING,
        COUNT_MISMATCH,
        INVALID
    }

    public static final long UNKNOWN_TIME_US = -1L;

    /**
     * 未知 ASR 识别片段起点，单位为秒。
     */
    public static final float UNKNOWN_TIME_SECONDS = -1.0f;

    public final String sessionId;
    public final long generation;

    /**
     * Continuous audio timeline segment identity.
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

    /**
     * ASR segment start time in the ASR stream, in seconds.
     *
     * UNKNOWN_TIME_SECONDS means unavailable.
     * This is not elapsedRealtime or absolute media time.
     */
    public final float asrSegmentStartTimeSeconds;

    private final String[] tokens;
    private final float[] tokenTimestampsSeconds;

    public final TokenTimestampOrigin tokenTimestampOrigin;
    public final TokenTimestampValidity tokenTimestampValidity;

    /**
     * 兼容旧构造方式。
     *
     * 旧调用没有提供 token 信息和 ASR 片段起点。
     */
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

        this(
                sessionId,
                generation,
                timelineSegmentId,
                segmentId,
                revision,
                text,
                stability,
                isFinal,
                captureArrivalTimeUs,
                UNKNOWN_TIME_SECONDS,
                null,
                null,
                TokenTimestampOrigin.UNAVAILABLE
        );
    }

    /**
     * 兼容旧的完整 token 构造方式。
     *
     * 旧调用没有提供 ASR 片段起点，因此使用未知值。
     */
    public SpeechResult(
            String sessionId,
            long generation,
            String timelineSegmentId,
            String segmentId,
            long revision,
            String text,
            Stability stability,
            boolean isFinal,
            long captureArrivalTimeUs,
            String[] tokens,
            float[] tokenTimestampsSeconds,
            TokenTimestampOrigin tokenTimestampOrigin) {

        this(
                sessionId,
                generation,
                timelineSegmentId,
                segmentId,
                revision,
                text,
                stability,
                isFinal,
                captureArrivalTimeUs,
                UNKNOWN_TIME_SECONDS,
                tokens,
                tokenTimestampsSeconds,
                tokenTimestampOrigin
        );
    }

    /**
     * 创建包含 ASR 片段起点和原始 token 信息的识别结果。
     *
     * asrSegmentStartTimeSeconds 是 ASR 原始片段起点，单位为秒。
     * tokenTimestampsSeconds 是 ASR 原始 token 时间戳。
     *
     * 两者均不代表媒体绝对时间或 elapsedRealtime。
     */
    public SpeechResult(
            String sessionId,
            long generation,
            String timelineSegmentId,
            String segmentId,
            long revision,
            String text,
            Stability stability,
            boolean isFinal,
            long captureArrivalTimeUs,
            float asrSegmentStartTimeSeconds,
            String[] tokens,
            float[] tokenTimestampsSeconds,
            TokenTimestampOrigin tokenTimestampOrigin) {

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

        if (Float.isNaN(asrSegmentStartTimeSeconds)
                || Float.isInfinite(asrSegmentStartTimeSeconds)
                || (asrSegmentStartTimeSeconds
                        != UNKNOWN_TIME_SECONDS
                && asrSegmentStartTimeSeconds < 0.0f)) {
            throw new IllegalArgumentException(
                    "asrSegmentStartTimeSeconds");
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
        this.timestampUs = captureArrivalTimeUs;

        this.asrSegmentStartTimeSeconds =
                asrSegmentStartTimeSeconds;

        this.tokens = tokens == null
                ? new String[0]
                : Arrays.copyOf(tokens, tokens.length);

        this.tokenTimestampsSeconds =
                tokenTimestampsSeconds == null
                        ? new float[0]
                        : Arrays.copyOf(
                                tokenTimestampsSeconds,
                                tokenTimestampsSeconds.length
                        );

        this.tokenTimestampOrigin =
                tokenTimestampOrigin == null
                        ? TokenTimestampOrigin.UNKNOWN
                        : tokenTimestampOrigin;

        this.tokenTimestampValidity =
                validateTokenTimestamps(
                        this.tokens,
                        this.tokenTimestampsSeconds
                );
    }

    /**
     * 获取 token 副本，避免外部修改内部数据。
     */
    public String[] getTokens() {
        return Arrays.copyOf(tokens, tokens.length);
    }

    /**
     * 获取以秒为单位的原始 ASR token 时间戳副本。
     */
    public float[] getTokenTimestampsSeconds() {
        return Arrays.copyOf(
                tokenTimestampsSeconds,
                tokenTimestampsSeconds.length
        );
    }

    /**
     * 当前结果是否具有有效的 token 时间戳。
     */
    public boolean hasValidTokenTimestamps() {
        return tokenTimestampValidity
                == TokenTimestampValidity.VALID;
    }

    /**
     * 当前 ASR 片段起点是否可用。
     */
    public boolean hasValidAsrSegmentStartTime() {
        return asrSegmentStartTimeSeconds
                != UNKNOWN_TIME_SECONDS;
    }

    private static TokenTimestampValidity validateTokenTimestamps(
            String[] tokens,
            float[] timestamps) {

        if (tokens.length == 0 && timestamps.length == 0) {
            return TokenTimestampValidity.UNAVAILABLE;
        }

        if (tokens.length == 0) {
            return TokenTimestampValidity.COUNT_MISMATCH;
        }

        if (timestamps.length == 0) {
            return TokenTimestampValidity.MISSING;
        }

        if (tokens.length != timestamps.length) {
            return TokenTimestampValidity.COUNT_MISMATCH;
        }

        float previous = -1.0f;

        for (float timestamp : timestamps) {

            if (Float.isNaN(timestamp)
                    || Float.isInfinite(timestamp)
                    || timestamp < 0.0f) {

                return TokenTimestampValidity.INVALID;
            }

            if (timestamp < previous) {
                return TokenTimestampValidity.INVALID;
            }

            previous = timestamp;
        }

        return TokenTimestampValidity.VALID;
    }
}
