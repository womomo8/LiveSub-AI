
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

    private static volatile String lastStage = STOPPED;
    private static volatile String lastMessage = "服务尚未启动";

    private LiveSubServiceStatus() {
        // Utility class.
    }

    public static String getLastStage() {
        return lastStage;
    }

    public static String getLastMessage() {
        return lastMessage;
    }

    /**
     * 发布应用内部状态，并保存最近一次状态，
     * 供稍后进入前台的主页读取。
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

        String safeMessage = message == null ? "" : message;

        lastMessage = safeMessage;
        lastStage = stage;

        Intent intent = new Intent(ACTION_STATUS);
        intent.setPackage(context.getPackageName());
        intent.putExtra(EXTRA_STAGE, stage);
        intent.putExtra(EXTRA_MESSAGE, safeMessage);

        context.sendBroadcast(intent);
    }
}
