package com.womomo8.livesub.service;

import android.content.Context;
import android.content.Intent;

/**
 * LiveSub 后台服务与主页之间的内部状态通知契约。
 *
 * 只传递状态，不传递 PCM、模型数据或会话资源。
 */
public final class LiveSubServiceStatus {

    public static final String ACTION_STATUS =
            "com.womomo8.livesub.action.SERVICE_STATUS";

    public static final String EXTRA_STAGE =
            "com.womomo8.livesub.extra.STATUS_STAGE";

    public static final String EXTRA_MESSAGE =
            "com.womomo8.livesub.extra.STATUS_MESSAGE";

    public static final String ENGINE_INITIALIZING =
            "ENGINE_INITIALIZING";

    public static final String CAPTURE_CONNECTING =
            "CAPTURE_CONNECTING";

    public static final String CAPTURE_STARTED =
            "CAPTURE_STARTED";

    public static final String PCM_RECEIVED =
            "PCM_RECEIVED";

    public static final String CAPTURE_ERROR =
            "CAPTURE_ERROR";

    public static final String STOPPING =
            "STOPPING";

    public static final String STOPPED =
            "STOPPED";

    public static final String START_FAILED =
            "START_FAILED";

    private LiveSubServiceStatus() {
        // Utility class.
    }

    /**
     * 发布应用内部状态。
     *
     * setPackage() 限制广播接收范围，
     * 避免向其他应用暴露内部运行状态。
     */
    public static void publish(
            Context context,
            String stage,
            String message) {

        if (context == null
                || stage == null
                || stage.trim().isEmpty()) {
            return;
        }

        Intent intent = new Intent(ACTION_STATUS);

        intent.setPackage(context.getPackageName());

        intent.putExtra(EXTRA_STAGE, stage);
        intent.putExtra(
                EXTRA_MESSAGE,
                message == null ? "" : message
        );

        context.sendBroadcast(intent);
    }
}
