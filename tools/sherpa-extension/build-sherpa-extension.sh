#!/usr/bin/env bash
set -Eeuo pipefail

# LiveSub AI - Sherpa-ONNX v1.12.40 ARM32 扩展构建脚本
# 固定官方源码提交，精确修改 Java API 和 JNI，不再依赖 git apply。

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

SHERPA_VERSION="v1.12.40"
SHERPA_COMMIT="d795ccd164bd2360ffda6c3431b1316e2c898be2"
SHERPA_REPOSITORY="https://github.com/k2-fsa/sherpa-onnx.git"

SHERPA_DIR="$ROOT_DIR/build/sherpa-onnx-$SHERPA_VERSION"

JAVA_SOURCE_DIR="$SHERPA_DIR/sherpa-onnx/java-api/src/main/java"
JAVA_PACKAGE_SOURCE="$JAVA_SOURCE_DIR/com/k2fsa/sherpa/onnx"
JAVA_RESULT_FILE="$JAVA_PACKAGE_SOURCE/OnlineRecognizerResult.java"

JNI_SOURCE_FILE="$SHERPA_DIR/sherpa-onnx/jni/online-recognizer.cc"

JAVA_DEST_DIR="$ROOT_DIR/app/src/main/java/com/k2fsa/sherpa/onnx"
JNI_SOURCE_DIR="$SHERPA_DIR/build-android-armv7-eabi/install/lib"
JNI_DEST_DIR="$ROOT_DIR/app/src/main/jniLibs/armeabi-v7a"

log() {
    echo
    echo "[LiveSub Sherpa] $*"
}

fail() {
    echo
    echo "[LiveSub Sherpa] ERROR: $*" >&2
    exit 1
}

# 检查构建环境
command -v git >/dev/null 2>&1 || fail "未找到 git"
command -v cmake >/dev/null 2>&1 || fail "未找到 cmake"
command -v make >/dev/null 2>&1 || fail "未找到 make"
command -v python3 >/dev/null 2>&1 || fail "未找到 python3"

[ -n "${ANDROID_NDK:-}" ] || fail "ANDROID_NDK 环境变量未设置"
[ -d "$ANDROID_NDK" ] || fail "ANDROID_NDK 路径不存在：$ANDROID_NDK"

log "检查 Sherpa 官方源码"

mkdir -p "$ROOT_DIR/build"

if [ ! -d "$SHERPA_DIR/.git" ]; then
    rm -rf "$SHERPA_DIR"

    git clone \
        --depth 1 \
        --branch "$SHERPA_VERSION" \
        "$SHERPA_REPOSITORY" \
        "$SHERPA_DIR"
fi

ACTUAL_COMMIT="$(git -C "$SHERPA_DIR" rev-parse HEAD)"

[ "$ACTUAL_COMMIT" = "$SHERPA_COMMIT" ] \
    || fail "Sherpa 源码提交不匹配：$ACTUAL_COMMIT"

cd "$SHERPA_DIR"

log "检查并应用 start_time 扩展"

python3 - "$JAVA_RESULT_FILE" "$JNI_SOURCE_FILE" <<'PY'
import sys
from pathlib import Path

java_path = Path(sys.argv[1])
jni_path = Path(sys.argv[2])

def transform_file(path, replacements):
    if not path.is_file():
        raise RuntimeError(f"源码文件不存在：{path}")

    original = path.read_text(encoding="utf-8")
    updated = original

    for description, old, new in replacements:
        # 已经应用过的修改允许跳过，支持重复构建。
        if new in updated:
            continue

        count = updated.count(old)

        if count != 1:
            raise RuntimeError(
                f"{path.name}：{description}无法精确匹配，"
                f"旧内容出现次数={count}。未写入文件。"
            )

        updated = updated.replace(old, new, 1)

    return original, updated


java_replacements = [
    (
        "添加 startTime 字段",
        "    private final float[] ysProbs;\n",
        "    private final float[] ysProbs;\n"
        "    private final float startTime;\n",
    ),
    (
        "扩展构造函数参数",
        "    public OnlineRecognizerResult(String text, String[] tokens, float[] timestamps, float[] ysProbs) {\n",
        "    public OnlineRecognizerResult(String text, String[] tokens, float[] timestamps, float[] ysProbs, float startTime) {\n",
    ),
    (
        "保存 startTime",
        "        this.ysProbs = ysProbs;\n",
        "        this.ysProbs = ysProbs;\n"
        "        this.startTime = startTime;\n",
    ),
    (
        "添加 getStartTime 方法",
        "    public float[] getYsProbs() {\n"
        "        return ysProbs;\n"
        "    }\n",
        "    public float[] getYsProbs() {\n"
        "        return ysProbs;\n"
        "    }\n"
        "\n"
        "    public float getStartTime() {\n"
        "        return startTime;\n"
        "    }\n",
    ),
]

jni_replacements = [
    (
        "更新 JNI 构造函数描述",
        '  // Find the constructor: (String, String[], float[], float[])V\n',
        '  // Find the constructor: (String, String[], float[], float[], float)V\n',
    ),
    (
        "更新 JNI 构造函数签名",
        '      cls, "<init>", "(Ljava/lang/String;[Ljava/lang/String;[F[F)V");\n',
        '      cls, "<init>", "(Ljava/lang/String;[Ljava/lang/String;[F[FF)V");\n',
    ),
    (
        "传递 result.start_time",
        "  jobject obj = env->NewObject(cls, ctor, text, tokens, timestamps, ys_probs);\n",
        "  jobject obj = env->NewObject(cls, ctor, text, tokens, timestamps, ys_probs,\n"
        "                               result.start_time);\n",
    ),
]

try:
    # 先分别计算两个文件的完整修改结果。
    # 两个文件全部通过检查后才开始写入。
    java_original, java_updated = transform_file(
        java_path, java_replacements
    )

    jni_original, jni_updated = transform_file(
        jni_path, jni_replacements
    )

    if java_updated == java_original and jni_updated == jni_original:
        print("[LiveSub Sherpa] 扩展已经存在，无需重复修改")
    else:
        java_path.write_text(java_updated, encoding="utf-8")
        jni_path.write_text(jni_updated, encoding="utf-8")
        print("[LiveSub Sherpa] Java 和 JNI 扩展修改完成")

except Exception as error:
    print(f"[LiveSub Sherpa] ERROR: {error}", file=sys.stderr)
    sys.exit(1)
PY

log "检查 Java 扩展"

grep -q "private final float startTime;" \
    "$JAVA_RESULT_FILE" \
    || fail "Java startTime 字段不存在"

grep -q "float getStartTime()" \
    "$JAVA_RESULT_FILE" \
    || fail "Java getStartTime() 不存在"

log "检查 JNI 扩展"

grep -Fq '"(Ljava/lang/String;[Ljava/lang/String;[F[FF)V"' \
    "$JNI_SOURCE_FILE" \
    || fail "JNI 构造函数签名不正确"

grep -Fq "result.start_time" \
    "$JNI_SOURCE_FILE" \
    || fail "JNI 尚未传递 result.start_time"

log "开始编译 Android ARM32 原生库"

export ANDROID_NDK
export BUILD_SHARED_LIBS=ON

export SHERPA_ONNX_ENABLE_TTS=OFF
export SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=OFF
export SHERPA_ONNX_ENABLE_BINARY=OFF
export SHERPA_ONNX_ENABLE_C_API=OFF
export SHERPA_ONNX_ENABLE_JNI=ON
export SHERPA_ONNX_ENABLE_RKNN=OFF

bash "$SHERPA_DIR/build-android-armv7-eabi.sh"

log "检查 ARM32 原生库"

JNI_LIBRARY="$JNI_SOURCE_DIR/libsherpa-onnx-jni.so"
ONNX_LIBRARY="$JNI_SOURCE_DIR/libonnxruntime.so"

[ -s "$JNI_LIBRARY" ] || fail "缺少 libsherpa-onnx-jni.so"
[ -s "$ONNX_LIBRARY" ] || fail "缺少 libonnxruntime.so"

log "复制 Sherpa Java API"

[ -d "$JAVA_PACKAGE_SOURCE" ] || fail "找不到 Sherpa Java API 源码目录"

mkdir -p "$JAVA_DEST_DIR"

find "$JAVA_DEST_DIR" -maxdepth 1 -type f -name '*.java' -delete

cp -a "$JAVA_PACKAGE_SOURCE/." "$JAVA_DEST_DIR/"

log "复制 ARM32 原生库"

mkdir -p "$JNI_DEST_DIR"

cp -f "$JNI_LIBRARY" "$JNI_DEST_DIR/"
cp -f "$ONNX_LIBRARY" "$JNI_DEST_DIR/"

log "检查最终文件"

[ -s "$JAVA_DEST_DIR/OnlineRecognizerResult.java" ] \
    || fail "Java API 复制失败"

[ -s "$JNI_DEST_DIR/libsherpa-onnx-jni.so" ] \
    || fail "JNI 库复制失败"

[ -s "$JNI_DEST_DIR/libonnxruntime.so" ] \
    || fail "ONNX Runtime 库复制失败"

echo
echo "=========================================="
echo "Sherpa-ONNX 扩展构建和复制完成"
echo "版本：$SHERPA_VERSION"
echo "提交：$SHERPA_COMMIT"
echo "ABI：armeabi-v7a"
echo "Java：$JAVA_DEST_DIR"
echo "JNI：$JNI_DEST_DIR"
echo "=========================================="
