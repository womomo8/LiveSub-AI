package com.womomo8.livesub.core;

import java.util.concurrent.atomic.AtomicLong;

/** Owns session generations so callbacks from old sessions can be rejected. */
public final class SessionManager {
    private final AtomicLong generations = new AtomicLong(0L);
    private volatile AudioSession current;

    public synchronized AudioSession begin() {
        current = AudioSession.create(generations.incrementAndGet());
        return current;
    }

    public synchronized void end() {
        current = null;
        generations.incrementAndGet();
    }

    public AudioSession current() { return current; }

    public boolean isCurrent(String sessionId, long generation) {
        AudioSession s = current;
        return s != null && s.generation == generation && s.sessionId.equals(sessionId);
    }
}
