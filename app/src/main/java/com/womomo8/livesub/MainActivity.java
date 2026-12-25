
package com.womomo8.livesub;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.womomo8.livesub.service.LiveSubAudioService;
import com.womomo8.livesub.service.LiveSubServiceStatus;
import com.womomo8.livesub.speech.SherpaOnnxModelManager;
import com.womomo8.livesub.subtitle.display.SubtitleDisplayController;
import com.womomo8.livesub.subtitle.display.SubtitleDisplayPreferences;
import com.womomo8.livesub.translation.VoxNexusModelManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private static final int REQUEST_RECORD_AUDIO = 2810;
    private static final int REQUEST_TRANSLATION_MODEL = 2811;
    private static final int REQUEST_ENGLISH_MODEL = 2812;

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
    private TextView serviceStatus;
    private TextView englishModelStatus;
    private TextView translationModelStatus;
    private TextView displayModeStatus;

    private Button startButton;
    private Button englishDownloadButton;
    private Button englishImportButton;
    private Button translationDownloadButton;
    private Button importModelButton;

    private boolean waitingForOverlayPermission;
    private boolean modelOperationInProgress;
    private boolean startCheckInProgress;
    private boolean serviceStatusReceiverRegistered;

    private final BroadcastReceiver serviceStatusReceiver =
            new BroadcastReceiver() {

        @Override
        public void onReceive(Context context, Intent intent) {

            if (intent == null
                    || !LiveSubServiceStatus.ACTION_STATUS.equals(
                            intent.getAction())) {
                return;
            }

            renderServiceStatus(
                    LiveSubServiceStatus.getLastSnapshot()
            );
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(24));

        scrollView.addView(root);

        TextView title = new TextView(this);
        title.setText("LiveSub AI");
        title.setTextSize(25);
        title.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(title);

        addSectionTitle(root, "字幕显示模式");

        displayModeStatus = new TextView(this);
        displayModeStatus.setTextSize(15);
        root.addView(displayModeStatus);

        addDisplayModeButton(
                root,
                "仅英文",
                SubtitleDisplayController.DisplayMode.ENGLISH_ONLY
        );

        addDisplayModeButton(
                root,
                "仅中文",
                SubtitleDisplayController.DisplayMode.CHINESE_ONLY
        );

        addDisplayModeButton(
                root,
                "中英双语",
                SubtitleDisplayController.DisplayMode.BILINGUAL
        );

        addDisplayModeButton(
                root,
                "关闭全部字幕",
                SubtitleDisplayController.DisplayMode.OFF
        );

        addSectionTitle(root, "英文语音识别模型");

        englishModelStatus = new TextView(this);
        englishModelStatus.setTextSize(15);
        englishModelStatus.setText("英文模型：正在检查");
        root.addView(englishModelStatus);

        englishDownloadButton = new Button(this);
        englishDownloadButton.setText("下载英文识别模型");
        root.addView(englishDownloadButton);

        englishImportButton = new Button(this);
        englishImportButton.setText("从本地导入英文识别模型");
        root.addView(englishImportButton);

        addSectionTitle(root, "中文翻译模型");

        translationModelStatus = new TextView(this);
        translationModelStatus.setTextSize(15);
        translationModelStatus.setText("中文模型：正在检查");
        root.addView(translationModelStatus);

        translationDownloadButton = new Button(this);
        translationDownloadButton.setText("下载中文翻译模型");
        root.addView(translationDownloadButton);

        importModelButton = new Button(this);
        importModelButton.setText("从本地导入中文翻译模型");
        root.addView(importModelButton);

        addSectionTitle(root, "字幕服务");

        startButton = new Button(this);
        startButton.setText("启动字幕服务");
        root.addView(startButton);

        Button stopButton = new Button(this);
        stopButton.setText("停止字幕服务");
        root.addView(stopButton);

        status = new TextView(this);
        status.setTextSize(15);
        status.setText("状态：待机");
        root.addView(status);

        addSectionTitle(root, "服务实时状态");

        serviceStatus = new TextView(this);
        serviceStatus.setTextSize(15);
        serviceStatus.setText("服务状态：服务尚未启动");
        root.addView(serviceStatus);

        setContentView(scrollView);

        englishDownloadButton.setOnClickListener(
                v -> downloadEnglishModel()
        );

        englishImportButton.setOnClickListener(
                v -> openEnglishModelPicker()
        );

        translationDownloadButton.setOnClickListener(
                v -> downloadTranslationModel()
        );

        importModelButton.setOnClickListener(
                v -> openTranslationModelPicker()
        );

        startButton.setOnClickListener(
                v -> requestAndStart()
        );

        stopButton.setOnClickListener(v -> {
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

        refreshDisplayModeStatus();
        refreshModelStatuses();
    }

    private void addSectionTitle(
            LinearLayout root,
            String titleText) {

        TextView title = new TextView(this);
        title.setText(titleText);
        title.setTextSize(18);
        title.setPadding(0, dp(18), 0, dp(6));
        root.addView(title);
    }

    private void addDisplayModeButton(
            LinearLayout root,
            String title,
            SubtitleDisplayController.DisplayMode mode) {

        Button button = new Button(this);
        button.setText(title);

        button.setOnClickListener(v -> {
            SubtitleDisplayPreferences.write(
                    getApplicationContext(),
                    mode
            );

            refreshDisplayModeStatus();

            status.setText(
                    "状态：字幕模式已切换为"
                            + getDisplayModeLabel(mode)
            );
        });

        root.addView(button);
    }

    private void refreshDisplayModeStatus() {

        if (displayModeStatus == null) {
            return;
        }

        SubtitleDisplayController.DisplayMode mode =
                SubtitleDisplayPreferences.read(
                        getApplicationContext()
                );

        displayModeStatus.setText(
                "当前模式：" + getDisplayModeLabel(mode)
        );
    }

    private String getDisplayModeLabel(
            SubtitleDisplayController.DisplayMode mode) {

        if (mode == null) {
            return "中英双语";
        }

        switch (mode) {
            case ENGLISH_ONLY:
                return "仅英文";

            case CHINESE_ONLY:
                return "仅中文";

            case BILINGUAL:
                return "中英双语";

            case OFF:
                return "关闭全部字幕";

            default:
                return "中英双语";
        }
    }

    private void setModelOperationState(boolean busy) {

        modelOperationInProgress = busy;

        englishDownloadButton.setEnabled(!busy);
        englishImportButton.setEnabled(!busy);
        translationDownloadButton.setEnabled(!busy);
        importModelButton.setEnabled(!busy);
        startButton.setEnabled(!busy);

        // 停止服务按钮始终保持可用。
    }

    private void refreshModelStatuses() {

        MODEL_EXECUTOR.execute(() -> {

            boolean englishValid =
                    SherpaOnnxModelManager.hasValidModel(
                            getApplicationContext()
                    );

            boolean translationValid =
                    VoxNexusModelManager.hasValidModel(
                            getApplicationContext()
                    );

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                englishModelStatus.setText(
                        englishValid
                                ? "英文模型：已安装，完整性检查通过"
                                : "英文模型：未安装或文件校验失败"
                );

                translationModelStatus.setText(
                        translationValid
                                ? "中文模型：已安装，GGUF 文件头检查通过"
                                : "中文模型：尚未安装（可选）"
                );
            });
        });
    }

    /**
     * 下载 Sherpa-ONNX 英文识别模型。
     */
    private void downloadEnglishModel() {

        if (modelOperationInProgress) {
            return;
        }

        setModelOperationState(true);

        englishModelStatus.setText(
                "英文模型：正在准备下载"
        );

        status.setText("状态：正在下载英文识别模型");

        MODEL_EXECUTOR.execute(() -> {

            File resultFile = null;
            Exception resultError = null;

            try {
                resultFile =
                        SherpaOnnxModelManager.download(
                                getApplicationContext(),
                                new SherpaOnnxModelManager.ProgressListener() {

                                    @Override
                                    public void onStatus(String message) {

                                        runOnUiThread(() -> {
                                            if (!isFinishing()
                                                    && !isDestroyed()) {

                                                englishModelStatus.setText(
                                                        "英文模型：" + message
                                                );
                                            }
                                        });
                                    }

                                    @Override
                                    public void onProgress(
                                            String fileName,
                                            int completedFiles,
                                            int totalFiles,
                                            long downloadedBytes,
                                            long totalBytes) {

                                        final String message;

                                        if (downloadedBytes > 0
                                                && totalBytes > 0) {

                                            int percent = (int) (
                                                    downloadedBytes
                                                            * 100L
                                                            / totalBytes
                                            );

                                            message =
                                                    "英文模型："
                                                            + (completedFiles + 1)
                                                            + "/"
                                                            + totalFiles
                                                            + "，"
                                                            + fileName
                                                            + "，"
                                                            + percent
                                                            + "%";

                                        } else if (downloadedBytes > 0) {

                                            message =
                                                    "英文模型："
                                                            + completedFiles
                                                            + "/"
                                                            + totalFiles
                                                            + "，正在完成 "
                                                            + fileName;

                                        } else {

                                            message =
                                                    "英文模型：正在下载 "
                                                            + fileName;
                                        }

                                        runOnUiThread(() -> {
                                            if (!isFinishing()
                                                    && !isDestroyed()) {

                                                englishModelStatus.setText(
                                                        message
                                                );
                                            }
                                        });
                                    }
                                }
                        );

            } catch (Exception error) {
                resultError = error;
            }

            final File installedFile = resultFile;
            final Exception downloadError = resultError;

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                setModelOperationState(false);

                if (downloadError != null) {

                    englishModelStatus.setText(
                            "英文模型下载失败："
                                    + getErrorMessage(downloadError)
                    );

                    status.setText("状态：英文模型下载失败");
                    return;
                }

                if (installedFile == null) {

                    englishModelStatus.setText(
                            "英文模型下载失败：没有返回安装目录"
                    );

                    return;
                }

                englishModelStatus.setText(
                        "英文模型：下载、校验和安装成功"
                );

                status.setText(
                        "状态：英文识别模型已准备"
                );
            });
        });
    }

    /**
     * 下载 VoxNexus GGUF 中文翻译模型。
     */
    private void downloadTranslationModel() {

        if (modelOperationInProgress) {
            return;
        }

        setModelOperationState(true);

        translationModelStatus.setText(
                "中文模型：正在连接下载服务器"
        );

        status.setText("状态：正在下载中文翻译模型");

        MODEL_EXECUTOR.execute(() -> {

            File resultFile = null;
            Exception resultError = null;

            try {
                resultFile =
                        VoxNexusModelManager.downloadModel(
                                getApplicationContext(),
                                new VoxNexusModelManager.DownloadListener() {

                                    @Override
                                    public void onStatus(String message) {

                                        runOnUiThread(() -> {
                                            if (!isFinishing()
                                                    && !isDestroyed()) {

                                                translationModelStatus.setText(
                                                        "中文模型：" + message
                                                );
                                            }
                                        });
                                    }

                                    @Override
                                    public void onProgress(
                                            long downloadedBytes,
                                            long totalBytes) {

                                        final String message;

                                        if (totalBytes > 0) {

                                            int percent = (int) (
                                                    downloadedBytes
                                                            * 100L
                                                            / totalBytes
                                            );

                                            message =
                                                    "中文模型：下载中 "
                                                            + percent
                                                            + "%";

                                        } else {

                                            message =
                                                    "中文模型：已下载 "
                                                            + formatBytes(
                                                                    downloadedBytes
                                                            );
                                        }

                                        runOnUiThread(() -> {
                                            if (!isFinishing()
                                                    && !isDestroyed()) {

                                                translationModelStatus.setText(
                                                        message
                                                );
                                            }
                                        });
                                    }
                                }
                        );

            } catch (Exception error) {
                resultError = error;
            }

            final File installedFile = resultFile;
            final Exception downloadError = resultError;

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                setModelOperationState(false);

                if (downloadError != null) {

                    translationModelStatus.setText(
                            "中文模型下载失败："
                                    + getErrorMessage(downloadError)
                    );

                    status.setText("状态：中文模型下载失败");
                    return;
                }

                if (installedFile == null) {

                    translationModelStatus.setText(
                            "中文模型下载失败：没有返回模型文件"
                    );

                    return;
                }

                translationModelStatus.setText(
                        "中文模型：下载、校验和安装成功"
                );

                status.setText(
                        "状态：中文翻译模型已准备"
                );
            });
        });
    }

    private String formatBytes(long bytes) {

        if (bytes < 1024L) {
            return bytes + " B";
        }

        if (bytes < 1024L * 1024L) {
            return String.format(
                    java.util.Locale.US,
                    "%.1f KB",
                    bytes / 1024.0
            );
        }

        return String.format(
                java.util.Locale.US,
                "%.1f MB",
                bytes / (1024.0 * 1024.0)
        );
    }

    private String getErrorMessage(Exception error) {

        String message = error.getMessage();

        if (message == null || message.trim().isEmpty()) {
            return error.getClass().getSimpleName();
        }

        return message;
    }

    /**
     * 打开文件选择器，一次选择四个英文模型文件。
     */
    private void openEnglishModelPicker() {

        if (modelOperationInProgress) {
            return;
        }

        Intent intent = new Intent(
                Intent.ACTION_OPEN_DOCUMENT
        );

        intent.addCategory(
                Intent.CATEGORY_OPENABLE
        );

        intent.setType("*/*");

        intent.putExtra(
                Intent.EXTRA_ALLOW_MULTIPLE,
                true
        );

        try {
            startActivityForResult(
                    intent,
                    REQUEST_ENGLISH_MODEL
            );

        } catch (Exception error) {

            englishModelStatus.setText(
                    "英文模型：无法打开系统文件选择器"
            );
        }
    }

    /**
     * 打开中文 GGUF 模型文件选择器。
     */
    private void openTranslationModelPicker() {

        if (modelOperationInProgress) {
            return;
        }

        Intent intent = new Intent(
                Intent.ACTION_OPEN_DOCUMENT
        );

        intent.addCategory(
                Intent.CATEGORY_OPENABLE
        );

        intent.setType("*/*");

        try {
            startActivityForResult(
                    intent,
                    REQUEST_TRANSLATION_MODEL
            );

        } catch (Exception error) {

            translationModelStatus.setText(
                    "中文模型：无法打开系统文件选择器"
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

        if (requestCode == REQUEST_ENGLISH_MODEL) {

            if (resultCode != RESULT_OK || data == null) {

                englishModelStatus.setText(
                        "英文模型：未选择文件"
                );

                return;
            }

            List<Uri> selectedUris = new ArrayList<>();

            ClipData clipData = data.getClipData();

            if (clipData != null) {

                for (int i = 0; i < clipData.getItemCount(); i++) {

                    Uri uri = clipData.getItemAt(i).getUri();

                    if (uri != null) {
                        selectedUris.add(uri);
                    }
                }

            } else if (data.getData() != null) {

                selectedUris.add(data.getData());
            }

            importEnglishModel(selectedUris);
            return;
        }

        if (requestCode != REQUEST_TRANSLATION_MODEL) {
            return;
        }

        if (resultCode != RESULT_OK
                || data == null
                || data.getData() == null) {

            translationModelStatus.setText(
                    "中文模型：未选择文件"
            );

            return;
        }

        importTranslationModel(data.getData());
    }

    /**
     * 导入四个 Sherpa-ONNX 英文模型文件。
     */
    private void importEnglishModel(List<Uri> sourceUris) {

        if (modelOperationInProgress) {
            return;
        }

        if (sourceUris == null || sourceUris.size() != 4) {

            englishModelStatus.setText(
                    "英文模型导入失败：必须选择四个文件"
            );

            status.setText("状态：英文模型文件数量不正确");
            return;
        }

        setModelOperationState(true);

        englishModelStatus.setText(
                "英文模型：正在导入并检查四个文件"
        );

        status.setText("状态：正在导入英文识别模型");

        MODEL_EXECUTOR.execute(() -> {

            File importedDirectory = null;
            Exception importError = null;

            try {
                importedDirectory =
                        SherpaOnnxModelManager.importFiles(
                                getApplicationContext(),
                                sourceUris
                        );

            } catch (Exception error) {
                importError = error;
            }

            final File resultDirectory = importedDirectory;
            final Exception resultError = importError;

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                setModelOperationState(false);

                if (resultError != null) {

                    englishModelStatus.setText(
                            "英文模型导入失败："
                                    + getErrorMessage(resultError)
                    );

                    status.setText("状态：英文模型导入失败");
                    return;
                }

                if (resultDirectory == null) {

                    englishModelStatus.setText(
                            "英文模型导入失败：没有返回安装目录"
                    );

                    return;
                }

                englishModelStatus.setText(
                        "英文模型：导入成功，完整性检查通过"
                );

                status.setText(
                        "状态：英文识别模型已准备"
                );
            });
        });
    }

    /**
     * 导入中文 GGUF 翻译模型。
     */
    private void importTranslationModel(Uri sourceUri) {

        if (modelOperationInProgress) {
            return;
        }

        setModelOperationState(true);

        translationModelStatus.setText(
                "中文模型：正在导入"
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

                setModelOperationState(false);

                if (resultError != null) {

                    translationModelStatus.setText(
                            "中文模型导入失败："
                                    + getErrorMessage(resultError)
                    );

                    status.setText("状态：中文模型导入失败");
                    return;
                }

                if (resultFile == null) {

                    translationModelStatus.setText(
                            "中文模型导入失败：没有返回模型文件"
                    );

                    return;
                }

                translationModelStatus.setText(
                        "中文模型：导入成功，GGUF 文件头检查通过"
                );

                status.setText("状态：中文模型已准备");
            });
        });
    }

    /**
     * 启动服务前，必须先在后台验证英文识别模型。
     * 中文翻译模型是可选项。
     */
    private void requestAndStart() {

        if (modelOperationInProgress || startCheckInProgress) {
            status.setText(
                    "状态：请等待当前模型操作或检查完成"
            );
            return;
        }

        startCheckInProgress = true;
        startButton.setEnabled(false);

        status.setText(
                "状态：正在检查英文识别模型"
        );

        MODEL_EXECUTOR.execute(() -> {

            boolean englishValid =
                    SherpaOnnxModelManager.hasValidModel(
                            getApplicationContext()
                    );

            boolean translationValid =
                    VoxNexusModelManager.hasValidModel(
                            getApplicationContext()
                    );

            runOnUiThread(() -> {

                if (isFinishing() || isDestroyed()) {
                    return;
                }

                startCheckInProgress = false;
                startButton.setEnabled(
                        !modelOperationInProgress
                );

                englishModelStatus.setText(
                        englishValid
                                ? "英文模型：完整性检查通过"
                                : "英文模型：缺失或校验失败"
                );

                translationModelStatus.setText(
                        translationValid
                                ? "中文模型：已安装"
                                : "中文模型：未安装（可选）"
                );

                if (!englishValid) {

                    status.setText(
                            "状态：缺少有效的英文识别模型，请先下载或导入"
                    );

                    return;
                }

                requestPermissionsAndStart();
            });
        });
    }

    private void requestPermissionsAndStart() {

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
    protected void onStart() {
        super.onStart();

        if (!serviceStatusReceiverRegistered) {
            registerReceiver(
                    serviceStatusReceiver,
                    new IntentFilter(
                            LiveSubServiceStatus.ACTION_STATUS
                    )
            );

            serviceStatusReceiverRegistered = true;
        }

        // 注册完成后读取最新快照，避免错过启动前发布的状态。
        renderServiceStatus(
                LiveSubServiceStatus.getLastSnapshot()
        );
    }

    @Override
    protected void onStop() {
        if (serviceStatusReceiverRegistered) {
            unregisterReceiver(serviceStatusReceiver);
            serviceStatusReceiverRegistered = false;
        }

        super.onStop();
    }

    private void renderServiceStatus(
            LiveSubServiceStatus.Snapshot snapshot) {

        if (serviceStatus == null || snapshot == null) {
            return;
        }

        String message = snapshot.message;

        if (message == null || message.trim().isEmpty()) {
            message = snapshot.stage;
        }

        serviceStatus.setText(
                "服务状态：" + message
                        + "\n状态阶段：" + snapshot.stage
        );
    }
    
    @Override
    protected void onResume() {

        super.onResume();

        refreshDisplayModeStatus();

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
