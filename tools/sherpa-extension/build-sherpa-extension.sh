
#!/usr/bin/env bash
set -Eeuo pipefail

# LiveSub AI - Sherpa-ONNX v1.12.40 ARM32 扩展构建脚本
# 功能：
# 1. 获取固定版本的 Sherpa-ONNX 源码
# 2. 检查并应用 start_time JNI 扩展补丁
# 3. 编译 armeabi-v7a 原生库
# 4. 复制 Java API 和原生库到 LiveSub AI 应用源码目录

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

SHERPA_VERSION="v1.12.40"
SHERPA_REPOSITORY="https://github.com/k2-fsa/sherpa-onnx.git"

PATCH_FILE="$ROOT_DIR/tools/sherpa-extension/patches/0001-add-online-result-start-time.patch"

SHERPA_DIR="$ROOT_DIR/build/sherpa-onnx-$SHERPA_VERSION"

JAVA_SOURCE_DIR="$SHERPA_DIR/sherpa-onnx/java-api/src/main/java"
JAVA_PACKAGE_SOURCE="$JAVA_SOURCE_DIR/com/k2fsa/sherpa/onnx"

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
command -v patch >/dev/null 2>&1 || fail "未找到 patch"

[ -n "${ANDROID_NDK:-}" ] || fail "ANDROID_NDK 环境变量未设置"

[ -d "$ANDROID_NDK" ] || fail "ANDROID_NDK 路径不存在：$ANDROID_NDK"

[ -f "$PATCH_FILE" ] || fail "找不到 Sherpa 扩展补丁：$PATCH_FILE"

log "检查 Sherpa 源码"

mkdir -p "$ROOT_DIR/build"

if [ ! -d "$SHERPA_DIR/.git" ]; then
    rm -rf "$SHERPA_DIR"

    git clone \
        --depth 1 \
        --branch "$SHERPA_VERSION" \
        "$SHERPA_REPOSITORY" \
        "$SHERPA_DIR"
else
    CURRENT_TAG="$(git -C "$SHERPA_DIR" describe --tags --exact-match 2>/dev/null || true)"

    [ "$CURRENT_TAG" = "$SHERPA_VERSION" ] \
        || fail "已有 Sherpa 源码版本不匹配：$CURRENT_TAG"
fi

cd "$SHERPA_DIR"

log "检查扩展补丁"

if git apply --reverse --check "$PATCH_FILE" >/dev/null 2>&1; then
    log "扩展补丁已经应用，跳过重复应用"
elif git apply --check "$PATCH_FILE"; then
    git apply "$PATCH_FILE"
    log "扩展补丁应用成功"
else
    fail "扩展补丁无法应用，请检查官方源码版本和补丁内容"
fi

# 检查 Java 扩展确实存在
grep -q "private final float startTime;" \
    "$JAVA_PACKAGE_SOURCE/OnlineRecognizerResult.java" \
    || fail "Java startTime 字段不存在"

grep -q "float getStartTime()" \
    "$JAVA_PACKAGE_SOURCE/OnlineRecognizerResult.java" \
    || fail "Java getStartTime() 不存在"

grep -q "result.start_time" \
    "$SHERPA_DIR/sherpa-onnx/jni/online-recognizer.cc" \
    || fail "JNI 尚未传递 result.start_time"

log "开始编译 Android ARM32 原生库"

export ANDROID_NDK
export BUILD_SHARED_LIBS=ON

# LiveSub AI 当前只使用 ASR，不构建 TTS 和说话人分离组件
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

# 只清理 Sherpa 专用包目录，不影响 LiveSub AI 其他 Java 文件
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
echo "ABI：armeabi-v7a"
echo "Java：$JAVA_DEST_DIR"
echo "JNI：$JNI_DEST_DIR"
echo "=========================================="
