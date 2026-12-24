
package com.womomo8.livesub.audiopolicytest;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Diagnostic-only app.
 * AudioPolicy classes are invoked reflectively for Android 9.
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
    private final Object recordLock = new Object();

    private TextView output;
    private Button startButton;
    private Button stopButton;

    private volatile boolean reading;
    private volatile boolean destroyed;
    private volatile AudioRecord record;
    private volatile Object policy;
    private volatile Object mix;
    private volatile AudioManager audioManager;
    private volatile Thread captureThread;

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
            @Override
            public void onClick(View v) {
                startCapture();
            }
        });

        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopCapture("用户停止");
            }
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
            append("ApplicationInfo.FLAG_SYSTEM：" +
                    ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) + "\n");
            append("特权应用标志：普通 Android SDK 不公开此标志位，需在设备端验证。\n");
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
        append(label + "：" +
                (result == PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED") +
                " (" + result + ")\n");
    }

    private void startCapture() {
        if (destroyed) return;

        if (checkSelfPermission(PERM_RECORD) != PackageManager.PERMISSION_GRANTED) {
            append("缺少 RECORD_AUDIO 运行时授权。Android 9 的 REMOTE_SUBMIX 输入路径会检查录音 AppOp；现在请求系统授权。\n");
            requestPermissions(new String[]{PERM_RECORD}, REQUEST_RECORD_AUDIO);
            return;
        }

        if (reading || captureThread != null) {
            append("采集任务正在运行或清理中。\n");
            return;
        }

        reading = true;
        startButton.setEnabled(false);
        stopButton.setEnabled(true);

        captureThread = new Thread(new Runnable() {
            @Override
            public void run() {
                runCapture();
            }
        }, "LiveSub-AudioPolicy-Capture");

        captureThread.start();
    }

    private void checkRunning() throws InterruptedException {
        if (!reading) {
            throw new InterruptedException("收到停止请求，取消后续初始化");
        }
    }

    private void runCapture() {
        long totalSamples = 0;
        long totalFramesRead = 0;
        int pendingShorts = 0;
        long nonZeroSamples = 0;
        long blocks = 0;
        double sumSquares = 0.0;
        int peak = 0;

        TimestampProbeState timestampState = new TimestampProbeState();

        long lastReport = System.currentTimeMillis();

        try {
            checkRunning();
            logLine("开始创建 AudioPolicy。\n");

            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audioManager == null) {
                throw new IllegalStateException("AudioManager 不可用");
            }

            Class<?> ruleBuilderClass =
                    Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
            Class<?> ruleClass =
                    Class.forName("android.media.audiopolicy.AudioMixingRule");
            Class<?> mixBuilderClass =
                    Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Class<?> mixClass =
                    Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> policyBuilderClass =
                    Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Class<?> policyClass =
                    Class.forName("android.media.audiopolicy.AudioPolicy");

            checkRunning();

            Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();

            android.media.AudioAttributes mediaAttributes =
                    new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .build();

            int matchUsage = staticInt(ruleClass, "RULE_MATCH_ATTRIBUTE_USAGE");

            ruleBuilderClass.getMethod(
                    "addRule",
                    android.media.AudioAttributes.class,
                    int.class
            ).invoke(ruleBuilder, mediaAttributes, matchUsage);

            Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);
            logLine("AudioMixingRule：USAGE_MEDIA 已创建。\n");

            checkRunning();

            Object mixBuilder =
                    mixBuilderClass.getConstructor(ruleClass).newInstance(rule);

            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();

            int loopback = staticInt(mixClass, "ROUTE_FLAG_LOOP_BACK");

            mixBuilderClass.getMethod("setFormat", AudioFormat.class)
                    .invoke(mixBuilder, format);
            mixBuilderClass.getMethod("setRouteFlags", int.class)
                    .invoke(mixBuilder, loopback);

            mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);
            logLine("AudioMix：48 kHz / PCM16 / stereo / LOOP_BACK 已创建。\n");

            checkRunning();

            Object policyBuilder =
                    policyBuilderClass.getConstructor(android.content.Context.class)
                            .newInstance(this);

            policyBuilderClass.getMethod("setLooper", Looper.class)
                    .invoke(policyBuilder, Looper.getMainLooper());
            policyBuilderClass.getMethod("addMix", mixClass)
                    .invoke(policyBuilder, mix);

            policy = policyBuilderClass.getMethod("build").invoke(policyBuilder);
            logLine("AudioPolicy 对象已创建。\n");

            checkRunning();

            Method register =
                    AudioManager.class.getMethod("registerAudioPolicy", policyClass);

            Object status = register.invoke(audioManager, policy);

            logLine("registerAudioPolicy 返回值：" + status +
                    "（0 通常表示 SUCCESS）。\n");

            if (!(status instanceof Integer) ||
                    ((Integer) status).intValue() != 0) {
                throw new IllegalStateException("AudioPolicy 注册失败，返回值=" + status);
            }

            checkRunning();

            AudioRecord created = (AudioRecord) policyClass
                    .getMethod("createAudioRecordSink", mixClass)
                    .invoke(policy, mix);

            if (created == null) {
                throw new IllegalStateException("createAudioRecordSink 返回 null");
            }

            synchronized (recordLock) {
                if (!reading) {
                    created.release();
                    throw new InterruptedException("创建 AudioRecord 时收到停止请求");
                }

                record = created;

                logLine("AudioRecord state：" + created.getState() +
                        "（1=INITIALIZED）。\n");

                if (created.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IllegalStateException(
                            "AudioRecord 未初始化成功，state=" + created.getState());
                }

                if (!reading) {
                    throw new InterruptedException("启动录音前收到停止请求");
                }

                created.startRecording();

                logLine("AudioRecord recordingState：" +
                        created.getRecordingState() +
                        "（3=RECORDING）。开始读取 PCM。\n");

                if (created.getRecordingState() !=
                        AudioRecord.RECORDSTATE_RECORDING) {
                    throw new IllegalStateException(
                            "AudioRecord 未进入 RECORDING 状态");
                }
            }

            final AudioRecord activeRecord = created;
            short[] buffer = new short[READ_SHORTS];
            AudioTimestamp timestamp = new AudioTimestamp();

            while (reading) {
                int count = activeRecord.read(
                        buffer,
                        0,
                        buffer.length,
                        AudioRecord.READ_NON_BLOCKING
                );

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
                    long shortsWithCarry = (long) pendingShorts + count;
                    totalFramesRead += shortsWithCarry / 2L;
                    pendingShorts = (int) (shortsWithCarry % 2L);                                 

                    long now = System.currentTimeMillis();

                    if (now - lastReport >= 2000) {
                        final long s = totalSamples;
                        final long nz = nonZeroSamples;
                        final long b = blocks;
                        final int p = peak;

                        final double rms =
                                Math.sqrt(sumSquares / Math.max(1L, totalSamples));
                        final double ratio =
                                100.0 * nz / Math.max(1L, totalSamples);

                        logLine(String.format(
                                Locale.US,
                                "PCM统计：blocks=%d samples=%d nonZero=%.2f%% RMS=%.1f peak=%d\n",
                                b, s, ratio, rms, p
                        ));

                        logLine(probeAudioTimestamp(
                                activeRecord,
                                timestamp,
                                totalFramesRead,
                                timestampState
                        ));
                        
                        lastReport = now;
                    }
                } else if (count == 0) {
                    // 非阻塞模式暂时没有数据，短暂休眠后重新检查停止状态。
                    Thread.sleep(10L);
                } else {
                    if (!reading) break;

                    if (count == AudioRecord.ERROR_INVALID_OPERATION ||
                            count == AudioRecord.ERROR_BAD_VALUE ||
                            count == AudioRecord.ERROR_DEAD_OBJECT) {
                        throw new IllegalStateException(
                                "AudioRecord.read 错误码=" + count);
                    }

                    throw new IllegalStateException(
                            "AudioRecord.read 返回异常值=" + count);
                }
            }

            final double rms =
                    Math.sqrt(sumSquares / Math.max(1L, totalSamples));
            final double ratio =
                    100.0 * nonZeroSamples / Math.max(1L, totalSamples);

            logLine(String.format(
                    Locale.US,
                    "采集结束：blocks=%d samples=%d nonZero=%.2f%% RMS=%.1f peak=%d\n",
                    blocks, totalSamples, ratio, rms, peak
            ));

            logLine("AudioTimestamp汇总：" +
                    "calls=" + timestampState.calls +
                    " apiSuccesses=" + timestampState.apiSuccesses +
                    " validTimestamps=" + timestampState.validTimestampCount +
                    " apiFailures=" + timestampState.apiFailureCount +
                    " invalidFields=" + timestampState.invalidFieldCount +
                    " exceptions=" + timestampState.exceptionCount +
                    " framePositionRegressions=" +
                    timestampState.framePositionRegressionCount +
                    " nanoTimeRegressions=" +
                    timestampState.nanoTimeRegressionCount +
                    "\n");

            if (pendingShorts != 0) {
                logLine("注意：结束时存在未组成完整双声道帧的剩余采样数=" +
                        pendingShorts + "\n");
            }
            
            if (totalSamples == 0) {
                logLine("结果：没有读取到 PCM 样本。\n");
            } else if (nonZeroSamples == 0) {
                logLine("结果：PCM 全零。请确认媒体正在播放；若确认有声，说明系统路由/权限/ROM 音频策略仍未打通。\n");
            } else {
                logLine("结果：已读取到非零 PCM，系统音频 loopback 采集链路初步成功。\n");
            }

        } catch (InterruptedException e) {
            if (reading) {
                logLine("采集线程被中断：" + describe(e) + "\n");
            } else {
                logLine("已收到停止请求，正在结束采集。\n");
            }
        } catch (Throwable t) {
            if (reading) {
                logLine("失败阶段异常：" + describe(t) + "\n");
                Log.e(TAG, "AudioPolicy test failed", t);
            } else {
                logLine("停止过程中结束：" + describe(t) + "\n");
            }
        } finally {
            cleanup();

            reading = false;
            captureThread = null;

            if (!destroyed) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!destroyed) {
                            startButton.setEnabled(true);
                            stopButton.setEnabled(false);
                        }
                    }
                });
            }

            logLine("诊断任务已结束，资源清理完成。\n");
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            String[] permissions,
            int[] grantResults) {

        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.length > 0 &&
                    grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                append("RECORD_AUDIO 已授权。请确认另一应用仍在播放媒体，然后再次点击“开始采集”。\n");
                reportPermission(PERM_RECORD, "RECORD_AUDIO");
            } else {
                append("RECORD_AUDIO 未授权，Android 9 REMOTE_SUBMIX 采集测试无法继续。\n");
            }
        }
    }

    private static final class TimestampProbeState {
        long calls;
        long apiSuccesses;
        long validTimestampCount;
        long apiFailureCount;
        long invalidFieldCount;
        long exceptionCount;
        long framePositionRegressionCount;
        long nanoTimeRegressionCount;

        long previousFramePosition = -1L;
        long previousNanoTime = -1L;
        long previousReadFrames = -1L;
    }

    private String probeAudioTimestamp(
            AudioRecord activeRecord,
            AudioTimestamp timestamp,
            long totalFramesRead,
            TimestampProbeState state) {

        state.calls++;

        long callStartNanos = SystemClock.elapsedRealtimeNanos();

        final int status;

        try {
            status = activeRecord.getTimestamp(
                    timestamp,
                    AudioTimestamp.TIMEBASE_BOOTTIME
            );
        } catch (Throwable t) {
            state.exceptionCount++;

            return "AudioTimestamp读取异常（不影响PCM）：" +
                    describe(t) + "\n";
        }

        long callEndNanos = SystemClock.elapsedRealtimeNanos();
        long callCostUs =
                (callEndNanos - callStartNanos) / 1000L;

        if (status != AudioRecord.SUCCESS) {
            state.apiFailureCount++;

            return String.format(
                    Locale.US,
                    "AudioTimestamp不可用：status=%d calls=%d apiSuccesses=%d apiFailures=%d callCostUs=%d\n",
                    status,
                    state.calls,
                    state.apiSuccesses,
                    state.apiFailureCount,
                    callCostUs
            );
        }

        state.apiSuccesses++;

        if (timestamp.framePosition < 0 || timestamp.nanoTime <= 0) {
            state.invalidFieldCount++;

            return "AudioTimestamp API返回成功，但字段无效：" +
                    "framePosition=" + timestamp.framePosition +
                    " nanoTime=" + timestamp.nanoTime + "\n";
        }

        state.validTimestampCount++;

        long midpointNanos =
                callStartNanos + (callEndNanos - callStartNanos) / 2L;

        long timeOffsetUs =
                (timestamp.nanoTime - midpointNanos) / 1000L;

        long frameOffset =
                timestamp.framePosition - totalFramesRead;

        String trend;

        if (state.previousFramePosition < 0 ||
                state.previousNanoTime < 0) {

            trend = "FIRST";

        } else {
            long frameDelta =
                    timestamp.framePosition - state.previousFramePosition;

            long timeDeltaUs =
                    (timestamp.nanoTime - state.previousNanoTime) / 1000L;

            long readFrameDelta =
                    totalFramesRead - state.previousReadFrames;

            boolean framePositionMonotonic =
                    timestamp.framePosition >= state.previousFramePosition;

            boolean nanoTimeMonotonic =
                    timestamp.nanoTime >= state.previousNanoTime;

            if (!framePositionMonotonic) {
                state.framePositionRegressionCount++;
            }

            if (!nanoTimeMonotonic) {
                state.nanoTimeRegressionCount++;
            }

            trend = String.format(
                    Locale.US,
                    "frameDelta=%d timeDeltaUs=%d readFrameDelta=%d framePositionMonotonic=%s nanoTimeMonotonic=%s",
                    frameDelta,
                    timeDeltaUs,
                    readFrameDelta,
                    framePositionMonotonic,
                    nanoTimeMonotonic
            );
        }

        state.previousFramePosition = timestamp.framePosition;
        state.previousNanoTime = timestamp.nanoTime;
        state.previousReadFrames = totalFramesRead;

        return String.format(
                Locale.US,
                "AudioTimestamp诊断：framePosition=%d framesRead=%d frameOffset=%d timeOffsetVsCallMidpointUs=%d callCostUs=%d %s（诊断数据，不代表已验证硬件时间锚点）\n",
                timestamp.framePosition,
                totalFramesRead,
                frameOffset,
                timeOffsetUs,
                callCostUs,
                trend
        );
    }
    
    private static int staticInt(Class<?> type, String fieldName)
            throws Exception {
        Field field = type.getField(fieldName);
        return field.getInt(null);
    }

    private void stopCapture(String reason) {
        if (!reading && captureThread == null) return;

        append(reason + "：正在停止采集……\n");

        // 先改变状态，阻止后续初始化和读取循环继续。
        reading = false;

        // 立即禁用停止按钮，避免重复发起停止请求。
        if (stopButton != null) {
            stopButton.setEnabled(false);
        }

        // 只捕获本次采集的 AudioRecord，避免误停下一次采集。
        final AudioRecord target;

        synchronized (recordLock) {
            target = record;
        }

        if (target != null) {
            Thread stopThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    synchronized (recordLock) {
                        // 如果对象已被清理或替换，不再操作。
                        if (record != target) return;

                        try {
                            if (target.getRecordingState() ==
                                    AudioRecord.RECORDSTATE_RECORDING) {
                                target.stop();
                                logLine("AudioRecord.stop：停止请求已执行。\n");
                            }
                        } catch (Throwable t) {
                            logLine("AudioRecord.stop 失败：" +
                                    describe(t) + "\n");
                            Log.e(TAG, "AudioRecord.stop failed", t);
                        }
                    }
                }
            }, "LiveSub-AudioPolicy-Stop");

            stopThread.start();
        }
    }

    private void cleanup() {
        // AudioRecord 的最终释放只由采集线程负责。
        synchronized (recordLock) {
            AudioRecord current = record;
            record = null;

            if (current != null) {
                try {
                    if (current.getRecordingState() ==
                            AudioRecord.RECORDSTATE_RECORDING) {
                        current.stop();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "AudioRecord.stop during cleanup", t);
                }

                try {
                    current.release();
                    logLine("AudioRecord.release：资源已释放。\n");
                } catch (Throwable t) {
                    Log.w(TAG, "AudioRecord.release", t);
                    logLine("AudioRecord.release 失败：" +
                            describe(t) + "\n");
                }
            }
        }

        Object currentPolicy = policy;
        policy = null;

        if (currentPolicy != null && audioManager != null) {
            try {
                Class<?> policyClass =
                        Class.forName("android.media.audiopolicy.AudioPolicy");

                AudioManager.class
                        .getMethod("unregisterAudioPolicyAsync", policyClass)
                        .invoke(audioManager, currentPolicy);

                logLine("unregisterAudioPolicyAsync：调用完成。\n");
            } catch (Throwable t) {
                logLine("unregisterAudioPolicyAsync 调用失败：" +
                        describe(t) + "\n");
                Log.e(TAG, "unregisterAudioPolicyAsync failed", t);
            }
        }

        mix = null;
    }

    private String describe(Throwable throwable) {
        Throwable t = throwable;

        while (t instanceof java.lang.reflect.InvocationTargetException &&
                ((java.lang.reflect.InvocationTargetException) t)
                        .getTargetException() != null) {
            t = ((java.lang.reflect.InvocationTargetException) t)
                    .getTargetException();
        }

        String message = t.getMessage();

        return t.getClass().getSimpleName() +
                (message == null ? "" : ": " + message);
    }

    private void logLine(final String line) {
        Log.d(TAG, line.trim());

        if (destroyed) return;

        main.post(new Runnable() {
            @Override
            public void run() {
                if (!destroyed) {
                    append(line);
                }
            }
        });
    }

    private void append(String line) {
        if (output != null && !destroyed) {
            output.append(line);
        }
    }

    @Override
    protected void onDestroy() {
        stopCapture("Activity 退出");
        destroyed = true;
        super.onDestroy();
    }
}
