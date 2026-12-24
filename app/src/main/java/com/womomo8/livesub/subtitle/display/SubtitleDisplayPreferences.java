
package com.womomo8.livesub.subtitle.display;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * LiveSub AI 字幕显示模式的统一持久化入口。
 *
 * 显示模式只保存在应用配置中，不与字幕记录混在一起。
 */
public final class SubtitleDisplayPreferences {

    public static final String PREFERENCES_NAME =
            "livesub_display_settings";

    public static final String KEY_DISPLAY_MODE =
            "subtitle_display_mode";

    private SubtitleDisplayPreferences() {
    }

    public static SharedPreferences getPreferences(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        return context.getApplicationContext()
                .getSharedPreferences(
                        PREFERENCES_NAME,
                        Context.MODE_PRIVATE
                );
    }

    public static SubtitleDisplayController.DisplayMode read(
            Context context) {

        return read(getPreferences(context));
    }

    public static SubtitleDisplayController.DisplayMode read(
            SharedPreferences preferences) {

        if (preferences == null) {
            return SubtitleDisplayController.DisplayMode.BILINGUAL;
        }

        String value = preferences.getString(
                KEY_DISPLAY_MODE,
                SubtitleDisplayController.DisplayMode.BILINGUAL.name()
        );

        return parse(value);
    }

    public static SubtitleDisplayController.DisplayMode parse(
            String value) {

        if (value == null) {
            return SubtitleDisplayController.DisplayMode.BILINGUAL;
        }

        try {
            return SubtitleDisplayController.DisplayMode.valueOf(value);

        } catch (IllegalArgumentException error) {
            return SubtitleDisplayController.DisplayMode.BILINGUAL;
        }
    }

    public static void write(
            Context context,
            SubtitleDisplayController.DisplayMode mode) {

        if (mode == null) {
            throw new IllegalArgumentException("mode");
        }

        getPreferences(context)
                .edit()
                .putString(KEY_DISPLAY_MODE, mode.name())
                .apply();
    }
}
