
package com.womomo8.livesub.audio;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.womomo8.livesub.core.AudioSession;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SystemAudioPolicyInput implements AudioInput {
    private static final String TAG = "LiveSub-AudioInput";

    private static final int SAMPLE_RATE = 48000;
    private static final int READ_SHORTS = 4096;

    private static final String PERMISSION_RECORD_AUDIO =
            "android.permission.RECORD_AUDIO";

    private static final String PERMISSION_CAPTURE_AUDIO_OUTPUT =
            "android.permission.CAPTURE_AUDIO_OUTPUT";

    private static final String PERMISSION_MODIFY_AUDIO_ROUTING =
            "android.permission.MODIFY_AUDIO_ROUTING";

    private static final int PRIVATE_FLAG_PRIVILEGED = 1 << 3;

    private final Context context;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile AudioRecord record;
    private volatile Object policy;
    private volatile Thread worker;
    private volatile Listener listener;
    private volatile AudioSession session;
    private volatile String timelineSegmentId;

    private long sequence;
    private long nextSourceSampleFrameIndex;

    public SystemAudioPolicyInput(Context context) {
        if (context == null) {
            throw new IllegalArgumentException("Context is required");
        }

        Context appContext = context.getApplicationContext();
        this.context = appContext != null ? appContext : context;
    }

    @Override
    public synchronized void start(
            AudioSession newSession,
            String newTimelineSegmentId,
            Listener newListener) throws Exception {

        if (running.get() || worker != null) {
            return;
        }

        if (newSession == null
                || newTimelineSegmentId == null
                || newTimelineSegmentId.isEmpty()
                || newListener == null) {
            throw new IllegalArgumentException(
                    "Invalid audio input start arguments");
        }

        session = newSession;
        timelineSegmentId = newTimelineSegmentId;
        listener = newListener;
        sequence = 0L;
        nextSourceSampleFrameIndex = 0L;

        logApplicationDiagnostics();

        Object createdPolicy = null;
        AudioRecord createdRecord = null;
        boolean registered = false;
        String stage = "audio-manager";

        AudioManager manager = (AudioManager) context.getSystemService(
                Context.AUDIO_SERVICE);

        if (manager == null) {
            throw new IllegalStateException("AudioManager unavailable");
        }

        try {
            stage = "audio-policy-class-loading";

            Class<?> ruleBuilderClass = Class.forName(
                    "android.media.audiopolicy.AudioMixingRule$Builder");
            Class<?> ruleClass = Class.forName(
                    "android.media.audiopolicy.AudioMixingRule");
            Class<?> mixBuilderClass = Class.forName(
                    "android.media.audiopolicy.AudioMix$Builder");
            Class<?> mixClass = Class.forName(
                    "android.media.audiopolicy.AudioMix");
            Class<?> policyBuilderClass = Class.forName(
                    "android.media.audiopolicy.AudioPolicy$Builder");
            Class<?> policyClass = Class.forName(
                    "android.media.audiopolicy.AudioPolicy");

            stage = "audio-mixing-rule";

            Object ruleBuilder = ruleBuilderClass
                    .getConstructor()
                    .newInstance();

            AudioAttributes media = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build();

            int matchUsage = staticInt(
                    ruleClass,
                    "RULE_MATCH_ATTRIBUTE_USAGE");

            ruleBuilderClass
                    .getMethod(
                            "addRule",
                            AudioAttributes.class,
                            int.class)
                    .invoke(ruleBuilder, media, matchUsage);

            Object rule = ruleBuilderClass
                    .getMethod("build")
                    .invoke(ruleBuilder);

            stage = "audio-mix";

            Object mixBuilder = mixBuilderClass
                    .getConstructor(ruleClass)
                    .newInstance(rule);

            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();

            int loopback = staticInt(
                    mixClass,
                    "ROUTE_FLAG_LOOP_BACK");

            mixBuilderClass
                    .getMethod("setFormat", AudioFormat.class)
                    .invoke(mixBuilder, format);

            mixBuilderClass
                    .getMethod("setRouteFlags", int.class)
                    .invoke(mixBuilder, loopback);

            Object mix = mixBuilderClass
                    .getMethod("build")
                    .invoke(mixBuilder);

            stage = "audio-policy-build";

            Object policyBuilder = policyBuilderClass
                    .getConstructor(Context.class)
                    .newInstance(context);

            policyBuilderClass
                    .getMethod("setLooper", Looper.class)
                    .invoke(policyBuilder, Looper.getMainLooper());

            policyBuilderClass
                    .getMethod("addMix", mixClass)
                    .invoke(policyBuilder, mix);

            createdPolicy = policyBuilderClass
                    .getMethod("build")
                    .invoke(policyBuilder);

            stage = "register-audio-policy";

            Log.i(TAG, "Registering AudioPolicy");

            Object status = AudioManager.class
                    .getMethod("registerAudioPolicy", policyClass)
                    .invoke(manager, createdPolicy);

            if (!(status instanceof Integer)
                    || ((Integer) status).intValue() != 0) {
                throw new IllegalStateException(
                        "registerAudioPolicy failed: " + status);
            }

            registered = true;

            Log.i(TAG, "AudioPolicy registered successfully");

            stage = "create-audio-record-sink";

            createdRecord = (AudioRecord) policyClass
                    .getMethod("createAudioRecordSink", mixClass)
                    .invoke(createdPolicy, mix);

            if (createdRecord == null
                    || createdRecord.getState()
                    != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException(
                        "AudioRecord sink not initialized");
            }

            stage = "start-audio-record";

            createdRecord.startRecording();

            if (createdRecord.getRecordingState()
                    != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException(
                        "AudioRecord did not enter RECORDING");
            }

            policy = createdPolicy;
            record = createdRecord;
            running.set(true);

            worker = new Thread(
                    this::readLoop,
                    "LiveSub-SystemAudio");

            worker.start();

            Log.i(TAG,
                    "System audio capture started: "
                            + "sampleRate=" + SAMPLE_RATE
                            + " channels=2 encoding=PCM16");

        } catch (Throwable failure) {
            Log.e(TAG,
                    "System audio capture initialization failed at stage="
                            + stage,
                    failure);

            if (createdRecord != null) {
                try {
                    if (createdRecord.getRecordingState()
                            == AudioRecord.RECORDSTATE_RECORDING) {
                        createdRecord.stop();
                    }
                } catch (Throwable cleanupError) {
                    Log.w(TAG,
                            "AudioRecord stop during rollback failed",
                            cleanupError);
                }

                try {
                    createdRecord.release();
                } catch (Throwable cleanupError) {
                    Log.w(TAG,
                            "AudioRecord release during rollback failed",
                            cleanupError);
                }
            }

            if (registered && createdPolicy != null) {
                unregister(manager, createdPolicy);
            }

            policy = null;
            record = null;
            running.set(false);
            worker = null;

            if (failure instanceof Exception) {
                throw (Exception) failure;
            }

            throw new RuntimeException(failure);
        }
    }

    private void logApplicationDiagnostics() {
        String packageName = context.getPackageName();

        try {
            PackageManager packageManager =
                    context.getPackageManager();

            ApplicationInfo info =
                    packageManager.getApplicationInfo(packageName, 0);

            boolean systemApp =
                    (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;

            boolean updatedSystemApp =
                    (info.flags
                            & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;

            String privilegedStatus = getPrivilegedFlagStatus(info);

            Log.i(TAG,
                    "Application identity:"
                            + " package=" + packageName
                            + " sourceDir=" + info.sourceDir
                            + " systemApp=" + systemApp
                            + " updatedSystemApp=" + updatedSystemApp
                            + " privileged=" + privilegedStatus);

            logPermissionStatus(
                    PERMISSION_RECORD_AUDIO);

            logPermissionStatus(
                    PERMISSION_CAPTURE_AUDIO_OUTPUT);

            logPermissionStatus(
                    PERMISSION_MODIFY_AUDIO_ROUTING);

        } catch (Throwable error) {
            Log.e(TAG,
                    "Unable to read application permission diagnostics",
                    error);
        }
    }

    private String getPrivilegedFlagStatus(ApplicationInfo info) {
        try {
            Field field = ApplicationInfo.class
                    .getDeclaredField("privateFlags");

            field.setAccessible(true);

            int privateFlags = field.getInt(info);

            boolean privileged =
                    (privateFlags & PRIVATE_FLAG_PRIVILEGED) != 0;

            return privileged
                    ? "YES"
                    : "NO";

        } catch (Throwable error) {
            return "UNKNOWN (" 
                    + error.getClass().getSimpleName()
                    + ")";
        }
    }

    private void logPermissionStatus(String permission) {
        int result = context.checkSelfPermission(permission);

        String status = result == PackageManager.PERMISSION_GRANTED
                ? "GRANTED"
                : "DENIED";

        Log.i(TAG,
                "Permission: "
                        + permission
                        + "="
                        + status);
    }

    private void readLoop() {
        short[] buffer = new short[READ_SHORTS];

        try {
            while (running.get()) {
                AudioRecord active = record;

                if (active == null) {
                    break;
                }

                int count = active.read(
                        buffer,
                        0,
                        buffer.length,
                        AudioRecord.READ_NON_BLOCKING
                );

                if (count > 0) {
                    long readCompletedTimeUs =
                            SystemClock.elapsedRealtimeNanos() / 1000L;

                    if ((count % 2) != 0) {
                        throw new IllegalStateException(
                                "Incomplete stereo PCM sample frame: "
                                        + count);
                    }

                    short[] pcm = Arrays.copyOf(buffer, count);

                    int sampleCount = count / 2;

                    long sourceSampleFrameIndex =
                            nextSourceSampleFrameIndex;

                    Listener target = listener;
                    AudioSession activeSession = session;
                    String activeTimelineSegmentId =
                            timelineSegmentId;

                    if (target != null
                            && activeSession != null
                            && activeTimelineSegmentId != null) {

                        target.onFrame(new AudioFrame(
                                activeSession.sessionId,
                                activeSession.generation,
                                "system-audio",
                                sequence++,
                                readCompletedTimeUs,
                                SAMPLE_RATE,
                                2,
                                AudioFormat.ENCODING_PCM_16BIT,
                                pcm,
                                sampleCount,
                                sourceSampleFrameIndex,
                                activeTimelineSegmentId,
                                false,
                                AudioFrame.DISCONTINUITY_REASON_NONE
                        ));
                    }

                    nextSourceSampleFrameIndex += sampleCount;

                } else if (count == 0) {
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                        break;
                    }

                } else if (running.get()) {
                    throw new IllegalStateException(
                            "AudioRecord.read error: " + count);
                }
            }

        } catch (Throwable error) {
            Listener target = listener;

            if (target != null) {
                target.onError("audio-read", error);
            }

        } finally {
            running.set(false);
            releaseResources();

            Listener target = listener;
            AudioSession ended = session;

            if (target != null) {
                target.onStopped(ended);
            }
        }
    }

    @Override
    public synchronized void stop() {
        running.set(false);

        AudioRecord active = record;

        if (active != null) {
            try {
                if (active.getRecordingState()
                        == AudioRecord.RECORDSTATE_RECORDING) {
                    active.stop();
                }
            } catch (Throwable error) {
                Log.w(TAG, "AudioRecord stop failed", error);
            }
        }

        Thread thread = worker;

        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    private synchronized void releaseResources() {
        AudioRecord activeRecord = record;
        record = null;

        if (activeRecord != null) {
            try {
                activeRecord.release();
            } catch (Throwable error) {
                Log.w(TAG, "AudioRecord release failed", error);
            }
        }

        Object activePolicy = policy;
        policy = null;

        if (activePolicy != null) {
            AudioManager manager = (AudioManager) context.getSystemService(
                    Context.AUDIO_SERVICE);

            unregister(manager, activePolicy);
        }

        worker = null;
    }

    private static void unregister(
            AudioManager manager,
            Object activePolicy) {

        if (manager == null || activePolicy == null) {
            return;
        }

        try {
            Class<?> policyClass = Class.forName(
                    "android.media.audiopolicy.AudioPolicy");

            Method method = AudioManager.class.getMethod(
                    "unregisterAudioPolicyAsync",
                    policyClass);

            method.invoke(manager, activePolicy);

        } catch (Throwable error) {
            Log.w(TAG, "AudioPolicy unregister failed", error);
        }
    }

    private static int staticInt(
            Class<?> type,
            String fieldName) throws Exception {

        Field field = type.getField(fieldName);
        return field.getInt(null);
    }
}
