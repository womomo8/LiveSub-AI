
package com.womomo8.livesub.audio;

/**
 * 原始音频采样位置与 Android elapsedRealtime 之间的时间锚点。
 *
 * 当前实现使用音频读取完成时间估算块首时间。
 * 不将读取完成时间冒充硬件采样时间。
 */
public final class AudioTimelineAnchor {

    public static final long UNKNOWN_TIME_US = -1L;

    /**
     * 时间锚点质量。
     */
    public enum AnchorQuality {

        /**
         * 根据读取完成时间和音频块长度估算。
         */
        MONOTONIC_ESTIMATED,

        /**
         * 使用经过验证的硬件音频时间戳。
         * 当前采集实现尚未启用。
         */
        HARDWARE_VERIFIED,

        /**
         * 无法建立有效时间锚点。
         */
        UNAVAILABLE
    }

    public final String sessionId;
    public final long generation;
    public final String sourceId;
    public final String timelineSegmentId;

    public final int sampleRate;
    public final long sampleFrameIndex;

    /**
     * 锚点对应的 elapsedRealtime 微秒。
     *
     * 当前为估算的音频块首采样时间。
     */
    public final long elapsedRealtimeUs;

    public final AnchorQuality anchorQuality;

    /**
     * 时间不确定度。
     *
     * UNKNOWN_TIME_US 表示尚未测量，
     * 不代表实际误差为零。
     */
    public final long uncertaintyUs;

    private AudioTimelineAnchor(
            String sessionId,
            long generation,
            String sourceId,
            String timelineSegmentId,
            int sampleRate,
            long sampleFrameIndex,
            long elapsedRealtimeUs,
            AnchorQuality anchorQuality,
            long uncertaintyUs) {

        this.sessionId = sessionId;
        this.generation = generation;
        this.sourceId = sourceId;
        this.timelineSegmentId = timelineSegmentId;

        this.sampleRate = sampleRate;
        this.sampleFrameIndex = sampleFrameIndex;

        this.elapsedRealtimeUs = elapsedRealtimeUs;
        this.anchorQuality = anchorQuality;
        this.uncertaintyUs = uncertaintyUs;
    }

    /**
     * 根据音频读取完成时间建立估算锚点。
     *
     * estimatedStart =
     * readCompletedTime - sampleCount / sampleRate
     *
     * 此方法不生成硬件精确时间锚点。
     *
     * 传入的时间段 ID 必须与原始 AudioFrame 完全一致。
     */
    public static AudioTimelineAnchor fromReadCompletion(
            AudioFrame frame,
            String timelineSegmentId) {

        if (frame == null) {
            throw new IllegalArgumentException("frame");
        }

        if (timelineSegmentId == null
                || timelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "timelineSegmentId");
        }

        if (frame.timelineSegmentId == null
                || !frame.timelineSegmentId.equals(
                        timelineSegmentId)) {
            throw new IllegalArgumentException(
                    "AudioFrame timelineSegmentId mismatch");
        }

        if (frame.sessionId == null
                || frame.sessionId.length() == 0
                || frame.sourceId == null
                || frame.sourceId.length() == 0
                || frame.generation < 0L) {
            throw new IllegalArgumentException(
                    "Invalid audio identity");
        }

        if (frame.sampleRate <= 0
                || frame.sampleCount <= 0
                || frame.sourceSampleFrameIndex < 0L
                || frame.timestampUs < 0L) {

            throw new IllegalArgumentException(
                    "Invalid audio timeline information");
        }

        if (frame.sourceSampleFrameIndex
                > Long.MAX_VALUE - frame.sampleCount) {
            throw new IllegalArgumentException(
                    "Source sample position overflow");
        }

        long durationUs =
                ((long) frame.sampleCount * 1_000_000L)
                        / frame.sampleRate;

        if (frame.timestampUs < durationUs) {
            throw new IllegalArgumentException(
                    "Invalid estimated start time");
        }

        long estimatedStartUs =
                frame.timestampUs - durationUs;

        return new AudioTimelineAnchor(
                frame.sessionId,
                frame.generation,
                frame.sourceId,
                timelineSegmentId,
                frame.sampleRate,
                frame.sourceSampleFrameIndex,
                estimatedStartUs,
                AnchorQuality.MONOTONIC_ESTIMATED,
                UNKNOWN_TIME_US
        );
    }

    /**
     * 判断锚点是否具有完整且可用的身份、
     * 采样位置和时间信息。
     */
    public boolean isUsable() {
        return sessionId != null
                && sessionId.length() > 0
                && generation >= 0L
                && sourceId != null
                && sourceId.length() > 0
                && timelineSegmentId != null
                && timelineSegmentId.length() > 0
                && sampleRate > 0
                && sampleFrameIndex >= 0L
                && elapsedRealtimeUs >= 0L
                && anchorQuality != null
                && anchorQuality != AnchorQuality.UNAVAILABLE
                && uncertaintyUs >= UNKNOWN_TIME_US;
    }

    /**
     * 判断是否为经过验证的硬件时间锚点。
     */
    public boolean isHardwareVerified() {
        return anchorQuality
                == AnchorQuality.HARDWARE_VERIFIED;
    }
}
