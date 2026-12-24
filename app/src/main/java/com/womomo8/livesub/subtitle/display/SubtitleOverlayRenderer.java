
package com.womomo8.livesub.subtitle.display;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Objects;

/**
 * LiveSub AI 独立字幕悬浮输出。
 *
 * 只负责将上层提供的英文和中文文本绘制到屏幕。
 *
 * 不负责：
 * 1. ASR 识别；
 * 2. 翻译执行；
 * 3. 字幕记录和数据库；
 * 4. 时间轴计算；
 * 5. 字幕显示调度；
 * 6. 显示模式决策。
 *
 * 上层根据当前显示模式决定传入哪些文本：
 * - 仅英文：englishText 有值，chineseText 为 null；
 * - 仅中文：englishText 为 null，chineseText 有值；
 * - 双语：两者均有值；
 * - 关闭：调用 hide()。
 *
 * 所有 WindowManager 和 View 操作均在主线程执行。
 */
public final class SubtitleOverlayRenderer implements AutoCloseable {

    private static final String TAG = "SubtitleOverlay";

    private static final int ENGLISH_TEXT_SIZE_SP = 25;
    private static final int CHINESE_TEXT_SIZE_SP = 23;

    private static final int MAX_TEXT_LINES = 3;

    private static final int OVERLAY_BOTTOM_MARGIN_DP = 42;
    private static final int OVERLAY_HORIZONTAL_PADDING_DP = 18;
    private static final int OVERLAY_VERTICAL_PADDING_DP = 12;
    private static final int OVERLAY_CORNER_RADIUS_DP = 12;
    private static final int TEXT_LINE_SPACING_DP = 3;
    private static final int TEXT_MAX_WIDTH_MARGIN_DP = 48;

    private final Context context;
    private final WindowManager windowManager;
    private final Handler mainHandler;

    private volatile boolean closed;

    private LinearLayout rootView;
    private TextView englishTextView;
    private TextView chineseTextView;

    private WindowManager.LayoutParams windowParams;

    public SubtitleOverlayRenderer(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("context");
        }

        this.context = context.getApplicationContext();

        Object service = this.context.getSystemService(
                Context.WINDOW_SERVICE
        );

        if (!(service instanceof WindowManager)) {
            throw new IllegalStateException(
                    "WindowManager is unavailable"
            );
        }

        windowManager = (WindowManager) service;
        mainHandler = new Handler(Looper.getMainLooper());
    }

    /**
     * 检查系统悬浮窗授权。
     */
    public static boolean hasOverlayPermission(Context context) {
        return context != null
                && Settings.canDrawOverlays(context);
    }

    /**
     * 显示字幕。
     *
     * 两个文本参数由上层显示模式管理模块决定。
     *
     * 不在这里等待翻译，也不要求中文必须存在。
     */
    public void show(
            String englishText,
            String chineseText) {

        if (closed) {
            return;
        }

        final String english = normalize(englishText);
        final String chinese = normalize(chineseText);

        if (english == null && chinese == null) {
            hide();
            return;
        }

        mainHandler.post(() -> {
            if (closed) {
                return;
            }

            renderOnMainThread(english, chinese);
        });
    }

    /**
     * 隐藏悬浮字幕，但保留窗口对象以便后续复用。
     *
     * 不删除字幕记录，不影响 ASR 和翻译。
     */
    public void hide() {
        if (closed) {
            return;
        }

        mainHandler.post(() -> {
            if (closed) {
                return;
            }

            removeOverlay();
        });
    }

    /**
     * 释放悬浮窗口和内部 View。
     *
     * 关闭后不能再次使用此实例。
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }

        closed = true;

        mainHandler.post(() -> {
            removeOverlay();

            rootView = null;
            englishTextView = null;
            chineseTextView = null;
            windowParams = null;
        });
    }

    private void renderOnMainThread(
            String english,
            String chinese) {

        if (!Settings.canDrawOverlays(context)) {
            removeOverlay();
            return;
        }

        try {
            ensureViewsCreated();

            englishTextView.setText(english == null ? "" : english);
            englishTextView.setVisibility(
                    english == null ? View.GONE : View.VISIBLE
            );

            chineseTextView.setText(chinese == null ? "" : chinese);
            chineseTextView.setVisibility(
                    chinese == null ? View.GONE : View.VISIBLE
            );

            if (rootView.getParent() == null) {
                windowManager.addView(rootView, windowParams);
            } else {
                windowManager.updateViewLayout(
                        rootView,
                        windowParams
                );
            }

        } catch (RuntimeException error) {
            android.util.Log.w(
                    TAG,
                    "Unable to display subtitle overlay",
                    error
            );

            removeOverlay();
        }
    }

    private void ensureViewsCreated() {
        if (rootView != null) {
            return;
        }

        rootView = new LinearLayout(context);
        rootView.setOrientation(LinearLayout.VERTICAL);
        rootView.setGravity(Gravity.CENTER_HORIZONTAL);

        rootView.setPadding(
                dp(OVERLAY_HORIZONTAL_PADDING_DP),
                dp(OVERLAY_VERTICAL_PADDING_DP),
                dp(OVERLAY_HORIZONTAL_PADDING_DP),
                dp(OVERLAY_VERTICAL_PADDING_DP)
        );

        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(220, 0, 0, 0));
        background.setCornerRadius(
                dp(OVERLAY_CORNER_RADIUS_DP)
        );

        rootView.setBackground(background);

        rootView.setElevation(dp(4));

        int maxTextWidth = Math.max(
                dp(160),
                context.getResources()
                        .getDisplayMetrics().widthPixels
                        - dp(TEXT_MAX_WIDTH_MARGIN_DP)
        );

        englishTextView = createTextView(
                ENGLISH_TEXT_SIZE_SP,
                Typeface.BOLD,
                maxTextWidth
        );

        chineseTextView = createTextView(
                CHINESE_TEXT_SIZE_SP,
                Typeface.NORMAL,
                maxTextWidth
        );

        LinearLayout.LayoutParams englishParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                );

        englishParams.bottomMargin = dp(
                TEXT_LINE_SPACING_DP
        );

        rootView.addView(
                englishTextView,
                englishParams
        );

        LinearLayout.LayoutParams chineseParams =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                );

        rootView.addView(
                chineseTextView,
                chineseParams
        );

        windowParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
        );

        windowParams.gravity =
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;

        windowParams.y = dp(OVERLAY_BOTTOM_MARGIN_DP);

        windowParams.setTitle("LiveSub AI Subtitle");
    }

    private TextView createTextView(
            int textSizeSp,
            int typefaceStyle,
            int maxWidth) {

        TextView textView = new TextView(context);

        textView.setTextColor(Color.WHITE);

        textView.setTextSize(
                TypedValue.COMPLEX_UNIT_SP,
                textSizeSp
        );

        textView.setTypeface(
                Typeface.DEFAULT,
                typefaceStyle
        );

        textView.setGravity(Gravity.CENTER);
        textView.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);

        textView.setMaxWidth(maxWidth);
        textView.setMaxLines(MAX_TEXT_LINES);
        textView.setEllipsize(
                android.text.TextUtils.TruncateAt.END
        );

        textView.setLineSpacing(
                dp(TEXT_LINE_SPACING_DP),
                1.0f
        );

        textView.setIncludeFontPadding(false);

        textView.setFocusable(false);
        textView.setClickable(false);

        return textView;
    }

    private void removeOverlay() {
        if (rootView == null) {
            return;
        }

        if (rootView.getParent() != null) {
            try {
                windowManager.removeView(rootView);
            } catch (RuntimeException error) {
                android.util.Log.w(
                        TAG,
                        "Unable to remove subtitle overlay",
                        error
                );
            }
        }
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }

        String normalized = value.trim();

        return normalized.length() == 0
                ? null
                : normalized;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value,
                context.getResources().getDisplayMetrics()
        );
    }
}
