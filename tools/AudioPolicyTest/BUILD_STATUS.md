
# 构建与验证状态

最后更新日期：2026-12-24

## 一、目标设备基线

- 目标设备：CM311-1SA / S905L3A-B。
- 操作系统：Android 9 / API 28。
- CPU 架构：ARM32。
- 目标采集格式：48 kHz、双声道、PCM16。
- 本项目是 LiveSub AI 的独立音频采集诊断工具，不代表正式应用已经完成系统音频接入。

## 二、已确认的 Android 9 系统接口

- Android 9 AOSP 源码确认存在 `AudioManager.registerAudioPolicy(AudioPolicy)` 系统接口，该接口要求 `MODIFY_AUDIO_ROUTING` 权限。
- Android 9 AOSP 源码确认 `AudioPolicy.createAudioRecordSink(AudioMix)` 使用 `MediaRecorder.AudioSource.REMOTE_SUBMIX` 创建音频采集入口。
- Android 9 的 REMOTE_SUBMIX 输入路径同时检查录音授权和系统音频采集授权。
- Android 9 的录音授权检查涉及 `RECORD_AUDIO`，因此诊断应用声明该权限并请求运行时授权。
- Android 9 API 28 提供 `AudioRecord.getTimestamp(AudioTimestamp, int)` 和 `AudioTimestamp.TIMEBASE_BOOTTIME`。
- `TIMEBASE_BOOTTIME` 与 `SystemClock.elapsedRealtimeNanos()` 使用相同时间基准。

以上是系统接口和源码层面的确认，不代表目标设备 ROM 一定允许成功调用这些接口。

## 三、源码与构建验证

### 3.1 源码检查

- Java 源码曾使用本地生成的最小 Android Framework 模拟接口进行 `javac` 编译检查。
- AndroidManifest.xml、strings.xml 和 privileged permission XML 已进行结构解析。
- 诊断工具已经加入 PCM 采集统计。
- 诊断工具已经加入 `AudioRecord.getTimestamp()` 观测。
- 时间戳观测使用 `AudioTimestamp.TIMEBASE_BOOTTIME`。
- 时间戳统计区分 API 调用次数、API 成功次数、有效时间戳次数、API 失败次数、字段无效次数和异常次数。
- 时间戳倒退分别统计 framePosition 和 nanoTime。
- PCM 读取的双声道完整帧计数保留跨读取块的奇数 short 余数，避免不完整声道数据造成帧数计算偏差。

### 3.2 Android Gradle 实际构建

**状态：已成功。**

- GitHub 提交：`62a89b20ff6712977dad24655c71d1b9b7c6eac9`
- 提交日期：2026-12-24。
- GitHub Actions 工作流：`Build AudioPolicy diagnostic APK`。
- 工作流运行编号：`10`。
- 工作流运行结果：成功。
- Android SDK Platform 28 安装步骤：成功。
- Gradle 8.2 环境配置：成功。
- `:app:assembleDebug`：成功。
- APK 输出检查：成功。
- APK 构建产物上传：成功。
- 构建产物名称：`AudioPolicyTest-debug-apk`。
- 构建产物有效期至：2027-01-07（以 GitHub Actions 实际保留策略为准）。

这次结果证明当前提交的诊断工具源码已经通过 Android SDK 和 Gradle 的实际构建及 APK 打包流程。

它不代表 APK 已经安装到目标设备，也不代表系统音频采集已经成功。

## 四、尚未完成的目标设备验证

以下项目均不得标记为通过：

1. APK 是否能够在目标电视盒正常安装和启动。
2. APK 是否能够通过 ROM 的隐藏系统 API 访问限制。
3. `/system/priv-app` 部署和权限白名单处理后，系统权限是否实际授予。
4. `AudioPolicy` 是否能够成功注册。
5. `AudioRecord` 是否能够正常初始化并进入录音状态。
6. 播放其他应用的媒体内容时，是否能够采集到持续、有效的非零 PCM。
7. `AudioTimestamp.getTimestamp()` 在目标设备上是否能够持续返回有效数据。
8. `framePosition` 和应用读取帧数之间的关系是否稳定、可解释。
9. `framePosition` 和 `nanoTime` 是否持续单调，有无倒退、停滞或重置。
10. 是否有足够证据判断时间戳的实际来源和精度。

## 五、AudioTimestamp 诊断边界

当前时间戳功能只负责采集观测数据，不负责改变正式应用的时间轴策略。

必须遵守以下限制：

- API 调用成功不等于硬件时间戳已经验证。
- `framePosition` 不得未经验证直接当作应用读取的 PCM 帧位置。
- `framePosition` 与应用读取帧数的差值只是观测结果，不得直接解释为采集延迟。
- Java 层时间戳接口不直接暴露底层实际选择的时间戳位置。
- 偏移量稳定也不能单独证明时间戳来自硬件。
- 诊断工具的测量结果不能直接替代正式应用的 `AudioTimelineAnchor`。
- 在完成源码核查、目标设备测量和必要验证之前，正式应用不得将时间质量提升为 `HARDWARE_VERIFIED`。

正式应用继续遵守现有核心数据契约，使用当前已经定义的时间质量和映射规则。

## 六、当前阶段结论

已经完成：

- Android 9 系统音频采集接口源码研究。
- 独立诊断工具 PCM 采集统计功能。
- AudioTimestamp 诊断功能。
- Android 9 SDK / Gradle 实际构建。
- APK 打包和构建产物上传。

尚未完成：

- 目标设备安装和权限验证。
- 真实系统播放音频的 PCM 采集验证。
- 目标设备 AudioTimestamp 连续性和偏移关系验证。
- 时间戳质量判定。

因此，当前只能认定为：

**诊断工具已经完成 Android Gradle 构建，目标设备音频采集和时间戳验证尚未完成。**

不得将本文件记载的构建成功扩大解释为 LiveSub AI 第一阶段已经验收通过。
