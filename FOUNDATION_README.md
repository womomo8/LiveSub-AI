# LiveSub AI — Foundation 0.1.0

正式产品工程第一批基础源码。此版本不是最终字幕产品，也不能证明系统特权权限已经授予。

## 目标设备
- CM311-1SA / S905L3A-B
- Android 9 / API 28
- ARM32 `armeabi-v7a`
- 2GB RAM

## 已包含
- Android 应用工程骨架（沿用仓库 AudioPolicyTest 的 AGP 8.2.2 / Java 8 / compileSdk 28 配置）
- 前台音频服务
- `AudioInput` 统一输入接口
- Android 9 `AudioPolicy` / `REMOTE_SUBMIX` 系统音频适配器
- 48kHz、双声道、PCM16 采集格式
- `AudioFrame`：sessionId、generation、sourceId、sequence、timestampUs、格式和 PCM 数据
- 有界音频队列（24帧；满时丢弃最旧帧以限制延迟和内存）
- 会话 ID 与 generation 基础管理
- 初始化失败清理、停止采集后队列排空的生命周期处理

## 时间戳语义
`timestampUs` 当前记录 `SystemClock.elapsedRealtimeNanos()` 对应的采集到达时间，属于单调时钟时间，不是播放器媒体 PTS。后续必须通过播放器时间接口或经验证的时钟映射建立媒体时间关系，不得把两者混为一谈。

## 尚未包含
- sherpa-onnx AAR/JNI 和模型
- 英文 ASR
- 中文翻译
- 字幕记录数据库、调度器和字幕窗口
- 播放器直接供音适配器
- 系统特权部署、开机启动和 ROM 权限白名单

## 权限说明
Manifest 声明 `MODIFY_AUDIO_ROUTING`、`CAPTURE_AUDIO_OUTPUT` 并不代表系统自动授予。Root、普通安装或仅复制到 priv-app 目录也不能单独证明权限已授予。必须按目标 ROM 的签名、privapp allowlist、PackageManager 扫描结果和运行时权限检查逐项验证。

## 构建环境
- JDK 17
- Gradle 8.2
- Android Gradle Plugin 8.2.2
- Android SDK Platform 28

执行：`gradle --no-daemon :app:assembleDebug`

APK：`app/build/outputs/apk/debug/app-debug.apk`

## 当前验收边界
独立 AudioPolicyTest 已在目标盒子验证过 48kHz stereo PCM16 非零音频采集；但本正式服务是新集成，仍必须在盒子上重新验证。当前工程构建、安装、特权权限、正式服务非零 PCM、ASR 和字幕输出均不能预先标记为通过。
