package com.womomo8.livesub;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.womomo8.livesub.service.LiveSubAudioService;
import com.womomo8.livesub.translation.VoxNexusModelManager;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private static final int REQUEST_RECORD_AUDIO = 2810;
    private static final int REQUEST_TRANSLATION_MODEL = 2811;

    /*
     * Model file operations must not run on the main thread.
     * A single worker also prevents overlapping UI-triggered
     * model checks and imports.
     */
    private static final ExecutorService MODEL_EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(
                        runnable,
                        "LiveSub-Model-IO"
                );
                thread.setDaemon(true);
                return thread;
            });

    private TextView status;
    private TextView modelStatus;

    private Button startButton;
    private Button importModelButton;

    private boolean waitingForOverlayPermission;
    private boolean modelImportInProgress;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(20));

        TextView title = new TextView(this);
        title.setText("LiveSub AI");
        title.setTextSize(25);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title);

        importModelButton = new Button(this);
        importModelButton.setText("导入翻译模型");
        root.addView(importModelButton);

        modelStatus = new TextView(this);
        modelStatus.setText("翻译模型：正在检查");
        modelStatus.setTextSize(15);
        root.addView(modelStatus);

        startButton = new Button(this);
        startButton.setText("启动字幕服务");
        root.addView(startButton);

        Button stop = new Button(this);
        stop.setText("停止字幕服务");
        root.addView(stop);

        status = new TextView(this);
        status.setText("状态：待机");
        status.setTextSize(15);
        root.addView(status);

        setContentView(root);

        importModelButton.setOnClickListener(
                v -> openTranslationModelPicker()
        );

        startButton.setOnClickListener(
                v -> requestAndStart()
        );

        stop.setOnClickListener(v -> {
            Intent intent = new Intent(
                    this,
                    LiveSubAudioService.class
            );

            intent.setAction(
                    LiveSubAudioService.ACTION_STOP
            );

            startService(intent);

            status.setText("状态：已请求停止");
        });

        refreshTranslationModelStatus();
    }

    /**
     * Opens Android's system document picker.
     *
     * No broad storage permission is required.
     */
    private void openTranslationModelPicker() {

        if (modelImportInProgress) {
            return;
        }

        Intent intent = new Intent(
                Intent.ACTION_OPEN_DOCUMENT
        );

        intent.addCategory(
                Intent.CATEGORY_OPENABLE
        );

        /*
         * Some document providers do not register GGUF
         * as a dedicated MIME type.
         *
         * The selected file is validated after import.
         */
        intent.setType("*/*");

        try {
            startActivityForResult(
                    intent,
                    REQUEST_TRANSLATION_MODEL
            );

        } catch (Exception error) {
            modelStatus.setText(
                    "翻译模型：无法打开系统文件选择器"
            );
        }
    }

    @Override
    protected void onActivityResult(
            int requestCode,
            int resultCode,
            Intent data) {

        super.onActivityResult(
                requestCode,
                resultCode,
                data
        );

        if (requestCode != REQUEST_TRANSLATION_MODEL) {
            return;
        }

        if (resultCode != RESULT_OK
                || data == null
                || data.getData() == null) {
            modelStatus.setText(
                    "翻译模型：未选择文件"
            );
            return;
        }

        importTranslationModel(data.getData());
    }

    /**
     * Imports the selected model on a worker thread.
     */
    private void importTranslationModel(Uri sourceUri) {

        if (modelImportInProgress) {
            return;
        }

        modelImportInProgress = true;

        importModelButton.setEnabled(false);
        startButton.setEnabled(false);

        modelStatus.setText(
                "翻译模型：正在导入，请勿关闭应用"
        );

        MODEL_EXECUTOR.execute(() -> {

            File importedFile = null;
            Exception importError = null;

            try {
                importedFile =
                        VoxNexusModelManager.importModel(
                                getApplicationContext(),
                                sourceUri
                        );

            } catch (Exception error) {
                importError = error;
            }

            final File resultFile = importedFile;
            final Exception resultError = importError;

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                modelImportInProgress = false;

                importModelButton.setEnabled(true);
                startButton.setEnabled(true);

                if (resultError != null) {

                    String message =
                            resultError.getMessage();

                    if (message == null
                            || message.trim().isEmpty()) {
                        message = resultError.getClass()
                                .getSimpleName();
                    }

                    modelStatus.setText(
                            "翻译模型导入失败：" + message
                    );

                    return;
                }

                if (resultFile == null) {
                    modelStatus.setText(
                            "翻译模型导入失败：没有返回模型文件"
                    );
                    return;
                }

                modelStatus.setText(
                        "翻译模型：已导入，GGUF 文件头检查通过"
                );

                status.setText(
                        "状态：翻译模型已准备"
                );
            });
        });
    }

    /**
     * Checks the installed model without blocking the UI.
     */
    private void refreshTranslationModelStatus() {

        MODEL_EXECUTOR.execute(() -> {

            boolean valid =
                    VoxNexusModelManager.hasValidModel(
                            getApplicationContext()
                    );

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                if (valid) {
                    modelStatus.setText(
                            "翻译模型：已存在，GGUF 文件头检查通过"
                    );
                } else {
                    modelStatus.setText(
                            "翻译模型：尚未导入或文件无效"
                    );
                }
            });
        });
    }

    private void requestAndStart() {

        if (modelImportInProgress) {
            status.setText(
                    "状态：请等待翻译模型导入完成"
            );
            return;
        }

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(
                        Manifest.permission.RECORD_AUDIO
                ) != PackageManager.PERMISSION_GRANTED) {

            requestPermissions(
                    new String[]{
                            Manifest.permission.RECORD_AUDIO
                    },
                    REQUEST_RECORD_AUDIO
            );

            return;
        }

        requestOverlayPermissionAndStart();
    }

    private void requestOverlayPermissionAndStart() {

        if (Build.VERSION.SDK_INT >= 23
                && !Settings.canDrawOverlays(this)) {

            waitingForOverlayPermission = true;

            status.setText(
                    "状态：需要允许 LiveSub AI 显示悬浮窗"
            );

            try {
                Intent intent = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse(
                                "package:" + getPackageName()
                        )
                );

                startActivity(intent);

            } catch (Exception error) {

                waitingForOverlayPermission = false;

                status.setText(
                        "状态：无法打开悬浮窗权限设置"
                );
            }

            return;
        }

        startAudioService();
    }

    @Override
    protected void onResume() {
        super.onResume();

        if (!waitingForOverlayPermission) {
            return;
        }

        waitingForOverlayPermission = false;

        if (Build.VERSION.SDK_INT < 23
                || Settings.canDrawOverlays(this)) {

            requestAndStart();

        } else {
            status.setText(
                    "状态：未获得悬浮窗权限，字幕无法覆盖其他应用"
            );
        }
    }

    private void startAudioService() {

        Intent intent = new Intent(
                this,
                LiveSubAudioService.class
        );

        intent.setAction(
                LiveSubAudioService.ACTION_START
        );

        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }

        status.setText("状态：已请求启动");
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults) {

        super.onRequestPermissionsResult(
                requestCode,
                permissions,
                grantResults
        );

        if (requestCode == REQUEST_RECORD_AUDIO) {

            if (grantResults.length > 0
                    && grantResults[0]
                    == PackageManager.PERMISSION_GRANTED) {

                requestOverlayPermissionAndStart();

            } else {
                status.setText(
                        "状态：未获得录音权限"
                );
            }
        }
    }

    private int dp(int value) {

        return (int) (
                value * getResources()
                        .getDisplayMetrics().density + 0.5f
        );
    }
}
