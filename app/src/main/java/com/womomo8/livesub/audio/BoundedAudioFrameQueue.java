package com.womomo8.livesub.audio;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded queue: when full, drop the oldest block
 * to keep input latency bounded.
 *
 * A dropped block creates a discontinuity before the
 * next frame returned to the consumer.
 *
 * The queue records discontinuity facts only.
 * Timeline segment identities are managed by LiveSubAudioService.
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
     * The next frame returned by poll() will carry the
     * queue-overflow discontinuity reason.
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
     *
     * The frame keeps its original timeline identity.
     * The service decides whether a new segment is required.
     */
    public synchronized AudioFrame poll() {
        AudioFrame frame = queue.poll();

        if (frame == null) {
            return null;
        }

        if (!discontinuityPending) {
            return frame;
        }

        discontinuityPending = false;

        String queueReason =
                AudioFrame.DISCONTINUITY_REASON_QUEUE_OVERFLOW;

        String combinedReason;

        if (frame.discontinuityReason == null
                || frame.discontinuityReason.isEmpty()) {
            combinedReason = queueReason;
        } else if (frame.discontinuityReason.contains(queueReason)) {
            combinedReason = frame.discontinuityReason;
        } else {
            combinedReason =
                    frame.discontinuityReason + "|" + queueReason;
        }

        return frame.copyWithTimelineSegment(
                frame.timelineSegmentId,
                true,
                combinedReason
        );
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
