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
     *
     * 即使后续 ASR 拒绝该批音频，
     * 服务层也会在后续音频到达时建立新的时间段。
     */
    public synchronized void registerAudio(
            Pcm16AudioPreprocessor.ProcessedAudio audio,
            AudioTimelineAnchor anchor) {

        if (audio == null) {
            throw new IllegalArgumentException("audio");
        }

        if (audio.sessionId == null
                || audio.timelineSegmentId == null) {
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

            if (!validBlock
                    || audio.outputStartSample != 0L) {

                mappings.put(
                        key,
                        SegmentMapping.invalid(audio.sourceId)
                );

                return;
            }

            mappings.put(
                    key,
                    SegmentMapping.create(audio, anchor)
            );

            return;
        }

        if (!mapping.valid) {
            return;
        }

        if (!validBlock) {
            mapping.invalidate();
            return;
        }

        if (!same(mapping.sourceId, audio.sourceId)
                || mapping.outputSampleRate
                        != audio.outputSampleRate
                || mapping.inputSampleRate
                        != audio.inputSampleRate
                || mapping.decimationPhase
                        != audio.decimationPhase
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
                || audio.sourceId == null
                || audio.timelineSegmentId == null) {
            return false;
        }

        if (!same(anchor.sessionId, audio.sessionId)
                || anchor.generation != audio.generation
                || !same(anchor.sourceId, audio.sourceId)
