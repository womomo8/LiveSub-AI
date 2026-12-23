package com.womomo8.livesub.audiopolicytest;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Diagnostic-only app. AudioPolicy classes are invoked reflectively so this project
 * can compile against the ordinary Android 9 SDK; the target ROM must expose the
 * Android 9 system APIs at runtime.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "LiveSubAPTest";
    private static final String PERM_MODIFY = "android.permission.MODIFY_AUDIO_ROUTING";
    private static final String PERM_CAPTURE = "android.permission.CAPTURE_AUDIO_OUTPUT";
    private static final String PERM_RECORD = "android.permission.RECORD_AUDIO";
    private static final int REQUEST_RECORD_AUDIO = 41028;
    private static final int SAMPLE_RATE = 48000;
    private static final int READ_SHORTS = 4096;

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView output;
    private Button startButton;
    private Button stopButton;
    private volatile boolean reading;
    private volatile AudioRecord record;
    private volatile Object policy;
    private volatile Object mix;
    private volatile AudioManager audioManager;
    private Thread captureThread;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        append("LiveSub AI / AudioPolicy 系统音频入口诊断工具\n");
        append("设备目标：Android 9 / API 28。此 APK 仅诊断，不属于正式字幕主程序。\n");
        append("请先在另一应用（例如 YouTube）播放声音，再点击“开始采集”。\n");
        append("Android 9 还会检查 RECORD_AUDIO 录音 AppOp；系统可能弹出权限确认。此测试通过 REMOTE_SUBMIX 取系统播放声，不读取物理麦克风。\n\n");
        reportInstallAndPermissions();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView heading = new TextView(this);
        heading.setText("LiveSub AudioPolicy Test");
        heading.setTextSize(22);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        TextView hint = new TextView(this);
        hint.setText("操作：先播放媒体声音，然后开始采集。程序只统计内存中的 PCM，不保存录音、不联网。\n");
        hint.setTextSize(14);
        root.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        startButton = new Button(this);
        startButton.setText("开始采集");
        stopButton = new Button(this);
        stopButton.setText("停止并释放");
        stopButton.setEnabled(false);
        buttons.addView(startButton, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(stopButton, new LinearLayout.LayoutParams(0, -2, 1));
        root.addView(buttons);

        output = new TextView(this);
        output.setTextSize(13);
        output.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(output);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startCapture(); }
        });
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopCapture("用户停止"); }
        });
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void reportInstallAndPermissions() {
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(getPackageName(), 0);
            append("包名：" + getPackageName() + "\n");
            append("APK 路径：" + info.sourceDir + "\n");
            append("是否位于 /system/priv-app：" +
                    (info.sourceDir != null && info.sourceDir.startsWith("/system/priv-app/")) + "\n");
            append("ApplicationInfo.FLAG_SYSTEM：" + ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) + "\n");
            append("ApplicationInfo.FLAG_PRIVILEGED：" +
                    ((info.flags & ApplicationInfo.FLAG_PRIVILEGED) != 0) + "\n");
        } catch (Exception e) {
            append("读取应用安装位置失败：" + describe(e) + "\n");
        }
        reportPermission(PERM_MODIFY, "MODIFY_AUDIO_ROUTING");
        reportPermission(PERM_CAPTURE, "CAPTURE_AUDIO_OUTPUT");
        reportPermission(PERM_RECORD, "RECORD_AUDIO（Android 9 REMOTE_SUBMIX AppOp）");
        append("\n");
    }

    private void reportPermission(String permission, String label) {
        int result = checkSelfPermission(permission);
        append(label + "：" + (result == PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED") +
                " (" + result + ")\n");
    }

    private void startCapture() {
        if (checkSelfPermission(PERM_RECORD) != PackageManager.PERMISSION_GRANTED) {
            append("缺少 RECORD_AUDIO 运行时授权。Android 9 的 REMOTE_SUBMIX 输入路径会检查录音 AppOp；现在请求系统授权。\n");
            requestPermissions(new String[] { PERM_RECORD }, REQUEST_RECORD_AUDIO);
            return;
        }
        if (reading || captureThread != null) {
            append("采集任务正在运行或清理中。\n");
            return;
        }
        startButton.setEnabled(false);
        stopButton.setEnabled(true);
        reading = true;
        captureThread = new Thread(new Runnable() {
            @Override public void run() { runCapture(); }
        }, "LiveSub-AudioPolicy-Capture");
        captureThread.start();
    }

    private void runCapture() {
        long totalSamples = 0;
        long nonZeroSamples = 0;
        long blocks = 0;
        double sumSquares = 0.0;
        int peak = 0;
        long lastReport = System.currentTimeMillis();
        try {
            logLine("开始创建 AudioPolicy。\n");
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audioManager == null) throw new IllegalStateException("AudioManager 不可用");

            Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
            Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
            Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");

            Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();
            android.media.AudioAttributes mediaAttributes = new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build();
            int matchUsage = staticInt(ruleClass, "RULE_MATCH_ATTRIBUTE_USAGE");
            ruleBuilderClass.getMethod("addRule", android.media.AudioAttributes.class, int.class)
                    .invoke(ruleBuilder, mediaAttributes, matchUsage);
            Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);
            logLine("AudioMixingRule：USAGE_MEDIA 已创建。\n");

            Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
            int loopback = staticInt(mixClass, "ROUTE_FLAG_LOOP_BACK");
            mixBuilderClass.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, format);
            mixBuilderClass.getMethod("setRouteFlags", int.class).invoke(mixBuilder, loopback);
            mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);
            logLine("AudioMix：48 kHz / PCM16 / stereo / LOOP_BACK 已创建。\n");

            Object policyBuilder = policyBuilderClass.getConstructor(android.content.Context.class)
                    .newInstance(this);
            policyBuilderClass.getMethod("setLooper", Looper.class).invoke(policyBuilder, Looper.getMainLooper());
            policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
            policy = policyBuilderClass.getMethod("build").invoke(policyBuilder);
            logLine("AudioPolicy 对象已创建。\n");

            Method register = AudioManager.class.getMethod("registerAudioPolicy", policyClass);
            Object status = register.invoke(audioManager, policy);
            logLine("registerAudioPolicy 返回值：" + status + "（0 通常表示 SUCCESS）。\n");
            if (!(status instanceof Integer) || ((Integer) status).intValue() != 0) {
                throw new IllegalStateException("AudioPolicy 注册失败，返回值=" + status);
            }

            record = (AudioRecord) policyClass.getMethod("createAudioRecordSink", mixClass)
                    .invoke(policy, mix);
            if (record == null) throw new IllegalStateException("createAudioRecordSink 返回 null");
            logLine("AudioRecord state：" + record.getState() + "（1=INITIALIZED）。\n");
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioRecord 未初始化成功，state=" + record.getState());
            }
            record.startRecording();
            logLine("AudioRecord recordingState：" + record.getRecordingState() +
                    "（3=RECORDING）。开始读取 PCM。\n");
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("AudioRecord 未进入 RECORDING 状态");
            }

            short[] buffer = new short[READ_SHORTS];
            while (reading) {
                int count = record.read(buffer, 0, buffer.length);
                if (count > 0) {
                    blocks++;
                    for (int i = 0; i < count; i++) {
                        int sample = buffer[i];
                        int abs = Math.abs(sample);
                        if (abs > peak) peak = abs;
                        if (sample != 0) nonZeroSamples++;
                        sumSquares += (double) sample * (double) sample;
                    }
                    totalSamples += count;
                    long now = System.currentTimeMillis();
                    if (now - lastReport >= 2000) {
                        final long s = totalSamples;
                        final long nz = nonZeroSamples;
                        final long b = blocks;
                        final int p = peak;
                        final double rms = Math.sqrt(sumSquares / Math.max(1L, totalSamples));
                        final double ratio = 100.0 * nz / Math.max(1L, totalSamples);
                        logLine(String.format(Locale.US,
                                "PCM统计：blocks=%d samples=%d nonZero=%.2f%% RMS=%.1f peak=%d\n",
                                b, s, ratio, rms, p));
                        lastReport = now;
                    }
                } else if (count == AudioRecord.ERROR_INVALID_OPERATION ||
                        count == AudioRecord.ERROR_BAD_VALUE || count == AudioRecord.ERROR_DEAD_OBJECT) {
                    throw new IllegalStateException("AudioRecord.read 错误码=" + count);
                } else {
                    Thread.sleep(30L);
                }
            }
            final double rms = Math.sqrt(sumSquares / Math.max(1L, totalSamples));
            final double ratio = 100.0 * nonZeroSamples / Math.max(1L, totalSamples);
            logLine(String.format(Locale.US,
                    "采集结束：blocks=%d samples=%d nonZero=%.2f%% RMS=%.1f peak=%d\n",
                    blocks, totalSamples, ratio, rms, peak));
            if (totalSamples == 0) logLine("结果：没有读取到 PCM 样本。\n");
            else if (nonZeroSamples == 0) logLine("结果：PCM 全零。请确认媒体正在播放；若确认有声，说明系统路由/权限/ROM 音频策略仍未打通。\n");
            else logLine("结果：已读取到非零 PCM，系统音频 loopback 采集链路初步成功。\n");
        } catch (Throwable t) {
            logLine("失败阶段异常：" + describe(t) + "\n");
            Log.e(TAG, "AudioPolicy test failed", t);
        } finally {
            cleanup();
            reading = false;
            captureThread = null;
            main.post(new Runnable() {
                @Override public void run() {
                    startButton.setEnabled(true);
                    stopButton.setEnabled(false);
                }
            });
            logLine("诊断任务已结束，资源清理完成。\n");
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                append("RECORD_AUDIO 已授权。请确认另一应用仍在播放媒体，然后再次点击“开始采集”。\n");
                reportPermission(PERM_RECORD, "RECORD_AUDIO");
            } else {
                append("RECORD_AUDIO 未授权，Android 9 REMOTE_SUBMIX 采集测试无法继续。\n");
            }
        }
    }

    private static int staticInt(Class<?> type, String fieldName) throws Exception {
        Field field = type.getField(fieldName);
        return field.getInt(null);
    }

    private void stopCapture(String reason) {
        if (!reading && captureThread == null) return;
        append(reason + "：正在停止采集……\n");
        reading = false;
        // read() uses a small bounded buffer; let it return naturally, then cleanup()
        // stops/releases AudioRecord on the capture thread to avoid racing read().
        stopButton.setEnabled(false);
    }

    private void cleanup() {
        AudioRecord current = record;
        record = null;
        if (current != null) {
            try { if (current.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) current.stop(); }
            catch (Throwable t) { Log.w(TAG, "AudioRecord.stop", t); }
            try { current.release(); } catch (Throwable t) { Log.w(TAG, "AudioRecord.release", t); }
        }
        Object currentPolicy = policy;
        policy = null;
        if (currentPolicy != null && audioManager != null) {
            try {
                Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
                AudioManager.class.getMethod("unregisterAudioPolicy", policyClass)
                        .invoke(audioManager, currentPolicy);
                logLine("unregisterAudioPolicy：完成。\n");
            } catch (Throwable t) {
                logLine("unregisterAudioPolicy 失败：" + describe(t) + "\n");
                Log.e(TAG, "unregisterAudioPolicy failed", t);
            }
        }
        mix = null;
    }

    private String describe(Throwable throwable) {
        Throwable t = throwable;
        while ((t instanceof java.lang.reflect.InvocationTargetException) &&
                ((java.lang.reflect.InvocationTargetException) t).getTargetException() != null) {
            t = ((java.lang.reflect.InvocationTargetException) t).getTargetException();
        }
        String message = t.getMessage();
        return t.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private void logLine(final String line) {
        Log.d(TAG, line.trim());
        main.post(new Runnable() {
            @Override public void run() { append(line); }
        });
    }

    private void append(String line) {
        if (output != null) output.append(line);
    }

    @Override
    protected void onDestroy() {
        stopCapture("Activity 退出");
        super.onDestroy();
    }
}
