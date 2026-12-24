
package com.womomo8.livesub.speech;

import java.io.File;

/**
 * 所有流式语音识别引擎的统一接口。
 *
 * 输入音频必须是：
 * 16kHz、单声道、归一化 float PCM。
 *
 * 音频采样映射由上游预处理器提供。
 * 识别引擎不得自行伪造媒体时间。
 */
public interface SpeechEngine {

    interface Listener {

        /**
         * 收到临时或最终识别结果。
         */
        void onResult(SpeechResult result);

        /**
         * 识别引擎发生普通错误。
         *
         * 普通错误不代表当前识别会话一定无法继续。
         * 例如，结束会话时处理剩余音频失败。
         */
        void onError(
                String sessionId,
                long generation,
                Throwable error);

        /**
         * 当前识别会话发生致命错误。
         *
         * 致命错误表示当前会话已经无法可靠地继续接收音频。
         * 上游必须停止音频输入，并按正常流程排空和结束会话。
         *
         * 默认转发到普通错误回调，保持旧监听器兼容。
         * 需要区分致命错误的监听器应显式覆盖此方法。
         */
        default void onFatalError(
                String sessionId,
                long generation,
                Throwable error) {

            onError(
                    sessionId,
                    generation,
                    error);
        }
    }

    /**
     * 设置识别结果监听器。
     */
    void setListener(Listener listener);

    /**
     * 从外部目录加载识别模型。
     */
    void initialize(File modelDirectory) throws Exception;

    /**
     * 启动识别会话。
     *
     * 兼容不支持时间段身份的旧实现。
     */
    void startSession(
            String sessionId,
            long generation);

    /**
     * 启动带有上游时间段身份的识别会话。
     *
     * 具体识别引擎必须显式实现。
     */
    default void startSession(
            String sessionId,
            long generation,
            String timelineSegmentId) {

        if (timelineSegmentId == null
                || timelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "timelineSegmentId must not be empty");
        }

        throw new UnsupportedOperationException(
                "Timeline-aware startSession must be implemented");
    }

    /**
     * 通知识别引擎音频时间轴发生不连续。
     *
     * 旧识别片段应尽可能完成，
     * 后续音频必须进入新的识别流。
     */
    default void signalDiscontinuity() {
        // 兼容旧实现。
    }

    /**
     * 通知识别引擎建立新的音频时间段。
     *
     * 具体识别引擎必须显式实现。
     */
    default void signalDiscontinuity(
            String nextTimelineSegmentId) {

        if (nextTimelineSegmentId == null
                || nextTimelineSegmentId.length() == 0) {
            throw new IllegalArgumentException(
                    "nextTimelineSegmentId must not be empty");
        }

        throw new UnsupportedOperationException(
                "Timeline-aware discontinuity must be implemented");
    }

    /**
     * 提交普通 16kHz 单声道音频。
     *
     * timestampUs 表示音频采集到达时间，
     * 不代表媒体播放时间。
     *
     * 如果引擎拒绝音频，必须返回 false。
     *
     * 此旧接口不包含完整采样映射。
     */
    boolean acceptAudio(
            float[] samples,
            long timestampUs);

    /**
     * 提交带有完整预处理采样映射的音频。
     *
     * 具体识别引擎必须显式覆盖此方法，
     * 将映射元数据与音频一起放入有序处理队列。
     *
     * 默认实现拒绝不支持完整映射的旧引擎，
     * 不得降级调用旧接口并静默丢失：
     *
     * - sessionId
     * - generation
     * - sourceId
     * - timelineSegmentId
     * - 原始采样位置映射
     * - discontinuity
     * - mappingQuality
     *
     * 如果引擎没有实现完整映射接口，返回 false。
     */
    default boolean acceptAudio(
            Pcm16AudioPreprocessor.ProcessedAudio audio) {

        if (audio == null || audio.samples == null) {
            return false;
        }

        return false;
    }

    /**
     * 结束当前会话并处理剩余音频。
     */
    void finishSession();

    /**
     * 释放识别引擎资源。
     */
    void close();
}
