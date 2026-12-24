
package com.womomo8.livesub.translation;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LiveSub AI 的 VoxNexus 本地翻译引擎。
 *
 * 职责：
 * 1. 加载 LiveSub 自己的 JNI 共享库。
 * 2. 初始化本地 GGUF 翻译模型。
 * 3. 将翻译请求转交给 JNI。
 * 4. 支持翻译过程中的并发取消。
 * 5. 在翻译工作结束后释放 native 资源。
 *
 * 本类只负责引擎调用，不负责字幕记录、任务队列或字幕显示。
 */
public final class VoxNexusTranslationEngine
        implements TranslationCoordinator.Engine {

    private static final Object NATIVE_LOCK = new Object();

    private static volatile boolean nativeContextLoaded;

    private final AtomicBoolean closed =
            new AtomicBoolean(false);

    /*
     * Prevents the model file from being replaced
     * throughout this engine's native context lifetime.
     */
    private final VoxNexusModelManager.ModelUseLease modelUseLease;

    static {
        System.loadLibrary("livesub_voxnexus");
    }

    /**
     * 使用指定的本地模型文件初始化翻译引擎。
     *
     * modelPath 必须是应用可访问的真实文件路径，
     * 不能直接传入 content:// URI。
     *
     * 初始化前取得模型使用租约。
     * 只有 native 模型成功加载后，租约才交由实例持有。
     * 任意初始化失败都会释放租约。
     */
    public VoxNexusTranslationEngine(String modelPath)
            throws IOException {

        VoxNexusModelManager.ModelUseLease acquiredLease =
                VoxNexusModelManager.acquireModelUse();

        try {
            if (modelPath == null
                    || modelPath.trim().isEmpty()) {
                throw new IllegalArgumentException(
                        "VoxNexus 模型路径不能为空"
                );
            }

            File modelFile = new File(modelPath);

            if (!modelFile.isFile()) {
                throw new IOException(
                        "VoxNexus 模型文件不存在："
                                + modelPath
                );
            }

            if (!modelFile.canRead()) {
                throw new IOException(
                        "VoxNexus 模型文件不可读取："
                                + modelPath
                );
            }

            String absoluteModelPath =
                    modelFile.getCanonicalPath();

            synchronized (NATIVE_LOCK) {

                if (nativeContextLoaded) {
                    throw new IllegalStateException(
                            "VoxNexus 翻译引擎已经初始化，"
                                    + "不能重复创建实例"
                    );
                }

                nativeLoad(absoluteModelPath);

                nativeContextLoaded = true;
            }

            /*
             * Only a successfully initialized engine
             * takes ownership of the model-use lease.
             */
            this.modelUseLease = acquiredLease;

        } catch (IOException error) {
            acquiredLease.close();
            throw error;

        } catch (RuntimeException error) {
            acquiredLease.close();
            throw error;

        } catch (Error error) {
            acquiredLease.close();
            throw error;
        }
    }

    @Override
    public String translate(
            String sourceText,
            String sourceLanguage,
            String targetLanguage) {

        if (closed.get()) {
            throw new IllegalStateException(
                    "VoxNexus 翻译引擎已经关闭"
            );
        }

        if (sourceText == null
                || sourceText.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    "待翻译文本不能为空"
            );
        }

        if (sourceLanguage == null
                || sourceLanguage.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    "源语言不能为空"
            );
        }

        if (targetLanguage == null
                || targetLanguage.trim().isEmpty()) {
            throw new IllegalArgumentException(
                    "目标语言不能为空"
            );
        }

        if (!nativeContextLoaded) {
            throw new IllegalStateException(
                    "VoxNexus 模型尚未加载"
            );
        }

        String translated = nativeTranslate(
                sourceText,
                sourceLanguage,
                targetLanguage
        );

        if (translated == null
                || translated.trim().isEmpty()) {
            throw new IllegalStateException(
                    "VoxNexus 返回了空译文"
            );
        }

        return translated;
    }

    /**
     * 请求取消正在执行的 native 翻译。
     *
     * 此方法允许从其他线程调用，
     * 不会等待翻译线程结束。
     */
    @Override
    public void cancel() {

        if (closed.get()) {
            return;
        }

        if (!nativeContextLoaded) {
            return;
        }

        nativeCancel();
    }

    /**
     * 释放本地模型和 native context。
     *
     * 调用方必须先确保翻译工作线程已经结束。
     * TranslationCoordinator 已负责这一生命周期约束。
     *
     * nativeClose 完成后才释放模型使用租约，
     * 避免模型文件在 native 资源仍使用时被替换。
     */
    @Override
    public void close() {

        if (!closed.compareAndSet(false, true)) {
            return;
        }

        try {
            synchronized (NATIVE_LOCK) {

                if (!nativeContextLoaded) {
                    return;
                }

                try {
                    nativeClose();
                } finally {
                    nativeContextLoaded = false;
                }
            }

        } finally {
            /*
             * Always release the model-use lease,
             * including when nativeClose throws.
             */
            modelUseLease.close();
        }
    }

    private static native void nativeLoad(
            String modelPath
    );

    private static native String nativeTranslate(
            String sourceText,
            String sourceLanguage,
            String targetLanguage
    );

    private static native void nativeCancel();

    private static native void nativeClose();
}
