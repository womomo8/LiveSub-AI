package com.womomo8.livesub.audio;

import java.math.BigInteger;

/**
 * 将原始音频采样位置映射为 elapsedRealtime 时间。
 *
 * 只允许使用同一会话、同一来源、同一连续时间段的锚点。
 */
public final class AudioTimelineMapper {

    private static final BigInteger MILLION =
            BigInteger.valueOf(1_000_000L);

    private AudioTimelineMapper() {
    }

    /**
     * 时间映射结果。
     */
    public static final class MappedTime {

        public final long sampleFrameIndex;
        public final long elapsedRealtimeUs;

        public final AudioTimelineAnchor.AnchorQuality
                anchorQuality;

        private MappedTime(
                long sampleFrameIndex,
                long elapsedRealtimeUs,
                AudioTimelineAnchor.AnchorQuality anchorQuality) {

            this.sampleFrameIndex = sampleFrameIndex;
            this.elapsedRealtimeUs = elapsedRealtimeUs;
            this.anchorQuality = anchorQuality;
        }

        public boolean isUsable() {
            return elapsedRealtimeUs >= 0L
                    && anchorQuality
                    != AudioTimelineAnchor.AnchorQuality.UNAVAILABLE;
        }
    }

    /**
     * 将指定采样位置映射到 elapsedRealtime。
     *
     * 公式：
     *
     * T(P) = T0 + (P - P0) * 1000000 / F
     *
     * 其中：
     * P  = 待映射采样位置
     * P0 = 锚点采样位置
     * T0 = 锚点单调时钟时间
     * F  = 原始采样率
     */
    public static MappedTime mapSamplePosition(
            AudioTimelineAnchor anchor,
            String sessionId,
            long generation,
            String sourceId,
            String timelineSegmentId,
            long sampleFrameIndex) {

        if (anchor == null) {
            throw new IllegalArgumentException("anchor");
        }

        if (!anchor.isUsable()) {
            throw new IllegalArgumentException(
                    "Anchor is unavailable");
        }

        if (sessionId == null
                || sourceId == null
                || timelineSegmentId == null) {

            throw new IllegalArgumentException(
                    "Invalid timeline identity");
        }

        if (!anchor.sessionId.equals(sessionId)
                || anchor.generation != generation
                || !anchor.sourceId.equals(sourceId)
                || !anchor.timelineSegmentId.equals(
                        timelineSegmentId)) {

            throw new IllegalArgumentException(
                    "Timeline identity mismatch");
        }

        if (sampleFrameIndex < 0L) {
            throw new IllegalArgumentException(
                    "Invalid sample position");
        }

        BigInteger sampleDelta =
                BigInteger.valueOf(sampleFrameIndex)
                        .subtract(
                                BigInteger.valueOf(
                                        anchor.sampleFrameIndex));

        BigInteger timeDelta =
                sampleDelta.multiply(MILLION)
                        .divide(
                                BigInteger.valueOf(
                                        anchor.sampleRate));

        BigInteger mappedTime =
                BigInteger.valueOf(
                        anchor.elapsedRealtimeUs)
                        .add(timeDelta);

        if (mappedTime.signum() < 0
                || mappedTime.compareTo(
                        BigInteger.valueOf(Long.MAX_VALUE)) > 0) {

            throw new IllegalArgumentException(
                    "Mapped time overflow");
        }

        return new MappedTime(
                sampleFrameIndex,
                mappedTime.longValue(),
                anchor.anchorQuality
        );
    }
}
