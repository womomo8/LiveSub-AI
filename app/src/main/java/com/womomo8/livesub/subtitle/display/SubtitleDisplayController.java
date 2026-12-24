
package com.womomo8.livesub.subtitle.display;

import android.content.Context;

import com.womomo8.livesub.subtitle.SubtitleRecord;

/**
 * LiveSub AI 字幕显示控制器。
 *
 * 负责将正式字幕记录转换为显示输出。
 *
 * 不负责：
 * 1. ASR 识别；
 * 2. 翻译执行；
 * 3. 数据库读写；
 * 4. 时间轴计算；
 * 5. 字幕显示时长推算。
 *
 * 英文识别结果先显示。
 * 中文翻译成功后，再更新同一条字幕。
 */
public final class SubtitleDisplayController implements AutoCloseable {

    public enum DisplayMode {
        ENGLISH_ONLY,
        CHINESE_ONLY,
        BILINGUAL,
        OFF
    }

    private final SubtitleOverlayRenderer renderer;

    private boolean closed;

    private String activeSessionId;
    private long activeGeneration = -1L;

    private DisplayMode displayMode = DisplayMode.BILINGUAL;

    private String currentSubtitleId;
    private long currentSubtitleVersion = -1L;

    public SubtitleDisplayController(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        renderer = new SubtitleOverlayRenderer(context);
    }

    /**
     * 设置当前有效字幕会话。
     *
     * 新会话不会继承旧会话正在显示的字幕。
     */
    public synchronized void setActiveSession(
            String sessionId,
            long generation) {

        ensureOpen();

        if (sessionId == null || sessionId.length() == 0) {
            throw new IllegalArgumentException("sessionId");
        }

        if (generation < 0L) {
            throw new IllegalArgumentException("generation");
        }

        activeSessionId = sessionId;
        activeGeneration = generation;

        currentSubtitleId = null;
        currentSubtitleVersion = -1L;

        renderer.hide();
    }

    /**
     * 清除指定会话。
     *
     * 旧会话的停止通知不能清除新会话。
     */
    public synchronized void clearActiveSession(
            String sessionId,
            long generation) {

        if (closed) {
            return;
        }

        if (activeSessionId == null
                || !activeSessionId.equals(sessionId)
                || activeGeneration != generation) {
            return;
        }

        activeSessionId = null;
        activeGeneration = -1L;

        currentSubtitleId = null;
        currentSubtitleVersion = -1L;

        renderer.hide();
    }

    /**
     * 修改显示模式。
     *
     * 模式变化不修改字幕记录。
     */
    public synchronized void setDisplayMode(
            DisplayMode mode) {

        ensureOpen();

        if (mode == null) {
            throw new IllegalArgumentException("mode");
        }

        if (displayMode == mode) {
            return;
        }

        displayMode = mode;

        if (mode == DisplayMode.OFF) {
            renderer.hide();
        }
    }

    public synchronized DisplayMode getDisplayMode() {
        return displayMode;
    }

    /**
     * 接收已经保存的字幕记录。
     *
     * 同一字幕记录允许：
     * 1. 英文 PARTIAL / STABLE / FINAL 更新；
     * 2. 同一英文版本的中文翻译更新。
     *
     * 拒绝：
     * 1. 非当前会话记录；
     * 2. 旧英文版本；
     * 3. 已被新字幕替代的旧字幕更新。
     *
     * 此方法不要求字幕时间轴必须已经可用。
     * 实时英文识别结果不能因为时间轴未知而丢失显示机会。
     */
    public synchronized boolean acceptRecord(
            SubtitleRecord record) {

        if (closed || record == null) {
            return false;
        }

        if (activeSessionId == null
                || !activeSessionId.equals(record.sessionId)
                || activeGeneration != record.generation) {
            return false;
        }

        if (record.englishText == null
                || record.englishText.trim().length() == 0) {
            return false;
        }

        if (currentSubtitleId == null) {

            currentSubtitleId = record.subtitleId;
            currentSubtitleVersion = record.subtitleVersion;

        } else if (currentSubtitleId.equals(record.subtitleId)) {

            if (record.subtitleVersion < currentSubtitleVersion) {
                return false;
            }

            currentSubtitleVersion = record.subtitleVersion;

        } else {

            /*
             * 新字幕记录到达后，切换当前显示身份。
             *
             * 同一个会话中的旧字幕翻译结果不能重新抢占屏幕。
             * 历史字幕仍然保留在数据库中。
             */
            currentSubtitleId = record.subtitleId;
            currentSubtitleVersion = record.subtitleVersion;
        }

        render(record);

        return true;
    }

    /**
     * 根据当前显示模式输出文本。
     */
    private void render(SubtitleRecord record) {

        if (displayMode == DisplayMode.OFF) {
            renderer.hide();
            return;
        }

        String english = null;
        String chinese = null;

        switch (displayMode) {

            case ENGLISH_ONLY:
                english = record.englishText;
                break;

            case CHINESE_ONLY:
                if (record.chineseStatus
                        == SubtitleRecord.ChineseStatus.SUCCESS) {
                    chinese = record.chineseText;
                }
                break;

            case BILINGUAL:
                english = record.englishText;

                if (record.chineseStatus
                        == SubtitleRecord.ChineseStatus.SUCCESS) {
                    chinese = record.chineseText;
                }
                break;

            case OFF:
            default:
                renderer.hide();
                return;
        }

        renderer.show(english, chinese);
    }

    /**
     * 释放显示资源。
     */
    @Override
    public synchronized void close() {

        if (closed) {
            return;
        }

        closed = true;

        activeSessionId = null;
        activeGeneration = -1L;

        currentSubtitleId = null;
        currentSubtitleVersion = -1L;

        renderer.close();
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException(
                    "SubtitleDisplayController is closed"
            );
        }
    }
}
