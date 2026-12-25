
package com.womomo8.livesub.audio;

import android.content.Context;

import com.womomo8.livesub.core.AudioSession;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class DirectAudioInputClient {

    public interface Listener {
        void onError(String stage, Throwable error);
        void onFirstFrame(AudioSession session);
        void onStopped(AudioSession session);
    }

    private final Object lock = new Object();

    private final SystemAudioPolicyInput input;
    private final BoundedAudioFrameQueue frames;
    private final Listener listener;
    private final ExecutorService controlExecutor;

    private AudioSession activeSession;
    private String activeTimelineSegmentId;

    private boolean startRequested;
    private boolean stopRequested;
    private boolean firstFrameNotified;
    private boolean stoppedNotified;

    public DirectAudioInputClient(
            Context context,
            BoundedAudioFrameQueue frames,
            Listener listener) {

        if (context == null || frames == null || listener == null) {
            throw new IllegalArgumentException(
                    "Invalid audio input client arguments");
        }

        Context appContext = context.getApplicationContext();

        this.input = new SystemAudioPolicyInput(
                appContext != null ? appContext : context
        );

        this.frames = frames;
        this.listener = listener;

        this.controlExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "LiveSub-AudioInput-Control"
            );
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start(
            AudioSession session,
            String timelineSegmentId) {

        if (session == null
                || timelineSegmentId == null
                || timelineSegmentId.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    "Invalid audio session");
        }

        synchronized (lock) {
            if (startRequested || stopRequested || stoppedNotified) {
                return;
            }

            startRequested = true;
            activeSession = session;
            activeTimelineSegmentId = timelineSegmentId;
        }

        try {
            controlExecutor.execute(
                    () -> startInternal(session, timelineSegmentId)
            );
        } catch (RejectedExecutionException error) {
            reportError("audio-start-schedule", error);
            notifyStopped(session);
        }
    }

    private void startInternal(
            AudioSession session,
            String timelineSegmentId) {

        boolean cancelled;

        synchronized (lock) {
            cancelled = stopRequested || stoppedNotified;
        }

        if (cancelled) {
            notifyStopped(session);
            return;
        }

        try {
            input.start(
                    session,
                    timelineSegmentId,
                    new AudioInput.Listener() {

                        @Override
                        public void onFrame(AudioFrame frame) {
                            acceptFrame(frame);
                        }

                        @Override
                        public void onError(
                                String stage,
                                Throwable error) {
                            reportError(stage, error);
                        }

                        @Override
                        public void onStopped(AudioSession ended) {
                            notifyStopped(ended);
                        }
                    }
            );

        } catch (Throwable error) {
            reportError("audio-start", error);
            notifyStopped(session);
        }
    }

    private void acceptFrame(AudioFrame frame) {
        if (frame == null) {
            return;
        }

        boolean notifyFirstFrame = false;
        AudioSession firstFrameSession = null;

        String errorStage = null;
        Throwable frameError = null;

        synchronized (lock) {
            if (stopRequested || stoppedNotified || activeSession == null) {
                return;
            }

            if (!activeSession.sessionId.equals(frame.sessionId)
                    || activeSession.generation != frame.generation
                    || !"system-audio".equals(frame.sourceId)
                    || activeTimelineSegmentId == null
                    || !activeTimelineSegmentId.equals(
                            frame.timelineSegmentId)) {

                errorStage = "audio-frame-identity";
                frameError = new IllegalStateException(
                        "Audio frame identity does not match active session"
                );

            } else {
                try {
                    frames.offer(frame);

                    if (!firstFrameNotified) {
                        firstFrameNotified = true;
                        notifyFirstFrame = true;
                        firstFrameSession = activeSession;
                    }

                } catch (Throwable error) {
                    errorStage = "audio-frame-queue";
                    frameError = error;
                }
            }
        }

        if (frameError != null) {
            reportError(errorStage, frameError);
            return;
        }

        if (notifyFirstFrame && firstFrameSession != null) {
            try {
                listener.onFirstFrame(firstFrameSession);
            } catch (Throwable ignored) {
            }
        }
    }

    public void stop(String sessionId, long generation) {
        final AudioSession session;

        synchronized (lock) {
            session = activeSession;

            if (session == null
                    || !session.sessionId.equals(sessionId)
                    || session.generation != generation
                    || stopRequested
                    || stoppedNotified) {
                return;
            }

            stopRequested = true;
        }

        try {
            controlExecutor.execute(
                    () -> stopInternal(session)
            );
        } catch (RejectedExecutionException error) {
            reportError("audio-stop-schedule", error);
            notifyStopped(session);
        }
    }

    private void stopInternal(AudioSession session) {
        try {
            input.stop();
        } catch (Throwable error) {
            reportError("audio-stop", error);
            notifyStopped(session);
        }
    }

    public boolean isRunning() {
        synchronized (lock) {
            return !stopRequested
                    && !stoppedNotified
                    && input.isRunning();
        }
    }

    private void reportError(String stage, Throwable error) {
        try {
            listener.onError(stage, error);
        } catch (Throwable ignored) {
        }
    }

    private void notifyStopped(AudioSession session) {
        synchronized (lock) {
            if (stoppedNotified) {
                return;
            }

            stoppedNotified = true;
            stopRequested = true;
        }

        try {
            listener.onStopped(session);
        } catch (Throwable ignored) {
        } finally {
            controlExecutor.shutdown();
        }
    }
}
