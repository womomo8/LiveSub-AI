
package com.womomo8.livesub.audio.ipc;

/**
 * 系统音频采集进程向核心进程发送的回调。
 *
 * PCM 数据不通过 Binder 传递。
 * 核心进程通过共享内存读取 PCM。
 *
 * onFrameReady 是同步调用：
 * 核心进程完成共享内存读取后才返回，
 * 采集进程收到返回后才能写入下一帧。
 */
interface IAudioCaptureCallback {

    /**
     * 通知核心进程读取共享内存中的一帧 PCM。
     *
     * 返回 true 表示核心进程已经完成读取和接收。
     * 返回 false 表示该帧未被接受。
     */
    boolean onFrameReady(
        String sessionId,
        long generation,
        String sourceId,
        long sequence,
        long timestampUs,
        int sampleRate,
        int channels,
        int encoding,
        int sampleCount,
        long sourceSampleFrameIndex,
        String timelineSegmentId,
        boolean discontinuity,
        String discontinuityReason
    );

    /**
     * 通知核心进程采集发生错误。
     */
    void onError(
        String sessionId,
        long generation,
        String stage,
        String message
    );

    /**
     * 通知核心进程采集已经停止。
     */
    void onStopped(
        String sessionId,
        long generation
    );
}
