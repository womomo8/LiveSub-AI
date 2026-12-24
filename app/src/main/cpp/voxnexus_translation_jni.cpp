
#include <jni.h>

#include <cstdint>
#include <mutex>
#include <shared_mutex>
#include <string>
#include <vector>

#include "voxnexus-mt.h"

static voxnexus_mt_context* g_context = nullptr;
static std::shared_mutex g_context_mutex;

/*
 * Convert Java UTF-16 text to standard UTF-8.
 */
static std::string java_to_utf8(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }

    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }

    const jsize length = env->GetStringLength(value);
    std::string output;

    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];

        if (cp >= 0xD800 && cp <= 0xDBFF
                && i + 1 < length) {
            const uint32_t low = chars[i + 1];

            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000
                        + ((cp - 0xD800) << 10)
                        + (low - 0xDC00);
                ++i;
            } else {
                cp = 0xFFFD;
            }

        } else if (cp >= 0xD800 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }

        if (cp <= 0x7F) {
            output.push_back(static_cast<char>(cp));

        } else if (cp <= 0x7FF) {
            output.push_back(static_cast<char>(
                    0xC0 | (cp >> 6)));
            output.push_back(static_cast<char>(
                    0x80 | (cp & 0x3F)));

        } else if (cp <= 0xFFFF) {
            output.push_back(static_cast<char>(
                    0xE0 | (cp >> 12)));
            output.push_back(static_cast<char>(
                    0x80 | ((cp >> 6) & 0x3F)));
            output.push_back(static_cast<char>(
                    0x80 | (cp & 0x3F)));

        } else {
            output.push_back(static_cast<char>(
                    0xF0 | (cp >> 18)));
            output.push_back(static_cast<char>(
                    0x80 | ((cp >> 12) & 0x3F)));
            output.push_back(static_cast<char>(
                    0x80 | ((cp >> 6) & 0x3F)));
            output.push_back(static_cast<char>(
                    0x80 | (cp & 0x3F)));
        }
    }

    env->ReleaseStringChars(value, chars);
    return output;
}

/*
 * Convert standard UTF-8 to Java UTF-16.
 * Invalid sequences are replaced with U+FFFD.
 */
static jstring utf8_to_java(
        JNIEnv* env,
        const std::string& input) {

    std::vector<jchar> output;
    size_t i = 0;

    while (i < input.size()) {
        const unsigned char first =
                static_cast<unsigned char>(input[i]);

        uint32_t cp = 0xFFFD;
        size_t count = 1;

        if (first <= 0x7F) {
            cp = first;

        } else if (first >= 0xC2 && first <= 0xDF
                && i + 1 < input.size()) {
            const unsigned char b1 =
                    static_cast<unsigned char>(input[i + 1]);

            if ((b1 & 0xC0) == 0x80) {
                cp = ((first & 0x1F) << 6)
                        | (b1 & 0x3F);
                count = 2;
            }

        } else if (first >= 0xE0 && first <= 0xEF
                && i + 2 < input.size()) {
            const unsigned char b1 =
                    static_cast<unsigned char>(input[i + 1]);
            const unsigned char b2 =
                    static_cast<unsigned char>(input[i + 2]);

            if ((b1 & 0xC0) == 0x80
                    && (b2 & 0xC0) == 0x80
                    && !(first == 0xE0 && b1 < 0xA0)
                    && !(first == 0xED && b1 >= 0xA0)) {
                cp = ((first & 0x0F) << 12)
                        | ((b1 & 0x3F) << 6)
                        | (b2 & 0x3F);
                count = 3;
            }

        } else if (first >= 0xF0 && first <= 0xF4
                && i + 3 < input.size()) {
            const unsigned char b1 =
                    static_cast<unsigned char>(input[i + 1]);
            const unsigned char b2 =
                    static_cast<unsigned char>(input[i + 2]);
            const unsigned char b3 =
                    static_cast<unsigned char>(input[i + 3]);

            if ((b1 & 0xC0) == 0x80
                    && (b2 & 0xC0) == 0x80
                    && (b3 & 0xC0) == 0x80
                    && !(first == 0xF0 && b1 < 0x90)
                    && !(first == 0xF4 && b1 > 0x8F)) {
                cp = ((first & 0x07) << 18)
                        | ((b1 & 0x3F) << 12)
                        | ((b2 & 0x3F) << 6)
                        | (b3 & 0x3F);
                count = 4;
            }
        }

        i += count;

        if (cp <= 0xFFFF) {
            output.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;

            output.push_back(static_cast<jchar>(
                    0xD800 | (cp >> 10)));

            output.push_back(static_cast<jchar>(
                    0xDC00 | (cp & 0x3FF)));
        }
    }

    return env->NewString(
            output.empty() ? nullptr : output.data(),
            static_cast<jsize>(output.size())
    );
}

static void throw_engine_error(
        JNIEnv* env,
        const std::string& message) {

    jclass exceptionClass =
            env->FindClass("java/lang/IllegalStateException");

    if (exceptionClass != nullptr) {
        env->ThrowNew(exceptionClass, message.c_str());
        env->DeleteLocalRef(exceptionClass);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_womomo8_livesub_translation_VoxNexusTranslationEngine_nativeLoad(
        JNIEnv* env,
        jclass,
        jstring modelPath) {

    if (modelPath == nullptr) {
        throw_engine_error(env, "模型路径为空");
        return;
    }

    const std::string path = java_to_utf8(env, modelPath);

    if (path.empty()) {
        throw_engine_error(env, "模型路径无效");
        return;
    }

    std::unique_lock<std::shared_mutex> lock(g_context_mutex);

    if (g_context != nullptr) {
        voxnexus_mt_free(g_context);
        g_context = nullptr;
    }

    voxnexus_mt_set_log_level(VOXNEXUS_MT_LOG_ERROR);

    auto params = voxnexus_mt_default_params();

    // Keep the ARM32 / 2GB-device configuration
    // consistent with the existing VoxNexus application.
    params.n_threads = 0;
    params.n_threads_batch = 0;
    params.max_input_tokens = 256;
    params.max_output_tokens = 256;
    params.use_mmap = true;

    voxnexus_mt_context* createdContext = nullptr;

    const auto status = voxnexus_mt_init(
            path.c_str(),
            &params,
            &createdContext
    );

    if (status != VOXNEXUS_MT_OK) {
        const char* error = voxnexus_mt_last_error();

        std::string message =
                "VoxNexus 模型加载失败，错误代码："
                + std::to_string(static_cast<int>(status));

        if (error != nullptr && *error != '\0') {
            message += "；";
            message += error;
        }

        throw_engine_error(env, message);
        return;
    }

    g_context = createdContext;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_womomo8_livesub_translation_VoxNexusTranslationEngine_nativeTranslate(
        JNIEnv* env,
        jclass,
        jstring sourceText,
        jstring sourceLanguage,
        jstring targetLanguage) {

    if (sourceText == nullptr
            || sourceLanguage == nullptr
            || targetLanguage == nullptr) {
        throw_engine_error(env, "翻译输入参数为空");
        return nullptr;
    }

    const std::string text =
            java_to_utf8(env, sourceText);

    const std::string source =
            java_to_utf8(env, sourceLanguage);

    const std::string target =
            java_to_utf8(env, targetLanguage);

    if (text.empty()) {
        throw_engine_error(env, "待翻译文本为空");
        return nullptr;
    }

    std::shared_lock<std::shared_mutex> lock(g_context_mutex);

    if (g_context == nullptr) {
        throw_engine_error(env, "翻译模型尚未加载");
        return nullptr;
    }

    voxnexus_mt_result result{};

    const auto status = voxnexus_mt_translate(
            g_context,
            text.c_str(),
            source.c_str(),
            target.c_str(),
            &result
    );

    if (status != VOXNEXUS_MT_OK) {
        const char* error = voxnexus_mt_last_error();

        std::string message =
                "VoxNexus 翻译失败，错误代码："
                + std::to_string(static_cast<int>(status));

        if (error != nullptr && *error != '\0') {
            message += "；";
            message += error;
        }

        voxnexus_mt_result_free(&result);

        throw_engine_error(env, message);
        return nullptr;
    }

    std::string translated =
            result.text == nullptr ? "" : result.text;

    voxnexus_mt_result_free(&result);

    if (translated.empty()) {
        throw_engine_error(env, "翻译引擎返回空译文");
        return nullptr;
    }

    return utf8_to_java(env, translated);
}

extern "C" JNIEXPORT void JNICALL
Java_com_womomo8_livesub_translation_VoxNexusTranslationEngine_nativeCancel(
        JNIEnv*,
        jclass) {

    std::shared_lock<std::shared_mutex> lock(g_context_mutex);

    if (g_context != nullptr) {
        voxnexus_mt_cancel(g_context);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_womomo8_livesub_translation_VoxNexusTranslationEngine_nativeClose(
        JNIEnv*,
        jclass) {

    std::unique_lock<std::shared_mutex> lock(g_context_mutex);

    if (g_context != nullptr) {
        voxnexus_mt_free(g_context);
        g_context = nullptr;
    }
}
