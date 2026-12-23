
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

        if (modelDirectory == null || !modelDirectory.isDirectory()) {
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
                new OnlineTransducerModelConfig();

        transducer.setEncoder(encoder.getCanonicalPath());
        transducer.setDecoder(decoder.getCanonicalPath());
        transducer.setJoiner(joiner.getCanonicalPath());

        OnlineModelConfig model =
                new OnlineModelConfig();

        model.setTransducer(transducer);
        model.setTokens(tokens.getCanonicalPath());
        model.setModelType("zipformer");
        model.setProvider("cpu");

        // Conservative setting for the 2GB ARM32 TV box.
        model.setNumThreads(1);

        FeatureConfig feature = new FeatureConfig();
        feature.setSampleRate(16000);
        feature.setFeatureDim(80);
        feature.setDither(0.0f);

        OnlineRecognizerConfig config =
                new OnlineRecognizerConfig();

        config.setFeatConfig(feature);
        config.setModelConfig(model);
        config.setEnableEndpoint(true);
        config.setDecodingMethod("greedy_search");

        return config;
    }

    private static void requireFile(File file) throws Exception {
        if (!file.isFile() || !file.canRead()) {
            throw new IllegalArgumentException(
                    "Missing or unreadable model file: "
                            + file.getName());
        }
    }
}
