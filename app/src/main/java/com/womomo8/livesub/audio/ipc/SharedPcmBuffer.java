
package com.womomo8.livesub.audio.ipc;

import android.os.SharedMemory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * LiveSub AI 跨进程 PCM16 共享内存通道。
 *
 * 正式数据方向：
 * 1. 核心进程创建共享内存并建立只读映射。
 * 2. 核心进程通过 Binder 将 SharedMemory 传给采集进程。
 * 3. 采集进程建立读写映射。
 * 4. 采集进程写入一帧 PCM。
 * 5. 采集进程同步通知核心进程读取。
 * 6. 核心进程复制 PCM 后返回。
 * 7. 采集进程收到返回后才允许写入下一帧。
 *
 * PCM 数据不通过 Binder 传输。
 *
 * 本类只负责共享内存及 PCM 数据读写，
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

    /**
     * 当前进程是否具有写入映射。
     */
    private final boolean writable;

    /**
     * 当前进程是否为共享内存创建者。
     *
     * 只有创建者可以通过 Binder 传递共享内存句柄。
     */
    private final boolean owner;

    private volatile boolean closed;

    private SharedPcmBuffer(
            SharedMemory sharedMemory,
            ByteBuffer mappedBuffer,
            int capacityShorts,
            boolean writable,
            boolean owner) {

        this.sharedMemory = sharedMemory;
        this.mappedBuffer = mappedBuffer.order(ByteOrder.LITTLE_ENDIAN);
        this.capacityShorts = capacityShorts;
        this.writable = writable;
        this.owner = owner;
        this.closed = false;
    }

    /**
     * 创建核心进程使用的共享内存。
     *
     * 核心进程持有只读映射。
     * 创建完成后，通过 getSharedMemoryForTransfer()
     * 将共享内存句柄传递给采集进程。
     */
    public static SharedPcmBuffer createReaderOwner(
            String name,
            int capacityShorts) throws Exception {

        validateCapacity(capacityShorts);

        int byteCapacity =
                capacityShorts * BYTES_PER_SAMPLE;

        SharedMemory memory = null;

        try {
            memory = SharedMemory.create(
                    name == null ? "LiveSub-PCM" : name,
                    byteCapacity
            );

            ByteBuffer mapped = memory.mapReadOnly();

            if (mapped.capacity() < byteCapacity) {
                throw new IllegalStateException(
                        "Shared memory mapping is too small");
            }

            return new SharedPcmBuffer(
                    memory,
                    mapped,
                    capacityShorts,
                    false,
                    true
            );

        } catch (Throwable error) {
            closeMemory(memory);
            rethrow(error);
            throw new IllegalStateException("Unreachable");
        }
    }

    /**
     * 创建读写共享内存。
     *
     * 保留原有方法，供需要由当前进程创建写端的场景使用。
     * 正式系统音频跨进程链路应使用：
     * createReaderOwner() + openWriter()。
     */
    public static SharedPcmBuffer createWriter(
            String name,
            int capacityShorts) throws Exception {

        validateCapacity(capacityShorts);

        int byteCapacity =
                capacityShorts * BYTES_PER_SAMPLE;

        SharedMemory memory = null;

        try {
            memory = SharedMemory.create(
                    name == null ? "LiveSub-PCM" : name,
                    byteCapacity
            );

            ByteBuffer mapped = memory.mapReadWrite();

            if (mapped.capacity() < byteCapacity) {
                throw new IllegalStateException(
                        "Shared memory mapping is too small");
            }

            return new SharedPcmBuffer(
                    memory,
                    mapped,
                    capacityShorts,
                    true,
                    true
            );

        } catch (Throwable error) {
            closeMemory(memory);
            rethrow(error);
            throw new IllegalStateException("Unreachable");
        }
    }

    /**
     * 在采集进程中打开核心进程传入的共享内存。
     *
     * 采集进程建立读写映射。
     * 传入对象由当前实例接管并负责关闭。
     */
    public static SharedPcmBuffer openWriter(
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

            ByteBuffer mapped = sharedMemory.mapReadWrite();

            if (mapped.capacity() < requiredBytes) {
                throw new IllegalStateException(
                        "Shared memory mapping is too small");
            }

            return new SharedPcmBuffer(
                    sharedMemory,
                    mapped,
                    capacityShorts,
                    true,
                    false
            );

        } catch (Throwable error) {
            closeMemory(sharedMemory);
            rethrow(error);
            throw new IllegalStateException("Unreachable");
        }
    }

    /**
     * 打开共享内存的只读映射。
     *
     * 保留原有方法，供接收共享内存句柄后建立只读映射使用。
     * 正式核心进程创建端应使用 createReaderOwner()。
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
                    false,
                    false
            );

        } catch (Throwable error) {
            closeMemory(sharedMemory);
            rethrow(error);
            throw new IllegalStateException("Unreachable");
        }
    }

    /**
     * 获取需要通过 Binder 传递的共享内存对象。
     *
     * 只有创建者可以调用。
     * 调用后不能提前关闭本地共享内存。
     */
    public synchronized SharedMemory getSharedMemoryForTransfer() {

        ensureOpen();

        if (!owner) {
            throw new IllegalStateException(
                    "Only the shared memory owner can transfer it");
        }

        return sharedMemory;
    }

    /**
     * 写入一帧 PCM16。
     *
     * sampleCount 表示每声道采样帧数。
     * pcm16.length 必须等于 sampleCount * channels。
     *
     * 调用方必须在写入完成后，
     * 再同步通知核心进程读取。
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
     * 返回独立数组，可以安全交给现有 AudioFrame
     * 和 BoundedAudioFrameQueue。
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

    public boolean isOwner() {
        return owner;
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

    private static void closeMemory(SharedMemory memory) {

        if (memory == null) {
            return;
        }

        try {
            memory.close();
        } catch (Throwable ignored) {
        }
    }

    private static void rethrow(Throwable error)
            throws Exception {

        if (error instanceof Exception) {
            throw (Exception) error;
        }

        if (error instanceof Error) {
            throw (Error) error;
        }

        throw new RuntimeException(error);
    }

    /**
     * 释放当前进程的映射和共享内存句柄。
     *
     * 必须先停止读写和跨进程回调，再调用 close()。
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

        closeMemory(sharedMemory);
    }
}
