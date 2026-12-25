
package com.womomo8.livesub.audio.ipc;

import android.os.SharedMemory;
import com.womomo8.livesub.audio.ipc.IAudioCaptureCallback;

/**
 * LiveSub AI 系统音频采集进程控制接口。
 *
 * 本接口运行在独立的音频采集进程。
 *
 * 职责：
 * 1. 接收核心进程提供的共享内存。
 * 2. 建立采集端 PCM 写入映射。
 * 3. 启动和停止系统音频采集。
 * 4. 通过同步回调通知核心进程读取 PCM。
 *
 * PCM 数据不得通过 Binder 参数传输。
 */
interface IAudioCaptureService {

    /**
     * 启动系统音频采集。
     *
     * sharedMemory 由核心进程创建并传入。
     * 采集进程负责建立读写映射。
     *
     * 返回 true 表示启动请求已被接受，
     * 不代表 AudioRecord 已经成功启动。
     *
     * 后续实际采集错误通过 callback.onError() 通知。
     *
     * 同一个 sessionId + generation 不允许重复启动。
     */
    boolean startCapture(
        in SharedMemory sharedMemory,
        IAudioCaptureCallback callback,
        String sessionId,
        long generation,
        String sourceId,
        String timelineSegmentId
    );

    /**
     * 停止指定会话的音频采集。
     *
     * 不匹配当前会话身份时不得停止其他会话。
     */
    void stopCapture(
        String sessionId,
        long generation
    );

    /**
     * 查询指定会话是否正在采集。
     */
    boolean isCapturing(
        String sessionId,
        long generation
    );
}
