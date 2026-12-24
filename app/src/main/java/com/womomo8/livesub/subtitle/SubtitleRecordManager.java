
package com.womomo8.livesub.subtitle;

import android.content.Context;

import com.womomo8.livesub.speech.SpeechResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
 * 数据库是历史字幕记录的唯一数据源。
 * 本类只在内存中保留当前活动识别片段的处理状态。
 *
 * 所有公开的数据操作均使用 synchronized 保证线程安全。
 */
public final class SubtitleRecordManager {

    private final SubtitleRecordDatabase database;

    /**
     * 防止关闭数据库后，迟到回调再次访问数据库。
     */
    private boolean closed;

    /**
     * 当前有效播放会话。
     */
    private String activeSessionId;
    private long activeGeneration = -1L;

    /**
     * 当前活动识别片段状态。
     *
     * Sherpa 引擎使用单一 worker 串行处理识别命令，
     * 同一识别片段的 PARTIAL 和 FINAL 回调按顺序到达。
     *
     * 因此只需要保存当前片段，不需要长期保存历史片段 Map。
     */
    private SegmentState activeSegment;

    /**
     * 创建字幕管理器。
     *
     * 不再将全部历史字幕加载到内存。
     * 历史记录需要时直接从数据库读取。
     */
    public SubtitleRecordManager(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        database = new SubtitleRecordDatabase(
                context.getApplicationContext()
        );
    }

    /**
     * 关闭数据库连接。
     */
    public synchronized void close() {
        if (closed) {
            return;
        }

        closed = true;
        activeSegment = null;

        database.close();
    }

    /**
     * 设置当前有效会话。
     *
     * 切换会话不会删除旧字幕记录。
     * 新会话不继承旧会话的识别片段状态。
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
        activeSegment = null;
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
            activeSegment = null;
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

        if (closed || result == null) {
            return null;
        }

        if (!isActiveSession(
                result.sessionId,
                result.generation)) {
            return null;
        }

        if (result.segmentId == null
                || result.segmentId.length() == 0
                || result.text == null
                || result.text.trim().length() == 0) {
            return null;
        }

        SubtitleRecord.EnglishStatus newStatus =
                convertStatus(result.stability);

        if (newStatus == null) {
            return null;
        }

        SegmentState state = activeSegment;

        /*
         * 当前没有活动片段，或者识别结果属于新片段。
         *
         * 新片段第一次有效文本必须从 revision=1 开始。
         */
        if (state == null || !state.matches(result)) {

            /*
             * 旧片段尚未 FINAL 时，不允许直接切换到新片段。
             *
             * 正常 Sherpa worker 顺序是：
             * 旧片段 FINAL 回调完成 -> 创建新片段 -> 新片段结果回调。
             *
             * 如果这里发现旧片段未 FINAL，说明结果顺序不符合预期，
             * 必须拒绝新片段，不能静默丢弃旧片段状态。
             */
            if (state != null && !state.finalized) {
                return null;
            }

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

            SegmentState newState = new SegmentState(
                    result.sessionId,
                    result.generation,
                    result.segmentId,
                    record.subtitleId,
                    result.revision,
                    result.text,
                    newStatus,
                    result.isFinal
            );

            /*
             * 必须先成功持久化，再更新内存状态。
             */
            database.save(record);

            activeSegment = newState;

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

        /*
         * 历史记录按需从数据库读取，不在内存中缓存全部记录。
         */
        SubtitleRecord oldRecord =
                database.getById(state.subtitleId);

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

        /*
         * 必须先成功持久化，再更新内存状态。
         */
        database.save(updatedRecord);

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

        SubtitleRecord record = database.getById(subtitleId);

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

        SubtitleRecord record = database.getById(subtitleId);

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

        if (closed || subtitleId == null) {
            return null;
        }

        return database.getById(subtitleId);
    }

    /**
     * 查询全部历史字幕记录数量。
     *
     * 只执行数据库 COUNT 查询，不加载字幕正文。
     */
    public synchronized long countAll() {

        if (closed) {
            return 0L;
        }

        return database.countAll();
    }

    /**
     * 分页读取全部历史字幕记录。
     *
     * 不会将全部历史记录长期保存在内存中。
     */
    public synchronized List<SubtitleRecord> loadPage(
            int pageSize,
            int offset) {

        if (closed) {
            return Collections.emptyList();
        }

        return Collections.unmodifiableList(
                new ArrayList<>(
                        database.loadPage(pageSize, offset)
                )
        );
    }

    /**
     * 分页读取指定会话和代次的字幕记录。
     *
     * 不读取其他会话的数据。
     */
    public synchronized List<SubtitleRecord> loadBySessionPage(
            String sessionId,
            long generation,
            int pageSize,
            int offset) {

        if (closed) {
            return Collections.emptyList();
        }

        return Collections.unmodifiableList(
                new ArrayList<>(
                        database.loadBySessionPage(
                                sessionId,
                                generation,
                                pageSize,
                                offset
                        )
                )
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
     * 保存当前识别片段的最新处理状态。
     *
     * 不保存历史片段状态。
     */
    private static final class SegmentState {

        private final String sessionId;
        private final long generation;
        private final String segmentId;
        private final String subtitleId;

        private long lastRevision;
        private String lastText;

        private SubtitleRecord.EnglishStatus lastStatus;

        private boolean finalized;

        SegmentState(
                String sessionId,
                long generation,
                String segmentId,
                String subtitleId,
                long lastRevision,
                String lastText,
                SubtitleRecord.EnglishStatus lastStatus,
                boolean finalized) {

            this.sessionId = sessionId;
            this.generation = generation;
            this.segmentId = segmentId;
            this.subtitleId = subtitleId;
            this.lastRevision = lastRevision;
            this.lastText = lastText;
            this.lastStatus = lastStatus;
            this.finalized = finalized;
        }

        boolean matches(SpeechResult result) {

            return result != null
                    && sessionId.equals(result.sessionId)
                    && generation == result.generation
                    && segmentId.equals(result.segmentId);
        }
    }
}
