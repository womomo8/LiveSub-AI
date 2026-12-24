
package com.womomo8.livesub.speech;

import com.womomo8.livesub.audio.AudioTimelineAnchor;
import com.womomo8.livesub.audio.AudioTimelineMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ASR 结果时间轴处理器。
 *
 * 职责：
 * 1. 登记预处理音频与原始采样位置之间的映射。
 * 2. 保存每个连续时间段的起始时间锚点。
 * 3. 检查连续音频块的采样映射是否连续。
 * 4. 将 Sherpa ASR 流内 token 时间转换为原始采样位置。
 * 5. 将原始采样位置转换为 elapsedRealtime。
 *
 * 不负责：
 * 1. ASR 识别。
 * 2. 修改原始 SpeechResult。
 * 3. 生成虚假的字幕结束时间。
 * 4. 决定字幕显示时机。
 *
 * 注意：
 * 当前 token 时间映射尚未完成端到端验证。
 * 因此绝不返回 VERIFIED 状态。
 */
public final class SpeechTimelineProcessor {

    private static final int ASR_SAMPLE_RATE = 16000;

    private static final int SOURCE_SAMPLES_PER_ASR_SAMPLE = 3;

    /**
     * 最多保留最近 128 个时间段的映射元数据。
     *
     * 不保存音频 PCM。
     */
    private static final int MAX_SEGMENT_MAPPINGS = 128;

    private final Map<SegmentKey, SegmentMapping> mappings =
            new LinkedHashMap<SegmentKey, SegmentMapping>(
                    16,
                    0.75f,
                    true) {

                @Override
                protected boolean removeEldestEntry(
                        Map.Entry<SegmentKey, SegmentMapping> eldest) {

                    return size() > MAX_SEGMENT_MAPPINGS;
                }
            };

    /**
     * 登记一批已经完成预处理的音频。
     *
     * 必须在提交给 ASR 引擎之前调用，
     * 避免 ASR 工作线程先于映射登记发出识别结果。
     */
    public synchronized void registerAudio(
            Pcm16AudioPreprocessor.ProcessedAudio audio,
            AudioTimelineAnchor anchor) {

        if (audio == null) {
            throw new IllegalArgumentException("audio");
        }

        if (audio.sessionId == null
                || audio.sessionId.length() == 0
                || audio.timelineSegmentId == null
                || audio.timelineSegmentId.length() == 0) {
            return;
        }

        SegmentKey key = new SegmentKey(
                audio.sessionId,
                audio.generation,
                audio.timelineSegmentId
        );

        SegmentMapping mapping = mappings.get(key);

        boolean validBlock =
                isValidAudioBlock(audio, anchor);

        if (mapping == null) {

            /*
             * 一个连续时间段必须从输出采样位置 0 开始。
             *
             * 第一批有效输出可能经过 FIR 预热，
             * 因此 outputStartSample 必须为 0，
             * 但 firstOutputSourceSampleIndex
             * 不一定等于当前输入块的起点。
             */
            if (!validBlock
                    || audio.outputStartSample != 0L) {

                mappings.put(
                        key,
                        SegmentMapping.invalid(audio.sourceId)
                );

                return;
            }

            try {
                mappings.put(
                        key,
                        SegmentMapping.create(audio, anchor)
                );

            } catch (ArithmeticException error) {

                mappings.put(
                        key,
                        SegmentMapping.invalid(audio.sourceId)
                );
            }

            return;
        }

        if (!mapping.valid) {
            return;
        }

        if (!validBlock) {
            mapping.invalidate();
            return;
        }

        /*
         * 同一个时间段内：
         * 1. 来源必须保持一致。
         * 2. 输入、输出采样率必须保持一致。
         * 3. 降采样相位必须保持一致。
         * 4. 输出采样位置必须连续。
         * 5. 原始采样位置必须连续。
         * 6. 不能在同一时间段内部再次出现断点。
         */
        if (!same(mapping.sourceId, audio.sourceId)
                || mapping.outputSampleRate
                        != audio.outputSampleRate
                || mapping.inputSampleRate
                        != audio.inputSampleRate
                || mapping.decimationPhase
                        != audio.decimationPhase
                || audio.discontinuity
                || audio.outputStartSample
                        != mapping.nextOutputSampleIndex
                || audio.firstOutputSourceSampleIndex
                        != mapping.nextSourceSampleIndex) {

            mapping.invalidate();
            return;
        }

        try {

            mapping.nextOutputSampleIndex =
                    audio.outputEndSample;

            mapping.nextSourceSampleIndex =
                    Math.addExact(
                            audio.lastOutputSourceSampleIndex,
                            SOURCE_SAMPLES_PER_ASR_SAMPLE
                    );

        } catch (ArithmeticException error) {

            mapping.invalidate();
        }
    }

    /**
     * 将原始 ASR 结果转换为时间轴增强结果。
     *
     * 时间轴处理失败时仍然返回增强对象，
     * 保留有效英文文本和原始识别数据。
     */
    public synchronized SpeechTimelineResult processResult(
            SpeechResult sourceResult) {

        if (sourceResult == null) {
            throw new IllegalArgumentException("sourceResult");
        }

        SegmentMapping mapping = null;

        if (sourceResult.timelineSegmentId != null) {

            SegmentKey key = new SegmentKey(
                    sourceResult.sessionId,
                    sourceResult.generation,
                    sourceResult.timelineSegmentId
            );

            mapping = mappings.get(key);
        }

        if (mapping == null || !mapping.valid) {

            return unavailableResult(
                    sourceResult,
                    mapping == null ? null : mapping.sourceId
            );
        }

        if (!sourceResult.hasValidAsrSegmentStartTime()
                || !sourceResult.hasValidTokenTimestamps()
                || sourceResult.tokenTimestampOrigin
                        != SpeechResult.TokenTimestampOrigin
                                .SHERPA_SEGMENT_RELATIVE) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }

        float[] timestamps =
                sourceResult.getTokenTimestampsSeconds();

        if (timestamps.length == 0) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }

        /*
         * Sherpa v1.12.40：
         *
         * ASR 片段起点是当前 ASR 流内的累计起点。
         * token 时间戳是当前识别片段内部的相对时间。
         *
         * 两者相加后，得到 ASR 流内相对时间。
         *
         * 此处仍然不能直接将其当作绝对时间。
         */
        double tokenTimeSeconds =
                (double) sourceResult.asrSegmentStartTimeSeconds
                        + (double) timestamps[0];

        if (Double.isNaN(tokenTimeSeconds)
                || Double.isInfinite(tokenTimeSeconds)
                || tokenTimeSeconds < 0.0d) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }

        /*
         * Sherpa 输入采样率为 16000Hz。
         *
         * 将 ASR 流内时间换算为 ASR 输出采样位置。
         */
        double samplePosition =
                tokenTimeSeconds * ASR_SAMPLE_RATE;

        if (Double.isNaN(samplePosition)
                || Double.isInfinite(samplePosition)
                || samplePosition < 0.0d
                || samplePosition > Long.MAX_VALUE) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }

        long outputSampleIndex =
                Math.round(samplePosition);

        /*
         * 必须位于当前连续时间段已经登记的输出采样区间。
         */
        if (outputSampleIndex
                        < mapping.firstOutputSampleIndex
                || outputSampleIndex
                        >= mapping.nextOutputSampleIndex) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }

        try {

            /*
             * 16kHz 输出采样位置
             * -> 48kHz 原始音频采样位置。
             *
             * FIR group delay 和 warmup 已经反映在
             * firstOutputSourceSampleIndex 中。
             *
             * 这里不得再次减去 group delay。
             */
            long outputDelta =
                    outputSampleIndex
                            - mapping.firstOutputSampleIndex;

            long sourceDelta =
                    Math.multiplyExact(
                            outputDelta,
                            SOURCE_SAMPLES_PER_ASR_SAMPLE
                    );

            long sourceSampleIndex =
                    Math.addExact(
                            mapping.firstOutputSourceSampleIndex,
                            sourceDelta
                    );

            AudioTimelineMapper.MappedTime mapped =
                    AudioTimelineMapper.mapSamplePosition(
                            mapping.anchor,
                            sourceResult.sessionId,
                            sourceResult.generation,
                            mapping.sourceId,
                            sourceResult.timelineSegmentId,
                            sourceSampleIndex
                    );

            if (mapped == null || !mapped.isUsable()) {

                return unavailableResult(
                        sourceResult,
                        mapping.sourceId
                );
            }

            /*
             * 当前 Sherpa token timestamps 只提供 token 时间点，
             * 没有经过验证的字幕结束时间来源。
             *
             * 因此只填写起点，结束时间继续保持未知。
             *
             * TOKEN_UNVERIFIED 和 UNVERIFIED 必须保留，
             * 直到完成端到端时间映射测试。
             */
            return new SpeechTimelineResult(
                    sourceResult,
                    mapping.sourceId,
                    mapped.elapsedRealtimeUs,
                    SpeechTimelineResult.UNKNOWN_TIME_US,
                    SpeechTimelineResult.TimeQuality.TOKEN_UNVERIFIED,
                    SpeechTimelineResult.TokenTimestampAnchorStatus.UNVERIFIED
            );

        } catch (ArithmeticException
                | IllegalArgumentException error) {

            return unavailableResult(
                    sourceResult,
                    mapping.sourceId
            );
        }
    }

    /**
     * 验证单批音频及其时间锚点。
     */
    private boolean isValidAudioBlock(
            Pcm16AudioPreprocessor.ProcessedAudio audio,
            AudioTimelineAnchor anchor) {

        if (audio == null
                || anchor == null
                || audio.samples == null
                || audio.samples.length == 0) {

            return false;
        }

        if (!anchor.isUsable()) {
            return false;
        }

        if (audio.sessionId == null
                || audio.sessionId.length() == 0
                || audio.sourceId == null
                || audio.sourceId.length() == 0
                || audio.timelineSegmentId == null
                || audio.timelineSegmentId.length() == 0
                || audio.generation < 0L) {

            return false;
        }

        if (!same(anchor.sessionId, audio.sessionId)
                || anchor.generation != audio.generation
                || !same(anchor.sourceId, audio.sourceId)
                || !same(
                        anchor.timelineSegmentId,
                        audio.timelineSegmentId)) {

            return false;
        }

        /*
         * 时间锚点必须对应当前原始输入块的首采样位置。
         */
        if (anchor.sampleRate != audio.inputSampleRate
                || anchor.sampleFrameIndex != audio.inputStartSample) {

            return false;
        }

        if (audio.inputSampleRate
                        != Pcm16AudioPreprocessor.INPUT_SAMPLE_RATE
                || audio.outputSampleRate
                        != Pcm16AudioPreprocessor.OUTPUT_SAMPLE_RATE) {

            return false;
        }

        if (audio.inputStartSample < 0L
                || audio.inputEndSample <= audio.inputStartSample) {

            return false;
        }

        if (audio.outputStartSample < 0L
                || audio.outputEndSample <= audio.outputStartSample) {

            return false;
        }

        long outputCount =
                audio.outputEndSample - audio.outputStartSample;

        if (outputCount != audio.samples.length) {
            return false;
        }

        if (audio.firstOutputSourceSampleIndex < 0L
                || audio.lastOutputSourceSampleIndex
                        < audio.firstOutputSourceSampleIndex) {

            return false;
        }

        if (audio.lastOutputSourceSampleIndex
                >= audio.inputEndSample) {

            return false;
        }

        if (audio.decimationPhase < 0
                || audio.decimationPhase >=
                        SOURCE_SAMPLES_PER_ASR_SAMPLE) {

            return false;
        }

        if (audio.filterGroupDelaySamples < 0
                || audio.warmupSamplesSkipped < 0
                || audio.warmupState == null
                || audio.mappingQuality == null) {

            return false;
        }

        if (audio.mappingQuality
                != Pcm16AudioPreprocessor.MappingQuality.SAMPLE_RELATIVE) {

            return false;
        }

        /*
         * 有效输出已经产生时，预热状态必须完成。
         */
        if (audio.warmupState
                != Pcm16AudioPreprocessor.WarmupState.COMPLETED) {

            return false;
        }

        /*
         * 输出样本之间必须严格保持 3:1 原始采样映射。
         */
        try {

            long expectedSourceDelta =
                    Math.multiplyExact(
                            outputCount - 1L,
                            SOURCE_SAMPLES_PER_ASR_SAMPLE
                    );

            long expectedLastSourceIndex =
                    Math.addExact(
                            audio.firstOutputSourceSampleIndex,
                            expectedSourceDelta
                    );

            if (expectedLastSourceIndex
                    != audio.lastOutputSourceSampleIndex) {

                return false;
            }

            /*
             * 后续连续块需要 lastSource + 3，
             * 因此这里提前检查溢出边界。
             */
            Math.addExact(
                    audio.lastOutputSourceSampleIndex,
                    SOURCE_SAMPLES_PER_ASR_SAMPLE
            );

        } catch (ArithmeticException error) {

            return false;
        }

        return true;
    }

    /**
     * 时间轴处理失败时生成未知时间结果。
     *
     * 不丢弃原始英文识别文本。
     */
    private SpeechTimelineResult unavailableResult(
            SpeechResult sourceResult,
            String sourceId) {

        return new SpeechTimelineResult(
                sourceResult,
                sourceId,
                SpeechTimelineResult.UNKNOWN_TIME_US,
                SpeechTimelineResult.UNKNOWN_TIME_US,
                SpeechTimelineResult.TimeQuality.INVALID,
                SpeechTimelineResult.TokenTimestampAnchorStatus.UNAVAILABLE
        );
    }

    private static boolean same(String left, String right) {

        if (left == right) {
            return true;
        }

        return left != null && left.equals(right);
    }

    /**
     * 时间段映射身份。
     *
     * 一个时间段由 sessionId、generation、
     * timelineSegmentId 共同确定。
     */
    private static final class SegmentKey {

        private final String sessionId;
        private final long generation;
        private final String timelineSegmentId;

        private SegmentKey(
                String sessionId,
                long generation,
                String timelineSegmentId) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.timelineSegmentId = timelineSegmentId;
        }

        @Override
        public boolean equals(Object object) {

            if (this == object) {
                return true;
            }

            if (!(object instanceof SegmentKey)) {
                return false;
            }

            SegmentKey other = (SegmentKey) object;

            return generation == other.generation
                    && same(sessionId, other.sessionId)
                    && same(
                            timelineSegmentId,
                            other.timelineSegmentId
                    );
        }

        @Override
        public int hashCode() {

            int result = sessionId.hashCode();

            result = 31 * result
                    + (int) (generation ^ (generation >>> 32));

            result = 31 * result
                    + timelineSegmentId.hashCode();

            return result;
        }
    }

    /**
     * 一个连续时间段的采样映射。
     */
    private static final class SegmentMapping {

        private final String sourceId;

        private final AudioTimelineAnchor anchor;

        private final int inputSampleRate;
        private final int outputSampleRate;
        private final int decimationPhase;

        private final long firstOutputSampleIndex;
        private final long firstOutputSourceSampleIndex;

        private long nextOutputSampleIndex;
        private long nextSourceSampleIndex;

        private boolean valid;

        private SegmentMapping(
                String sourceId,
                AudioTimelineAnchor anchor,
                int inputSampleRate,
                int outputSampleRate,
                int decimationPhase,
                long firstOutputSampleIndex,
                long firstOutputSourceSampleIndex,
                long nextOutputSampleIndex,
                long nextSourceSampleIndex,
                boolean valid) {

            this.sourceId = sourceId;
            this.anchor = anchor;

            this.inputSampleRate = inputSampleRate;
            this.outputSampleRate = outputSampleRate;
            this.decimationPhase = decimationPhase;

            this.firstOutputSampleIndex =
                    firstOutputSampleIndex;

            this.firstOutputSourceSampleIndex =
                    firstOutputSourceSampleIndex;

            this.nextOutputSampleIndex =
                    nextOutputSampleIndex;

            this.nextSourceSampleIndex =
                    nextSourceSampleIndex;

            this.valid = valid;
        }

        private static SegmentMapping create(
                Pcm16AudioPreprocessor.ProcessedAudio audio,
                AudioTimelineAnchor anchor) {

            long nextSourceSampleIndex =
                    Math.addExact(
                            audio.lastOutputSourceSampleIndex,
                            SOURCE_SAMPLES_PER_ASR_SAMPLE
                    );

            return new SegmentMapping(
                    audio.sourceId,
                    anchor,
                    audio.inputSampleRate,
                    audio.outputSampleRate,
                    audio.decimationPhase,
                    audio.outputStartSample,
                    audio.firstOutputSourceSampleIndex,
                    audio.outputEndSample,
                    nextSourceSampleIndex,
                    true
            );
        }

        private static SegmentMapping invalid(String sourceId) {

            return new SegmentMapping(
                    sourceId,
                    null,
                    0,
                    0,
                    -1,
                    0L,
                    0L,
                    0L,
                    0L,
                    false
            );
        }

        private void invalidate() {
            valid = false;
        }
    }
}
