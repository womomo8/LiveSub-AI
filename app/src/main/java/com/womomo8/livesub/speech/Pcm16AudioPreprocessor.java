
package com.womomo8.livesub.speech;

import com.womomo8.livesub.audio.AudioFrame;

/**
 * 将 48kHz 双声道 PCM16 转换为 16kHz 单声道 Float。
 *
 * 同时记录预处理输出与原始音频采样位置之间的映射。
 *
 * 原始 AudioFrame 不会被修改。
 * 连续音频块之间保留 FIR 滤波历史。
 * 发生不连续时清除滤波历史，并重新开始输出采样计数。
 *
 * 注意：
 * 这里记录的是采样位置映射，不代表已经获得媒体播放时间。
 */
public final class Pcm16AudioPreprocessor {

    public static final int INPUT_SAMPLE_RATE = 48000;
    public static final int OUTPUT_SAMPLE_RATE = 16000;

    private static final int INPUT_CHANNELS = 2;
    private static final int PCM16_ENCODING = 2;

    private static final int DECIMATION_FACTOR = 3;
    private static final int FILTER_GROUP_DELAY_SAMPLES = 7;

    private static final long UNKNOWN_SAMPLE_INDEX = -1L;

    private static final float[] FIR = {
        0.0011182952f,
        -0.0038947648f,
        -0.016034918f,
        -0.020363772f,
        0.020951808f,
        0.124497816f,
        0.24450684f,
        0.29843742f,
        0.24450684f,
        0.124497816f,
        0.020951808f,
        -0.020363772f,
        -0.016034918f,
        -0.0038947648f,
        0.0011182952f
    };

    private final float[] history = new float[FIR.length];

    /** 当前连续时间段内已经输入的采样帧数量。 */
    private long inputFramesSeen;

    /** 当前连续时间段内已经输出的 ASR 样本数量。 */
    private long outputSamplesEmitted;

    /** 上一块音频之后预期的下一个原始采样位置。 */
    private long expectedNextSourceSampleFrameIndex;

    private boolean hasExpectedSourcePosition;

    /**
     * 预处理时间映射质量。
     *
     * 当前只提供采样位置级映射，
     * 不表示已经建立绝对媒体时间。
     */
    public enum MappingQuality {
        SAMPLE_RELATIVE
    }

    /** FIR 滤波预热状态。 */
    public enum WarmupState {
        WARMING_UP,
        COMPLETED
    }

    /**
     * 一批预处理音频及其原始采样位置映射。
     */
    public static final class ProcessedAudio {

        public final String sessionId;
        public final long generation;
        public final String sourceId;
        public final String timelineSegmentId;

        public final long sequence;
        public final long captureArrivalTimeUs;

        /** 实际送入 ASR 的音频样本。 */
        public final float[] samples;

        public final int inputSampleRate;
        public final int outputSampleRate;

        /** 原始输入采样区间，结束位置不包含在区间内。 */
        public final long inputStartSample;
        public final long inputEndSample;

        /** ASR 输出采样区间，结束位置不包含在区间内。 */
        public final long outputStartSample;
        public final long outputEndSample;

        /** 第一个输出样本对应的 FIR 中心采样位置。 */
        public final long firstOutputSourceSampleIndex;

        /** 最后一个输出样本对应的 FIR 中心采样位置。 */
        public final long lastOutputSourceSampleIndex;

        /** 第一个实际输出位置的原始采样相位。 */
        public final int decimationPhase;

        /** FIR 理论群延迟，单位为输入采样帧。 */
        public final int filterGroupDelaySamples;

        /** 本批输入中因 FIR 预热而跳过的采样帧数量。 */
        public final int warmupSamplesSkipped;

        public final WarmupState warmupState;

        /** 本批音频是否发生不连续重置。 */
        public final boolean discontinuity;

        public final MappingQuality mappingQuality;

        private ProcessedAudio(
                AudioFrame frame,
                String timelineSegmentId,
                float[] samples,
                long outputStartSample,
                long outputEndSample,
                long firstOutputSourceSampleIndex,
                long lastOutputSourceSampleIndex,
                int decimationPhase,
                int warmupSamplesSkipped,
                WarmupState warmupState,
                boolean discontinuity) {

            this.sessionId = frame.sessionId;
            this.generation = frame.generation;
            this.sourceId = frame.sourceId;
            this.timelineSegmentId = timelineSegmentId;

            this.sequence = frame.sequence;
            this.captureArrivalTimeUs = frame.timestampUs;

            this.samples = samples;

            this.inputSampleRate = INPUT_SAMPLE_RATE;
            this.outputSampleRate = OUTPUT_SAMPLE_RATE;

            this.inputStartSample =
                    frame.sourceSampleFrameIndex;

            this.inputEndSample =
                    frame.sourceSampleFrameIndex + frame.sampleCount;

            this.outputStartSample = outputStartSample;
            this.outputEndSample = outputEndSample;

            this.firstOutputSourceSampleIndex =
                    firstOutputSourceSampleIndex;

            this.lastOutputSourceSampleIndex =
                    lastOutputSourceSampleIndex;

            this.decimationPhase = decimationPhase;

            this.filterGroupDelaySamples =
                    FILTER_GROUP_DELAY_SAMPLES;

            this.warmupSamplesSkipped =
                    warmupSamplesSkipped;

            this.warmupState = warmupState;

            this.discontinuity = discontinuity;

            this.mappingQuality =
                    MappingQuality.SAMPLE_RELATIVE;
        }
    }

    /**
     * 兼容旧调用方式。
     *
     * 旧代码仍然可以只获取 float[]。
     * 新的时间轴处理代码应使用 processWithMapping()。
     */
    public synchronized float[] process(AudioFrame frame) {
        return processWithMapping(frame, null).samples;
    }

    /**
     * 处理音频并返回完整采样位置映射。
     *
     * timelineSegmentId 由上游音频时间轴管理层提供。
     * 不在这里自行生成或伪造时间段身份。
     */
    public synchronized ProcessedAudio processWithMapping(
            AudioFrame frame,
            String timelineSegmentId) {

        validateFrame(frame);

        if (timelineSegmentId != null
                && timelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "timelineSegmentId must not be empty");
        }

        long frameStart = frame.sourceSampleFrameIndex;

        boolean discontinuity =
                frame.discontinuity
                || (hasExpectedSourcePosition
                && frameStart != expectedNextSourceSampleFrameIndex);

        if (discontinuity) {
            resetFilterHistory();
        }

        int inputFrameCount = frame.sampleCount;

        float[] output = new float[
                (inputFrameCount + DECIMATION_FACTOR - 1)
                        / DECIMATION_FACTOR
        ];

        int outputCount = 0;
        int warmupSamplesSkipped = 0;

        long firstOutputSourceSampleIndex =
                UNKNOWN_SAMPLE_INDEX;

        long lastOutputSourceSampleIndex =
                UNKNOWN_SAMPLE_INDEX;

        int decimationPhase = -1;

        long outputStartSample = outputSamplesEmitted;

        for (int sample = 0; sample < inputFrameCount; sample++) {

            int pcmIndex = sample * INPUT_CHANNELS;

            float left =
                    frame.pcm16[pcmIndex] / 32768.0f;

            float right =
                    frame.pcm16[pcmIndex + 1] / 32768.0f;

            float mono = (left + right) * 0.5f;

            // 更新连续 FIR 滤波历史。
            System.arraycopy(
                    history,
                    0,
                    history,
                    1,
                    history.length - 1
            );

            history[0] = mono;
            inputFramesSeen++;

            // FIR 历史未完整时不输出。
            if (inputFramesSeen < FIR.length) {
                warmupSamplesSkipped++;
                continue;
            }

            long sourceSampleIndex =
                    frameStart + sample;

            // 保持原始采样时间轴上的 3:1 降采样相位。
            //
            // 当前实现的输出位置：
            // 14、17、20……
            //
            // FIR 理论群延迟为 7 个输入采样帧。
            if ((sourceSampleIndex - (FIR.length - 1))
                    % DECIMATION_FACTOR != 0) {
                continue;
            }

            float filtered = 0.0f;

            for (int tap = 0; tap < FIR.length; tap++) {
                filtered += FIR[tap]
                        * history[FIR.length - 1 - tap];
            }

            if (filtered > 1.0f) {
                filtered = 1.0f;
            }

            if (filtered < -1.0f) {
                filtered = -1.0f;
            }

            output[outputCount++] = filtered;

            // 对称 FIR 的输出中心位置：
            // 当前输入位置减去 7 个采样帧。
            long filterCenterSourceSampleIndex =
                    sourceSampleIndex
                            - FILTER_GROUP_DELAY_SAMPLES;

            if (firstOutputSourceSampleIndex
                    == UNKNOWN_SAMPLE_INDEX) {

                firstOutputSourceSampleIndex =
                        filterCenterSourceSampleIndex;

                decimationPhase =
                        (int) (sourceSampleIndex
                                % DECIMATION_FACTOR);
            }

            lastOutputSourceSampleIndex =
                    filterCenterSourceSampleIndex;
        }

        expectedNextSourceSampleFrameIndex =
                frameStart + inputFrameCount;

        hasExpectedSourcePosition = true;

        float[] exactOutput;

        if (outputCount == output.length) {
            exactOutput = output;
        } else {
            exactOutput = new float[outputCount];

            System.arraycopy(
                    output,
                    0,
                    exactOutput,
                    0,
                    outputCount
            );
        }

        outputSamplesEmitted += outputCount;

        WarmupState warmupState =
                inputFramesSeen < FIR.length
                        ? WarmupState.WARMING_UP
                        : WarmupState.COMPLETED;

        return new ProcessedAudio(
                frame,
                timelineSegmentId,
                exactOutput,
                outputStartSample,
                outputSamplesEmitted,
                firstOutputSourceSampleIndex,
                lastOutputSourceSampleIndex,
                decimationPhase,
                warmupSamplesSkipped,
                warmupState,
                discontinuity
        );
    }

    private void validateFrame(AudioFrame frame) {

        if (frame == null || frame.pcm16 == null) {
            throw new IllegalArgumentException(
                    "AudioFrame is null");
        }

        if (frame.sampleRate != INPUT_SAMPLE_RATE) {
            throw new IllegalArgumentException(
                    "Expected 48000Hz, got "
                            + frame.sampleRate);
        }

        if (frame.channels != INPUT_CHANNELS) {
            throw new IllegalArgumentException(
                    "Expected stereo input, got "
                            + frame.channels);
        }

        if (frame.encoding != PCM16_ENCODING) {
            throw new IllegalArgumentException(
                    "Expected PCM16 input");
        }

        if (frame.sampleCount <= 0
                || (long) frame.sampleCount
                * INPUT_CHANNELS != frame.pcm16.length) {

            throw new IllegalArgumentException(
                    "PCM length does not match sampleCount");
        }

        if (frame.sourceSampleFrameIndex < 0L) {
            throw new IllegalArgumentException(
                    "Invalid source sample position");
        }

        if (frame.sourceSampleFrameIndex
                > Long.MAX_VALUE - frame.sampleCount) {

            throw new IllegalArgumentException(
                    "Source sample position overflow");
        }
    }

    /**
     * 发生音频不连续时调用。
     *
     * 清除 FIR 历史并重新开始当前时间段的输出采样计数。
     * 不修改原始音频源的采样位置追踪。
     */
    public synchronized void signalDiscontinuity() {
        resetFilterHistory();
    }

    private void resetFilterHistory() {

        for (int i = 0; i < history.length; i++) {
            history[i] = 0.0f;
        }

        inputFramesSeen = 0L;
        outputSamplesEmitted = 0L;
    }

    /**
     * 重置整个音频会话。
     */
    public synchronized void reset() {

        resetFilterHistory();

        expectedNextSourceSampleFrameIndex = 0L;
        hasExpectedSourcePosition = false;
    }
}
