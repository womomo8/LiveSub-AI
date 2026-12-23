
package com.womomo8.livesub.subtitle;

import java.util.UUID;

/**
 * Immutable subtitle record.
 *
 * English text and Chinese translation have independent states.
 * subtitleVersion identifies the current English text revision.
 */
public final class SubtitleRecord {

    /**
     * English subtitle processing state.
     */
    public enum EnglishStatus {
        EMPTY,
        PARTIAL,
        STABLE,
        FINAL,
        ERROR
    }

    /**
     * Chinese translation processing state.
     */
    public enum ChineseStatus {
        NOT_REQUESTED,
        QUEUED,
        TRANSLATING,
        SUCCESS,
        FAILED,
        CANCELLED
    }

    /**
     * -1 means that the corresponding timeline position
     * has not been determined yet.
     */
    public static final long UNKNOWN_TIME_US = -1L;

    public final String subtitleId;
    public final String sessionId;
    public final long generation;
    public final String sourceId;

    public final long startTimeUs;
    public final long endTimeUs;

    public final String englishText;
    public final String chineseText;

    public final EnglishStatus englishStatus;
    public final ChineseStatus chineseStatus;

    public final long subtitleVersion;

    public final long createdAt;
    public final long updatedAt;

    public SubtitleRecord(
            String subtitleId,
            String sessionId,
            long generation,
            String sourceId,
            long startTimeUs,
            long endTimeUs,
            String englishText,
            String chineseText,
            EnglishStatus englishStatus,
            ChineseStatus chineseStatus,
            long subtitleVersion,
            long createdAt,
            long updatedAt) {

        if (subtitleId == null || subtitleId.length() == 0) {
            throw new IllegalArgumentException("subtitleId");
        }

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException("sessionId");
        }

        if (generation < 0L) {
            throw new IllegalArgumentException("generation");
        }

        if (startTimeUs < UNKNOWN_TIME_US
                || endTimeUs < UNKNOWN_TIME_US) {
            throw new IllegalArgumentException("Invalid timeline position");
        }

        if (startTimeUs != UNKNOWN_TIME_US
                && endTimeUs != UNKNOWN_TIME_US
                && endTimeUs < startTimeUs) {
            throw new IllegalArgumentException("endTimeUs before startTimeUs");
        }

        if (englishText == null) {
            throw new IllegalArgumentException("englishText");
        }

        if (englishStatus == null || chineseStatus == null) {
            throw new IllegalArgumentException("Subtitle status is required");
        }

        if (subtitleVersion < 1L) {
            throw new IllegalArgumentException("subtitleVersion");
        }

        if (createdAt < 0L || updatedAt < createdAt) {
            throw new IllegalArgumentException("Invalid record timestamps");
        }

        this.subtitleId = subtitleId;
        this.sessionId = sessionId;
        this.generation = generation;
        this.sourceId = sourceId;
        this.startTimeUs = startTimeUs;
        this.endTimeUs = endTimeUs;
        this.englishText = englishText;
        this.chineseText = chineseText;
        this.englishStatus = englishStatus;
        this.chineseStatus = chineseStatus;
        this.subtitleVersion = subtitleVersion;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /**
     * Creates a new English subtitle record.
     *
     * Timeline positions remain unknown until a reliable
     * media/audio clock mapping is available.
     */
    public static SubtitleRecord create(
            String sessionId,
            long generation,
            String sourceId,
            String englishText,
            EnglishStatus status) {

        long now = System.currentTimeMillis();

        return new SubtitleRecord(
                UUID.randomUUID().toString(),
                sessionId,
                generation,
                sourceId,
                UNKNOWN_TIME_US,
                UNKNOWN_TIME_US,
                englishText,
                null,
                status,
                ChineseStatus.NOT_REQUESTED,
                1L,
                now,
                now
        );
    }

    /**
     * Creates a revised English subtitle.
     *
     * A new English revision invalidates any translation
     * produced for the previous version.
     */
    public SubtitleRecord withEnglish(
            String newEnglishText,
            EnglishStatus newStatus) {

        if (newEnglishText == null || newStatus == null) {
            throw new IllegalArgumentException("Invalid English update");
        }

        if (englishText.equals(newEnglishText)
                && englishStatus == newStatus) {
            return this;
        }

        return new SubtitleRecord(
                subtitleId,
                sessionId,
                generation,
                sourceId,
                startTimeUs,
                endTimeUs,
                newEnglishText,
                null,
                newStatus,
                ChineseStatus.NOT_REQUESTED,
                subtitleVersion + 1L,
                createdAt,
                System.currentTimeMillis()
        );
    }

    /**
     * Updates the Chinese translation for the current
     * English version. Translation updates do not change
     * subtitleVersion.
     */
    public SubtitleRecord withChinese(
            String newChineseText,
            ChineseStatus newStatus) {

        if (newStatus == null) {
            throw new IllegalArgumentException("newStatus");
        }

        if (newStatus == ChineseStatus.SUCCESS
                && (newChineseText == null
                || newChineseText.length() == 0)) {
            throw new IllegalArgumentException(
                    "Successful translation must contain text");
        }

        return new SubtitleRecord(
                subtitleId,
                sessionId,
                generation,
                sourceId,
                startTimeUs,
                endTimeUs,
                englishText,
                newChineseText,
                englishStatus,
                newStatus,
                subtitleVersion,
                createdAt,
                System.currentTimeMillis()
        );
    }

    /**
     * Updates the known timeline range without changing
     * either language's text or version.
     */
    public SubtitleRecord withTimeline(
            long newStartTimeUs,
            long newEndTimeUs) {

        return new SubtitleRecord(
                subtitleId,
                sessionId,
                generation,
                sourceId,
                newStartTimeUs,
                newEndTimeUs,
                englishText,
                chineseText,
                englishStatus,
                chineseStatus,
                subtitleVersion,
                createdAt,
                System.currentTimeMillis()
        );
    }
}
