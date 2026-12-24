
package com.womomo8.livesub.audio.ipc;

import android.os.SharedMemory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * LiveSub AI 跨进程 PCM16 共享内存通道。
 *
 * 采用单帧缓冲区：
 * 1. 采集进程创建共享内存并建立读写映射。
 * 2. 核心进程通过 Binder 接收 SharedMemory 并建立只读映射。
 * 3. 采集进程写入一帧 PCM。
 * 4. 采集进程同步调用 Binder 通知核心进程。
 * 5. 核心进程读取并复制 PCM 后返回。
 * 6. 采集进程收到返回后才允许写入下一帧。
 *
 * PCM 数据不通过 Binder 传输。
 *
 * 本类只负责共享内存和 PCM 数据读写，
 * 不负责会话身份、时间轴和音频队列管理。
 */
public final class SharedPcmBuffer implements AutoCloseable {

    private static final int BYTES_PER_SAMPLE = 2;

    /**
     * 当前系统音频采集器每次最多读取 4096 个 short。
     */
    public static final int DEFAULT_CAPACITY_SHORTS = 4096;

    private final SharedMemory sharedMemory;
    private final ByteBuffer mappedBuffer;
    private final int capacityShorts;
    private final boolean writable;

    private volatile boolean closed;

    private SharedPcmBuffer(
            SharedMemory sharedMemory,
            ByteBuffer mappedBuffer,
            int capacityShorts,
            boolean writable) {

        this.sharedMemory = sharedMemory;
        this.mappedBuffer = mappedBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.capacityShorts = capacityShorts;
        this.writable = writable;
        this.closed = false;
    }

    /**
     * 创建采集进程使用的读写共享内存。
     */
    public static SharedPcmBuffer createWriter(
            String name,
            int capacityShorts) throws Exception {

        validateCapacity(capacityShorts);

        long byteCapacity =
                (long) capacityShorts * BYTES_PER_SAMPLE;

        if (byteCapacity > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "Shared PCM buffer is too large");
        }

        SharedMemory memory = null;

        try {
            memory = SharedMemory.create(
                    name == null ? "LiveSub-PCM" : name,
                    (int) byteCapacity
            );

            ByteBuffer mapped = memory.mapReadWrite();

            if (mapped.capacity() < byteCapacity) {
                throw new IllegalStateException(
                        "Shared memory mapping is smaller than requested");
            }

            return new SharedPcmBuffer(
                    memory,
                    mapped,
                    capacityShorts,
                    true
            );

        } catch (Throwable error) {
            if (memory != null) {
                try {
                    memory.close();
                } catch (Throwable ignored) {
                }
            }

            if (error instanceof Exception) {
                throw (Exception) error;
            }

            throw new RuntimeException(error);
        }
    }

    /**
     * 在核心进程中打开通过 Binder 收到的共享内存。
     *
     * sharedMemory 必须是采集进程创建并传递过来的
     * SharedMemory Parcelable 实例。
     */
    public static SharedPcmBuffer openReader(
            SharedMemory sharedMemory,
            int capacityShorts) throws Exception {

        validateCapacity(capacityShorts);

        if (sharedMemory == null) {
            throw new IllegalArgumentException(
                    "SharedMemory is null");
        }

        long requiredBytes =
                (long) capacityShorts * BYTES_PER_SAMPLE;

        try {
            if (sharedMemory.getSize() < requiredBytes) {
                throw new IllegalArgumentException(
                        "Shared memory capacity is insufficient");
            }

            ByteBuffer mapped = sharedMemory.mapReadOnly();

            if (mapped.capacity() < requiredBytes) {
                throw new IllegalStateException(
                        "Shared memory mapping is too small");
            }

            return new SharedPcmBuffer(
                    sharedMemory,
                    mapped,
                    capacityShorts,
                    false
            );

        } catch (Throwable error) {
            try {
                sharedMemory.close();
            } catch (Throwable ignored) {
            }

            if (error instanceof Exception) {
                throw (Exception) error;
            }

            throw new RuntimeException(error);
        }
    }

    /**
     * 获取需要通过 Binder 传递给核心进程的共享内存对象。
     *
     * 只允许写入端调用。
     * 不得在传递后提前关闭本地共享内存。
     */
    public synchronized SharedMemory getSharedMemoryForTransfer() {

        ensureOpen();

        if (!writable) {
            throw new IllegalStateException(
                    "Reader cannot transfer shared memory");
        }

        return sharedMemory;
    }

    /**
     * 将一帧 PCM16 写入共享内存。
     *
     * sampleCount 表示每声道采样帧数。
     * pcm16.length 必须等于 sampleCount * channels。
     *
     * 写入完成后，调用方才能通知核心进程读取。
     */
    public synchronized void write(
            short[] pcm16,
            int sampleCount,
            int channels) {

        ensureOpen();

        if (!writable) {
            throw new IllegalStateException(
                    "Shared PCM buffer is read-only");
        }

        int valueCount = validateFrame(
                pcm16,
                sampleCount,
                channels
        );

        if (valueCount > capacityShorts) {
            throw new IllegalArgumentException(
                    "PCM frame exceeds shared memory capacity");
        }

        for (int i = 0; i < valueCount; i++) {
            mappedBuffer.putShort(
                    i * BYTES_PER_SAMPLE,
                    pcm16[i]
            );
        }
    }

    /**
     * 从共享内存读取一帧 PCM16。
     *
     * 返回独立数组，调用方可以安全地交给现有
     * AudioFrame 和 BoundedAudioFrameQueue。
     *
     * 本方法不改变共享内存中的数据。
     */
    public synchronized short[] read(
            int sampleCount,
            int channels) {

        ensureOpen();

        if (writable) {
            throw new IllegalStateException(
                    "Writer cannot use the reader API");
        }

        long valueCountLong =
                (long) sampleCount * channels;

        if (sampleCount <= 0
                || channels <= 0
                || valueCountLong > capacityShorts
                || valueCountLong > Integer.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Invalid PCM frame dimensions");
        }

        int valueCount = (int) valueCountLong;

        short[] result = new short[valueCount];

        for (int i = 0; i < valueCount; i++) {
            result[i] = mappedBuffer.getShort(
                    i * BYTES_PER_SAMPLE
            );
        }

        return result;
    }

    public int getCapacityShorts() {
        return capacityShorts;
    }

    public int getCapacityBytes() {
        return capacityShorts * BYTES_PER_SAMPLE;
    }

    public boolean isWritable() {
        return writable;
    }

    public boolean isClosed() {
        return closed;
    }

    private static int validateFrame(
            short[] pcm16,
            int sampleCount,
            int channels) {

        if (pcm16 == null) {
            throw new IllegalArgumentException(
                    "PCM data is null");
        }

        if (sampleCount <= 0 || channels <= 0) {
            throw new IllegalArgumentException(
                    "Invalid PCM frame dimensions");
        }

        long expectedValues =
                (long) sampleCount * channels;

        if (expectedValues != pcm16.length
                || expectedValues > Integer.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "PCM length does not match frame dimensions");
        }

        return (int) expectedValues;
    }

    private static void validateCapacity(int capacityShorts) {

        if (capacityShorts <= 0) {
            throw new IllegalArgumentException(
                    "capacityShorts must be positive");
        }

        if ((long) capacityShorts * BYTES_PER_SAMPLE
                > Integer.MAX_VALUE) {

            throw new IllegalArgumentException(
                    "Shared PCM buffer capacity is too large");
        }
    }

    private void ensureOpen() {

        if (closed) {
            throw new IllegalStateException(
                    "Shared PCM buffer is closed");
        }
    }

    /**
     * 释放映射和本进程持有的共享内存句柄。
     *
     * 必须先停止音频读写和跨进程回调，
     * 再调用 close()。
     */
    @Override
    public synchronized void close() {

        if (closed) {
            return;
        }

        closed = true;

        try {
            SharedMemory.unmap(mappedBuffer);
        } catch (Throwable ignored) {
        }

        try {
            sharedMemory.close();
        } catch (Throwable ignored) {
        }
    }
}
