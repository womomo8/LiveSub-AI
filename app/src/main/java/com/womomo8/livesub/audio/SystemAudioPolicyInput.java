
package com.womomo8.livesub.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.os.Looper;
import android.os.SystemClock;

import com.womomo8.livesub.core.AudioSession;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android 9 REMOTE_SUBMIX adapter based on the separately device-tested diagnostic path. */
public final class SystemAudioPolicyInput implements AudioInput {
    private static final int SAMPLE_RATE = 48000;
    private static final int READ_SHORTS = 4096;

    private final Context context;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile AudioRecord record;
    private volatile Object policy;
    private volatile Thread worker;
    private volatile Listener listener;
    private volatile AudioSession session;

    // Supplied by LiveSubAudioService; this class never generates timeline IDs.
    private volatile String timelineSegmentId;

    private long sequence;
    private long nextSourceSampleFrameIndex;

    public SystemAudioPolicyInput(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public synchronized void start(
            AudioSession newSession,
            String newTimelineSegmentId,
            Listener newListener) throws Exception {

        if (running.get() || worker != null) return;

        if (newSession == null
                || newTimelineSegmentId == null
                || newTimelineSegmentId.isEmpty()
                || newListener == null) {
            throw new IllegalArgumentException("Invalid audio input start arguments");
        }

        session = newSession;
        timelineSegmentId = newTimelineSegmentId;
        listener = newListener;
        sequence = 0L;
        nextSourceSampleFrameIndex = 0L;

        Object createdPolicy = null;
        AudioRecord createdRecord = null;
        boolean registered = false;
        AudioManager manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (manager == null) throw new IllegalStateException("AudioManager unavailable");

        try {
            Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
            Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
            Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
            Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
            Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
            Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");

            Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();
            AudioAttributes media = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).build();
            int matchUsage = staticInt(ruleClass, "RULE_MATCH_ATTRIBUTE_USAGE");
            ruleBuilderClass.getMethod("addRule", AudioAttributes.class, int.class)
                    .invoke(ruleBuilder, media, matchUsage);
            Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);

            Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
            AudioFormat format = new AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
            int loopback = staticInt(mixClass, "ROUTE_FLAG_LOOP_BACK");
            mixBuilderClass.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, format);
            mixBuilderClass.getMethod("setRouteFlags", int.class).invoke(mixBuilder, loopback);
            Object mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);

            Object policyBuilder = policyBuilderClass.getConstructor(Context.class).newInstance(context);
            policyBuilderClass.getMethod("setLooper", Looper.class)
                    .invoke(policyBuilder, Looper.getMainLooper());
            policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
            createdPolicy = policyBuilderClass.getMethod("build").invoke(policyBuilder);

            Object status = AudioManager.class.getMethod("registerAudioPolicy", policyClass)
                    .invoke(manager, createdPolicy);
            if (!(status instanceof Integer) || ((Integer) status).intValue() != 0) {
                throw new IllegalStateException("registerAudioPolicy failed: " + status);
            }
            registered = true;

            createdRecord = (AudioRecord) policyClass
                    .getMethod("createAudioRecordSink", mixClass).invoke(createdPolicy, mix);
            if (createdRecord == null || createdRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioRecord sink not initialized");
            }
            createdRecord.startRecording();
            if (createdRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IllegalStateException("AudioRecord did not enter RECORDING");
            }

            // Publish resources only after the entire input chain is initialized.
            policy = createdPolicy;
            record = createdRecord;
            running.set(true);
            worker = new Thread(this::readLoop, "LiveSub-SystemAudio");
            worker.start();
        } catch (Throwable failure) {
            if (createdRecord != null) {
                try {
                    if (createdRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        createdRecord.stop();
                    }
                } catch (Throwable ignored) { }
                try { createdRecord.release(); } catch (Throwable ignored) { }
            }
            if (registered && createdPolicy != null) {
                unregister(manager, createdPolicy);
            }
            policy = null;
            record = null;
            running.set(false);
            worker = null;
            if (failure instanceof Exception) throw (Exception) failure;
            throw new RuntimeException(failure);
        }
    }

    private void readLoop() {
        short[] buffer = new short[READ_SHORTS];
        try {
            while (running.get()) {
                AudioRecord active = record;
                if (active == null) break;

                int count = active.read(
                        buffer,
                        0,
                        buffer.length,
                        AudioRecord.READ_NON_BLOCKING
                );

                if (count > 0) {
                    // Capture the monotonic clock immediately after read() returns.
                    // Do this before PCM validation and copying so those operations
                    // do not shift the estimated audio block start time.
                    long readCompletedTimeUs =
                            SystemClock.elapsedRealtimeNanos() / 1000L;

                    if ((count % 2) != 0) {
                        throw new IllegalStateException(
                                "Incomplete stereo PCM sample frame: " + count);
                    }

                    short[] pcm = Arrays.copyOf(buffer, count);
                    int sampleCount = count / 2;
                    long sourceSampleFrameIndex = nextSourceSampleFrameIndex;

                    Listener target = listener;
                    AudioSession activeSession = session;
                    String activeTimelineSegmentId = timelineSegmentId;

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
                    try { Thread.sleep(10L); }
                    catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                } else if (running.get()) {
                    throw new IllegalStateException("AudioRecord.read error: " + count);
                }
            }
        } catch (Throwable error) {
            Listener target = listener;
            if (target != null) target.onError("audio-read", error);
        } finally {
            running.set(false);
            releaseResources();
            Listener target = listener;
            AudioSession ended = session;
            if (target != null) target.onStopped(ended);
        }
    }

    @Override
    public synchronized void stop() {
        running.set(false);
        AudioRecord active = record;
        if (active != null) {
            try {
                if (active.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) active.stop();
            } catch (Throwable ignored) { }
        }
        Thread t = worker;
        if (t != null && t != Thread.currentThread()) t.interrupt();
    }

    @Override
    public boolean isRunning() { return running.get(); }

    private synchronized void releaseResources() {
        AudioRecord activeRecord = record;
        record = null;
        if (activeRecord != null) {
            try { activeRecord.release(); } catch (Throwable ignored) { }
        }
        Object activePolicy = policy;
        policy = null;
        if (activePolicy != null) {
            AudioManager manager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            unregister(manager, activePolicy);
        }
        worker = null;
    }

    private static void unregister(AudioManager manager, Object activePolicy) {
        if (manager == null || activePolicy == null) return;
        try {
            Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
            Method method = AudioManager.class.getMethod("unregisterAudioPolicyAsync", policyClass);
            method.invoke(manager, activePolicy);
        } catch (Throwable ignored) { }
    }

    private static int staticInt(Class<?> type, String fieldName) throws Exception {
        Field field = type.getField(fieldName);
        return field.getInt(null);
    }
}
