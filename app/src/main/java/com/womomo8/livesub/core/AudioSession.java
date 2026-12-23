package com.womomo8.livesub.core;

import java.util.UUID;

/** Immutable identity for one active audio session. */
public final class AudioSession {
    public final String sessionId;
    public final long generation;

    public AudioSession(String sessionId, long generation) {
        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException("sessionId");
        }
        this.sessionId = sessionId;
        this.generation = generation;
    }

    public static AudioSession create(long generation) {
        return new AudioSession(UUID.randomUUID().toString(), generation);
    }
}
