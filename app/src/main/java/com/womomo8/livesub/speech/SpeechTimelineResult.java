
package com.womomo8.livesub.speech;

import java.util.Arrays;

/**
 * 时间轴处理层生成的识别结果。
 *
 * 保留原始 SpeechResult 数据，并独立保存时间轴增强信息。
 *
 * 注意：
 * 1. 不修改原始 token 时间戳。
 * 2. 不把采集到达时间冒充字幕绝对时间。
 * 3. 时间信息不可用时，仍然保留英文识别结果。
 */
public final class SpeechTimelineResult {

    public static final long UNKNOWN_TIME_US = -1L;

    public static final float UNKNOWN_TIME_SECONDS =
            SpeechResult.UNKNOWN_TIME_SECONDS;

    /**
     * 整体字幕时间范围的质量。
     */
    public enum TimeQuality {
        HARDWARE_ANCHORED,
        MONOTONIC_ESTIMATED,
        SAMPLE_RELATIVE,
        TOKEN_UNVERIFIED,
        DISCONTINUOUS,
        INVALID
    }

    /**
     * 原始 token 时间戳与音频时间轴之间的锚点验证状态。
     */
    public enum TokenTimestampAnchorStatus {
        VERIFIED,
        UNVERIFIED,
        UNAVAILABLE
    }

    // 原始识别身份
    public final String sessionId;
    public final long generation;
    public final String timelineSegmentId;
    public final String segmentId;
    public final long revision;

    // 音频来源
    public final String sourceId;

    // 原始识别文本及状态
    public final String text;
    public final SpeechResult.Stability stability;
    public final boolean isFinal;

    // 原始采集到达时间，仅用于追溯和诊断
    public final long captureArrivalTimeUs;

    // 原始 ASR 识别片段在 ASR 音频流中的累计起点，单位秒
    // 原样保留 SpeechResult 的值；未知时保持 UNKNOWN_TIME_SECONDS
    public final float asrSegmentStartTimeSeconds;

    // 时间轴处理层生成的字幕时间范围
    public final long startTimeUs;
    public final long endTimeUs;
    public final TimeQuality timeQuality;

    // 原始 token 数据
    private final String[] tokens;
    private final float[] tokenTimestampsSeconds;

    public final SpeechResult.TokenTimestampOrigin
            tokenTimestampOrigin;

    public final SpeechResult.TokenTimestampValidity
            tokenTimestampValidity;

    // 时间轴增强阶段的独立验证状态
    public final TokenTimestampAnchorStatus
            tokenTimestampAnchorStatus;

    public SpeechTimelineResult(
            SpeechResult sourceResult,
            String sourceId,
            long startTimeUs,
            long endTimeUs,
            TimeQuality timeQuality,
            TokenTimestampAnchorStatus anchorStatus) {

        if (sourceResult == null) {
            throw new IllegalArgumentException("sourceResult");
        }

        if (sourceId != null && sourceId.length() == 0) {
            throw new IllegalArgumentException("sourceId");
        }

        if (startTimeUs < UNKNOWN_TIME_US
                || endTimeUs < UNKNOWN_TIME_US) {
            throw new IllegalArgumentException(
                    "Invalid timeline position");
        }

        if (startTimeUs != UNKNOWN_TIME_US
                && endTimeUs != UNKNOWN_TIME_US
                && endTimeUs < startTimeUs) {
            throw new IllegalArgumentException(
                    "endTimeUs before startTimeUs");
        }

        if (timeQuality == null) {
            throw new IllegalArgumentException("timeQuality");
        }

        if (anchorStatus == null) {
            throw new IllegalArgumentException("anchorStatus");
        }

        if (anchorStatus == TokenTimestampAnchorStatus.VERIFIED
                && !sourceResult.hasValidTokenTimestamps()) {
            throw new IllegalArgumentException(
                    "Verified anchor requires valid token timestamps");
        }

        // 完整保留原始识别身份
        this.sessionId = sourceResult.sessionId;
        this.generation = sourceResult.generation;
        this.timelineSegmentId =
                sourceResult.timelineSegmentId;
        this.segmentId = sourceResult.segmentId;
        this.revision = sourceResult.revision;

        this.sourceId = sourceId;

        // 完整保留原始识别内容
        this.text = sourceResult.text;
        this.stability = sourceResult.stability;
        this.isFinal = sourceResult.isFinal;

        this.captureArrivalTimeUs =
                sourceResult.captureArrivalTimeUs;

        // 原样保留 ASR 片段起点，不在时间轴层重新推算
        this.asrSegmentStartTimeSeconds =
                sourceResult.asrSegmentStartTimeSeconds;

        // 保存独立的时间轴增强结果
        this.startTimeUs = startTimeUs;
        this.endTimeUs = endTimeUs;
        this.timeQuality = timeQuality;

        // 原始 token 数据只复制，不进行转换
        this.tokens = sourceResult.getTokens();

        this.tokenTimestampsSeconds =
                sourceResult.getTokenTimestampsSeconds();

        this.tokenTimestampOrigin =
                sourceResult.tokenTimestampOrigin;

        this.tokenTimestampValidity =
                sourceResult.tokenTimestampValidity;

        this.tokenTimestampAnchorStatus =
                anchorStatus;
    }

    /**
     * 获取原始 token 数组副本。
     */
    public String[] getTokens() {
        return Arrays.copyOf(tokens, tokens.length);
    }

    /**
     * 获取原始 ASR 秒级 token 时间戳副本。
     *
     * 不代表媒体时间或绝对字幕时间。
     */
    public float[] getTokenTimestampsSeconds() {
        return Arrays.copyOf(
                tokenTimestampsSeconds,
                tokenTimestampsSeconds.length
        );
    }

    /**
     * 判断是否具有有效字幕时间范围。
     */
    public boolean hasValidTimeline() {
        return startTimeUs != UNKNOWN_TIME_US
                && endTimeUs != UNKNOWN_TIME_US
                && endTimeUs >= startTimeUs
                && timeQuality != TimeQuality.INVALID;
    }

    /**
     * 判断 token 时间戳锚点是否已经验证。
     */
    public boolean hasVerifiedTokenTimestampAnchor() {
        return tokenTimestampAnchorStatus
                == TokenTimestampAnchorStatus.VERIFIED;
    }
}
