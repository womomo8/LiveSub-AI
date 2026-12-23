package com.womomo8.livesub.audio;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded queue: when full, drop the oldest block
 * to keep input latency bounded.
 *
 * A dropped block creates a discontinuity before the
 * next frame returned to the consumer.
 */
public final class BoundedAudioFrameQueue {

    private final ArrayBlockingQueue<AudioFrame> queue;
    private final AtomicLong dropped = new AtomicLong();

    /** Protected by this queue object's monitor. */
    private boolean discontinuityPending;

    public BoundedAudioFrameQueue(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity");
        }

        queue = new ArrayBlockingQueue<>(capacity);
    }

    /**
     * Adds a frame.
     *
     * If the queue is full, the oldest frame is discarded.
     * The next frame returned by poll() will be marked
     * as discontinuous.
     */
    public synchronized void offer(AudioFrame frame) {
        if (frame == null) {
            throw new IllegalArgumentException("frame");
        }

        if (!queue.offer(frame)) {
            queue.poll();

            dropped.incrementAndGet();
            discontinuityPending = true;

            if (!queue.offer(frame)) {
                throw new IllegalStateException(
                        "Unable to enqueue audio frame after dropping oldest");
            }
        }
    }

    /**
     * Returns the next frame.
     *
     * A pending discontinuity is attached here, rather
     * than to the newest frame added by the producer.
     */
    public synchronized AudioFrame poll() {
        AudioFrame frame = queue.poll();

        if (frame == null) {
            return null;
        }

        if (discontinuityPending) {
            discontinuityPending = false;

            if (!frame.discontinuity) {
                return new AudioFrame(
                        frame.sessionId,
                        frame.generation,
                        frame.sourceId,
                        frame.sequence,
                        frame.timestampUs,
                        frame.sampleRate,
                        frame.channels,
                        frame.encoding,
                        frame.pcm16,
                        frame.sampleCount,
                        frame.sourceSampleFrameIndex,
                        true
                );
            }
        }

        return frame;
    }

    public synchronized int size() {
        return queue.size();
    }

    public long droppedCount() {
        return dropped.get();
    }

    public synchronized void clear() {
        queue.clear();
        discontinuityPending = false;
    }
}
