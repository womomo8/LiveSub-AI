
package com.womomo8.livesub.subtitle;

import android.content.Context;

import com.womomo8.livesub.speech.SpeechResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理 ASR 识别结果与字幕记录之间的关联。
 *
 * 职责：
 * 1. 校验当前 sessionId 和 generation。
 * 2. 将同一个识别片段关联到稳定的 subtitleId。
 * 3. 按 revision 更新英文字幕。
 * 4. 拒绝过期、乱序和 FINAL 之后的识别结果。
 * 5. 校验异步翻译结果的字幕身份和版本。
 * 6. 为后续显示调度提供字幕记录快照。
 * 7. 将所有有效字幕记录可靠持久保存。
 *
 * 本类不负责 ASR、时间轴映射、翻译执行或字幕显示。
 *
 * 所有公开的数据操作均使用 synchronized 保证线程安全。
 */
public final class SubtitleRecordManager {

    private final SubtitleRecordDatabase database;

    // Prevent late asynchronous callbacks from reopening the database.
    private boolean closed;

    /**
     * 当前有效播放会话。
     */
    private String activeSessionId;
    private long activeGeneration = -1L;

    /**
     * 按字幕 ID 保存记录，保持插入顺序。
     */
    private final Map<String, SubtitleRecord> records =
            new LinkedHashMap<>();

    /**
     * 识别片段身份与字幕记录之间的关联。
     *
     * 只存在于当前进程，不从数据库恢复。
     */
    private final Map<SegmentKey, SegmentState> segments =
            new HashMap<>();

    /**
     * 创建字幕管理器并恢复所有已保存记录。
     *
     * 活动会话和 ASR 片段关联不会从数据库恢复。
     */
    public SubtitleRecordManager(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        database = new SubtitleRecordDatabase(
                context.getApplicationContext()
        );

        for (SubtitleRecord record : database.loadAll()) {
            records.put(record.subtitleId, record);
        }
    }

    /**
     * 关闭数据库连接。
     */
    public synchronized void close() {
        if (closed) {
            return;
        }

        // Set the state before closing so later calls are rejected.
        closed = true;
        database.close();
    }

    /**
     * 设置当前有效会话。
     *
     * 切换会话不会删除旧字幕记录。
     */
    public synchronized void setActiveSession(
            String sessionId,
            long generation) {

        if (closed) {
            throw new IllegalStateException(
                    "SubtitleRecordManager is closed"
            );
        }

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException("sessionId");
        }

        if (generation < 0L) {
            throw new IllegalArgumentException("generation");
        }

        activeSessionId = sessionId;
        activeGeneration = generation;
    }

    /**
     * 清除当前有效会话。
     *
     * 只有身份完全匹配时才执行清除，
     * 防止旧会话的停止通知清除新会话。
     */
    public synchronized void clearActiveSession(
            String sessionId,
            long generation) {

        if (closed) {
            return;
        }

        if (isActiveSession(sessionId, generation)) {
            activeSessionId = null;
            activeGeneration = -1L;
        }
    }

    /**
     * 接收一条 ASR 识别结果。
     *
     * 兼容旧接口。
     * 未提供 sourceId 时，来源标识保持原值。
     *
     * 成功时返回更新后的 SubtitleRecord。
     * 结果无效、过期或乱序时返回 null。
     */
    public synchronized SubtitleRecord acceptResult(
            SpeechResult result) {

        return acceptResult(result, null);
    }

    /**
     * 接收 ASR 识别结果，并保存对应的音频来源标识。
     *
     * sourceId 不可用时传 null；
     * 后续有效时间轴结果仍可补充来源。
     */
    public synchronized SubtitleRecord acceptResult(
            SpeechResult result,
            String sourceId) {

        if (closed) {
            return null;
        }

        if (result == null) {
            return null;
        }

        if (!isActiveSession(
                result.sessionId,
                result.generation)) {
            return null;
        }

        if (result.text == null
                || result.text.trim().length() == 0) {
            return null;
        }

        SegmentKey key = new SegmentKey(
                result.sessionId,
                result.generation,
                result.segmentId
        );

        SegmentState state = segments.get(key);

        SubtitleRecord.EnglishStatus newStatus =
                convertStatus(result.stability);

        if (newStatus == null) {
            return null;
        }

        /*
         * 第一次收到该识别片段的结果。
         *
         * 正常情况下第一次文本 revision 为 1。
         * 即使首次收到的是 FINAL，也保留有效英文文本，
         * 并立即封存该记录。
         */
        if (state == null) {

            if (result.revision != 1L) {
                return null;
            }

            SubtitleRecord record = SubtitleRecord.create(
                    result.sessionId,
                    result.generation,
                    sourceId,
                    result.text,
                    newStatus
            );

            state = new SegmentState(
                    record.subtitleId,
                    result.revision,
                    result.text,
                    newStatus,
                    result.isFinal
            );

            // 必须先成功持久化，再更新内存状态。
            database.save(record);

            segments.put(key, state);
            records.put(record.subtitleId, record);

            return record;
        }

        /*
         * FINAL 已经封存。
         * 同一识别片段后续到达的结果全部拒绝。
         */
        if (state.finalized) {
            return null;
        }

        /*
         * 拒绝过期 revision。
         */
        if (result.revision < state.lastRevision) {
            return null;
        }

        /*
         * 相同 revision 不允许出现不同文本。
         */
        if (result.revision == state.lastRevision
                && !state.lastText.equals(result.text)) {
            return null;
        }

        /*
         * 新 revision 必须对应真正的文本变化，
         * 并且必须严格增加 1。
         */
        if (result.revision > state.lastRevision) {
            if (result.revision != state.lastRevision + 1L) {
                return null;
            }

            if (state.lastText.equals(result.text)) {
                return null;
            }
        }

        /*
         * 同一 revision 下，只允许状态向前变化。
         */
        if (result.revision == state.lastRevision
                && statusRank(newStatus)
                < statusRank(state.lastStatus)) {
            return null;
        }

        /*
         * 文本和状态均未变化时，不产生无意义更新。
         */
        if (result.revision == state.lastRevision
                && state.lastStatus == newStatus) {
            return null;
        }

        SubtitleRecord oldRecord =
                records.get(state.subtitleId);

        if (oldRecord == null) {
            return null;
        }

        /*
         * 仅英文文本变化时增加 subtitleVersion，
         * 并使旧中文翻译失效。
         */
        SubtitleRecord updatedRecord =
                oldRecord.withEnglish(
                        result.text,
                        newStatus
                );

        // 必须先成功持久化，再更新内存状态。
        database.save(updatedRecord);

        records.put(
                updatedRecord.subtitleId,
                updatedRecord
        );

        state.lastRevision = result.revision;
        state.lastText = result.text;
        state.lastStatus = newStatus;
        state.finalized = result.isFinal;

        return updatedRecord;
    }

    /**
     * 应用异步翻译结果。
     *
     * 只有 sessionId、generation、subtitleId
     * 和 subtitleVersion 全部匹配时才允许更新。
     *
     * 翻译失败不会改变英文文本或英文状态。
     */
    public synchronized boolean applyTranslationResult(
            String sessionId,
            long generation,
            String subtitleId,
            long subtitleVersion,
            String chineseText,
            SubtitleRecord.ChineseStatus chineseStatus) {

        if (closed) {
            return false;
        }

        if (sessionId == null
                || subtitleId == null
                || chineseStatus == null
                || generation < 0L
                || subtitleVersion < 1L) {
            return false;
        }

        SubtitleRecord record = records.get(subtitleId);

        if (record == null) {
            return false;
        }

        if (!record.sessionId.equals(sessionId)
                || record.generation != generation) {
            return false;
        }

        /*
         * 旧英文文本对应的翻译结果不能覆盖新版本。
         */
        if (record.subtitleVersion != subtitleVersion) {
            return false;
        }

        try {
            SubtitleRecord updated = record.withChinese(
                    chineseText,
                    chineseStatus
            );

            database.save(updated);
            records.put(subtitleId, updated);
            return true;

        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    /**
     * 更新字幕时间轴。
     *
     * 兼容旧接口。
     * 不提供 sourceId 时保留原有来源标识。
     *
     * 时间必须由独立时间轴处理层提供。
     * 本管理器不会使用 captureArrivalTimeUs 推算字幕时间。
     */
    public synchronized boolean updateTimeline(
            String sessionId,
            long generation,
            String subtitleId,
            long startTimeUs,
            long endTimeUs) {

        return updateTimeline(
                sessionId,
                generation,
                subtitleId,
                null,
                startTimeUs,
                endTimeUs
        );
    }

    /**
     * 更新字幕来源标识和时间轴。
     *
     * sourceId 为 null 时保留记录中已有的来源标识。
     */
    public synchronized boolean updateTimeline(
            String sessionId,
            long generation,
            String subtitleId,
            String sourceId,
            long startTimeUs,
            long endTimeUs) {

        if (closed) {
            return false;
        }

        if (sessionId == null || subtitleId == null) {
            return false;
        }

        SubtitleRecord record = records.get(subtitleId);

        if (record == null) {
            return false;
        }

        if (!record.sessionId.equals(sessionId)
                || record.generation != generation) {
            return false;
        }

        try {
            SubtitleRecord updated = record.withTimeline(
                    sourceId,
                    startTimeUs,
                    endTimeUs
            );

            database.save(updated);
            records.put(subtitleId, updated);
            return true;

        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    /**
     * 根据 subtitleId 查询字幕记录。
     */
    public synchronized SubtitleRecord getById(
            String subtitleId) {

        if (subtitleId == null) {
            return null;
        }

        return records.get(subtitleId);
    }

    /**
     * 获取指定会话的字幕记录快照。
     */
    public synchronized List<SubtitleRecord> getBySession(
            String sessionId) {

        if (sessionId == null) {
            return Collections.emptyList();
        }

        List<SubtitleRecord> result = new ArrayList<>();

        for (SubtitleRecord record : records.values()) {
            if (sessionId.equals(record.sessionId)) {
                result.add(record);
            }
        }

        return Collections.unmodifiableList(result);
    }

    /**
     * 获取全部字幕记录快照。
     *
     * 返回列表不可修改。
     * SubtitleRecord 本身也是不可变对象。
     */
    public synchronized List<SubtitleRecord> getAll() {

        return Collections.unmodifiableList(
                new ArrayList<>(records.values())
        );
    }

    /**
     * 判断指定会话是否为当前有效会话。
     */
    private boolean isActiveSession(
            String sessionId,
            long generation) {

        return activeSessionId != null
                && activeSessionId.equals(sessionId)
                && activeGeneration == generation;
    }

    /**
     * 将 ASR 状态转换为字幕英文状态。
     */
    private static SubtitleRecord.EnglishStatus convertStatus(
            SpeechResult.Stability stability) {

        if (stability == null) {
            return null;
        }

        switch (stability) {

            case PARTIAL:
                return SubtitleRecord.EnglishStatus.PARTIAL;

            case STABLE:
                return SubtitleRecord.EnglishStatus.STABLE;

            case FINAL:
                return SubtitleRecord.EnglishStatus.FINAL;

            default:
                return null;
        }
    }

    /**
     * 同一 revision 下的状态顺序。
     */
    private static int statusRank(
            SubtitleRecord.EnglishStatus status) {

        if (status == SubtitleRecord.EnglishStatus.PARTIAL) {
            return 1;
        }

        if (status == SubtitleRecord.EnglishStatus.STABLE) {
            return 2;
        }

        if (status == SubtitleRecord.EnglishStatus.FINAL) {
            return 3;
        }

        return 0;
    }

    /**
     * 一个 ASR 识别片段的完整身份。
     *
     * timelineSegmentId 不属于这里的身份键，
     * 不能代替 segmentId。
     */
    private static final class SegmentKey {

        private final String sessionId;
        private final long generation;
        private final String segmentId;

        SegmentKey(
                String sessionId,
                long generation,
                String segmentId) {

            if (sessionId == null
                    || sessionId.length() == 0
                    || segmentId == null
                    || segmentId.length() == 0) {
                throw new IllegalArgumentException(
                        "Invalid segment identity"
                );
            }

            this.sessionId = sessionId;
            this.generation = generation;
            this.segmentId = segmentId;
        }

        @Override
        public boolean equals(Object object) {

            if (this == object) {
                return true;
            }

            if (!(object instanceof SegmentKey)) {
                return false;
            }

            SegmentKey other = (SegmentKey) object;

            return generation == other.generation
                    && sessionId.equals(other.sessionId)
                    && segmentId.equals(other.segmentId);
        }

        @Override
        public int hashCode() {

            int result = sessionId.hashCode();

            result = 31 * result
                    + (int) (generation ^ (generation >>> 32));

            result = 31 * result + segmentId.hashCode();

            return result;
        }
    }

    /**
     * 保存一个识别片段的最新处理状态。
     */
    private static final class SegmentState {

        private final String subtitleId;

        private long lastRevision;
        private String lastText;

        private SubtitleRecord.EnglishStatus lastStatus;

        private boolean finalized;

        SegmentState(
                String subtitleId,
                long lastRevision,
                String lastText,
                SubtitleRecord.EnglishStatus lastStatus,
                boolean finalized) {

            this.subtitleId = subtitleId;
            this.lastRevision = lastRevision;
            this.lastText = lastText;
            this.lastStatus = lastStatus;
            this.finalized = finalized;
        }
    }
}
