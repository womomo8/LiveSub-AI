
package com.womomo8.livesub.subtitle.display;

import android.content.Context;
import android.content.SharedPreferences;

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
 * 新识别记录和已有记录更新使用不同入口，
 * 防止迟到的旧字幕翻译结果重新抢占屏幕。
 */
public final class SubtitleDisplayController implements AutoCloseable {

    public enum DisplayMode {
        ENGLISH_ONLY,
        CHINESE_ONLY,
        BILINGUAL,
        OFF
    }

    private final SubtitleOverlayRenderer renderer;

    private final SharedPreferences displayPreferences;

    private final SharedPreferences.OnSharedPreferenceChangeListener
            displayModeListener;

    private boolean closed;

    private String activeSessionId;
    private long activeGeneration = -1L;

    private DisplayMode displayMode = DisplayMode.BILINGUAL;

    private SubtitleRecord currentRecord;

    public SubtitleDisplayController(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        Context applicationContext =
                context.getApplicationContext();

        renderer = new SubtitleOverlayRenderer(applicationContext);

        displayPreferences =
                SubtitleDisplayPreferences.getPreferences(
                        applicationContext
                );

        displayMode =
                SubtitleDisplayPreferences.read(displayPreferences);

        displayModeListener = (preferences, key) -> {

            if (!SubtitleDisplayPreferences.KEY_DISPLAY_MODE.equals(key)) {
                return;
            }

            synchronized (SubtitleDisplayController.this) {

                if (closed) {
                    return;
                }

                DisplayMode updatedMode =
                        SubtitleDisplayPreferences.read(preferences);

                if (displayMode == updatedMode) {
                    return;
                }

                displayMode = updatedMode;

                if (displayMode == DisplayMode.OFF) {
                    renderer.hide();
                    return;
                }

                if (currentRecord != null) {
                    render(currentRecord);
                }
            }
        };

        displayPreferences.registerOnSharedPreferenceChangeListener(
                displayModeListener
        );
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

        currentRecord = null;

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

        currentRecord = null;

        renderer.hide();
    }

    /**
     * 修改显示模式并持久化。
     *
     * 模式变化不修改字幕记录。
     * 从 OFF 恢复时重新显示当前记录。
     */
    public synchronized void setDisplayMode(
            DisplayMode mode) {

        ensureOpen();

        if (mode == null) {
            throw new IllegalArgumentException("mode");
        }

        boolean changed = displayMode != mode;

        displayMode = mode;

        if (mode == DisplayMode.OFF) {
            renderer.hide();
        } else if (currentRecord != null) {
            render(currentRecord);
        }

        if (changed) {
            displayPreferences.edit()
                    .putString(
                            SubtitleDisplayPreferences.KEY_DISPLAY_MODE,
                            mode.name()
                    )
                    .apply();
        }
    }

    public synchronized DisplayMode getDisplayMode() {
        return displayMode;
    }

    /**
     * 接收一条已经由 SubtitleRecordManager 接受的当前识别记录。
     *
     * 只有这个入口允许切换当前显示字幕身份。
     *
     * 调用方必须保证该记录确实是当前识别流程接受的新记录，
     * 不能把异步翻译结果或历史记录传入此入口。
     */
    public synchronized boolean acceptCurrentRecord(
            SubtitleRecord record) {

        if (!isValidRecord(record)) {
            return false;
        }

        currentRecord = record;

        render(record);

        return true;
    }

    /**
     * 更新当前屏幕正在显示的字幕记录。
     *
     * 用于：
     * 1. 当前字幕的英文文本修订；
     * 2. 当前字幕的中文翻译结果；
     * 3. 当前字幕的时间轴信息更新。
     *
     * 不允许通过此入口切换到另一条字幕。
     * 因此旧字幕迟到的翻译结果不能重新抢占屏幕。
     */
    public synchronized boolean updateCurrentRecord(
            SubtitleRecord record) {

        if (!isValidRecord(record)) {
            return false;
        }

        if (currentRecord == null
                || !currentRecord.subtitleId.equals(record.subtitleId)) {
            return false;
        }

        if (record.subtitleVersion
                < currentRecord.subtitleVersion) {
            return false;
        }

        currentRecord = record;

        render(record);

        return true;
    }

    /**
     * 检查记录是否属于当前有效会话，
     * 并且包含可显示的英文文本。
     */
    private boolean isValidRecord(SubtitleRecord record) {

        if (closed || record == null) {
            return false;
        }

        if (activeSessionId == null
                || !activeSessionId.equals(record.sessionId)
                || activeGeneration != record.generation) {
            return false;
        }

        return record.subtitleId != null
                && record.englishText != null
                && record.englishText.trim().length() > 0;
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

        displayPreferences.unregisterOnSharedPreferenceChangeListener(
                displayModeListener
        );

        activeSessionId = null;
        activeGeneration = -1L;

        currentRecord = null;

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
