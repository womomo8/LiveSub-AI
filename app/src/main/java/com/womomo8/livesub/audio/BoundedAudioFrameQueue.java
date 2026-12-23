package com.womomo8.livesub.audio;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded queue: when full, drop the oldest block to keep input latency bounded. */
public final class BoundedAudioFrameQueue {
    private final ArrayBlockingQueue<AudioFrame> queue;
    private final AtomicLong dropped = new AtomicLong();

    public BoundedAudioFrameQueue(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("capacity");
        queue = new ArrayBlockingQueue<>(capacity);
    }
    public void offer(AudioFrame frame) {
        if (!queue.offer(frame)) {
            queue.poll();
            dropped.incrementAndGet();
            queue.offer(frame);
        }
    }
    public AudioFrame poll() { return queue.poll(); }
    public int size() { return queue.size(); }
    public long droppedCount() { return dropped.get(); }
    public void clear() { queue.clear(); }
}
