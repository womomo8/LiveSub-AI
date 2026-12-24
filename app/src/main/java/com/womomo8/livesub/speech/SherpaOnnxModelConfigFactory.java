package com.womomo8.livesub.speech;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;

import java.io.File;

/**
 * Creates the sherpa-onnx v1.12.40 configuration
 * for the English streaming Zipformer 20M model.
 */
public final class SherpaOnnxModelConfigFactory {

    private SherpaOnnxModelConfigFactory() {
    }

    public static OnlineRecognizerConfig create(
            File modelDirectory) throws Exception {

        if (modelDirectory == null
                || !modelDirectory.isDirectory()) {
            throw new IllegalArgumentException(
                    "Model directory does not exist");
        }

        File encoder = new File(
                modelDirectory,
                "encoder-epoch-99-avg-1.int8.onnx");

        File decoder = new File(
                modelDirectory,
                "decoder-epoch-99-avg-1.onnx");

        File joiner = new File(
                modelDirectory,
                "joiner-epoch-99-avg-1.int8.onnx");

        File tokens = new File(
                modelDirectory,
                "tokens.txt");

        requireFile(encoder);
        requireFile(decoder);
        requireFile(joiner);
        requireFile(tokens);

        OnlineTransducerModelConfig transducer =
                OnlineTransducerModelConfig.builder()
                        .setEncoder(encoder.getCanonicalPath())
                        .setDecoder(decoder.getCanonicalPath())
                        .setJoiner(joiner.getCanonicalPath())
                        .build();

        OnlineModelConfig model =
                OnlineModelConfig.builder()
                        .setTransducer(transducer)
                        .setTokens(tokens.getCanonicalPath())
                        .setModelType("zipformer")
                        .setProvider("cpu")
                        .setNumThreads(1)
                        .setDebug(false)
                        .build();

        FeatureConfig feature =
                FeatureConfig.builder()
                        .setSampleRate(16000)
                        .setFeatureDim(80)
                        .setDither(0.0f)
                        .build();

        return OnlineRecognizerConfig.builder()
                .setFeatureConfig(feature)
                .setOnlineModelConfig(model)
                .setEnableEndpoint(true)
                .setDecodingMethod("greedy_search")
                .build();
    }

    private static void requireFile(File file) throws Exception {
        if (!file.isFile() || !file.canRead()) {
            throw new IllegalArgumentException(
                    "Missing or unreadable model file: "
                            + file.getName());
        }
    }
}
