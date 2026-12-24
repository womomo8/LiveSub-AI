
# LiveSub AudioPolicy 音频采集诊断工具

## 一、项目说明

本工具是 LiveSub AI 项目中的独立音频采集诊断程序，用于研究和验证 Android 9 电视盒的系统播放音频采集能力。

目标设备：

- 设备：CM311-1SA / S905L3A-B
- 系统：Android 9 / API 28
- CPU 架构：ARM32
- 采集格式：48 kHz、双声道、PCM16

本工具不是 LiveSub AI 正式应用。

诊断工具的包名：

`com.womomo8.livesub.audiopolicytest`

不得将此诊断工具的包名直接作为正式产品包名。正式产品的包名必须遵循项目核心架构要求。

## 二、主要诊断功能

### 2.1 系统权限与应用状态

读取并显示：

1. 当前 APK 安装路径。
2. PackageManager 报告的 SYSTEM / PRIVILEGED 状态。
3. `MODIFY_AUDIO_ROUTING` 权限状态。
4. `CAPTURE_AUDIO_OUTPUT` 权限状态。
5. Android 9 REMOTE_SUBMIX 采集所需的 `RECORD_AUDIO` 授权状态。

权限声明或应用安装位置不能代替实际权限授予结果，必须以运行时检查结果为准。

### 2.2 系统播放音频采集

工具通过 Android 系统 AudioPolicy 接口：

1. 创建匹配 `USAGE_MEDIA` 的 AudioMixingRule。
2. 创建 48 kHz、双声道、PCM16 的 AudioMix。
3. 使用 `ROUTE_FLAG_LOOP_BACK` 配置系统播放音频回环。
4. 注册 AudioPolicy。
5. 创建 AudioRecord 采集入口。
6. 读取 PCM 数据并检查采集状态。

本工具采集的是系统播放混音，不是物理麦克风输入。

### 2.3 PCM 数据统计

采集过程中统计：

- PCM 数据块数量。
- 读取的 short 样本数量。
- 非零样本比例。
- RMS。
- Peak。
- 双声道完整帧数量。

PCM 数据只在短期内保存在内存缓冲区中，用于实时统计。

工具不保存录音文件、不上传音频、不访问网络，也不运行 ASR 或翻译模型。

### 2.4 AudioTimestamp 时间戳诊断

工具调用：

`AudioRecord.getTimestamp(AudioTimestamp, AudioTimestamp.TIMEBASE_BOOTTIME)`

按照 PCM 统计周期进行时间戳观测，不持续高频轮询。

记录的数据包括：

- API 调用次数。
- API 成功次数。
- 有效时间戳次数。
- API 失败次数。
- 时间戳字段无效次数。
- API 调用异常次数。
- framePosition 倒退次数。
- nanoTime 倒退次数。
- 时间戳 framePosition。
- 应用已经读取的完整音频帧数量。
- framePosition 与应用读取帧数的观测差值。
- 时间戳相对 API 调用中点的时间偏差。
- API 调用耗时。
- 相邻观测之间的帧数变化和时间变化。

其中：

`TIMEBASE_BOOTTIME` 与 `SystemClock.elapsedRealtimeNanos()` 使用相同的时间基准。

#### 时间戳诊断的限制

本工具的时间戳功能只用于收集观测数据，不能单凭 API 返回成功就认定时间戳准确。

必须注意：

1. API 调用成功不等于硬件时间戳已经验证。
2. `framePosition` 可能对应音频采集管线中的不同位置，不一定等于应用已经读取的 PCM 帧数。
3. 两者的差值只是观测值，不能直接当作采集延迟。
4. Java 层接口没有直接暴露底层最终选择的时间戳位置。
5. 偏移量稳定不等于已经证明时间戳来自硬件。
6. 时间戳倒退、停滞或重置都必须结合实际设备日志分析。
7. 诊断工具的观测结果不能直接替代正式应用的 AudioTimelineAnchor。

在完成源码核查、目标设备测量和必要验证之前，正式应用必须继续遵守现有核心数据契约，不得将时间质量提前提升为 `HARDWARE_VERIFIED`。

## 三、构建方式

### 3.1 GitHub Actions 手动构建

当前正式工作流文件：

`.github/workflows/audio-policy-test.yml`

本工作流仅支持手动启动。

提交代码、修改文档或上传文件都不会自动触发 APK 构建。

手动构建步骤：

1. 打开 GitHub 仓库。
2. 进入 Actions 页面。
3. 选择 `Build AudioPolicy diagnostic APK`。
4. 点击 `Run workflow`。
5. 确认分支后启动构建。

只有需要验证诊断工具 APK 时，才手动启动构建。

构建环境：

- JDK 17。
- Android SDK Platform 28。
- Android Build Tools 34.0.0。
- Gradle 8.2。

构建任务：

` :app:assembleDebug `

构建成功后，GitHub Actions 会上传：

`AudioPolicyTest-debug-apk`

APK 输出位置：

`tools/AudioPolicyTest/app/build/outputs/apk/debug/app-debug.apk`

目前已经完成一次真实 Android Gradle 构建和 APK 打包，具体结果以 `BUILD_STATUS.md` 记录为准。

注意：`tools/AudioPolicyTest/ci/audio-policy-test.yml` 是项目目录内保留的工作流文件副本。当前实际执行的工作流是仓库根目录 `.github/workflows/audio-policy-test.yml`，不需要再把目录内的副本上传到根目录。

### 3.2 本地构建

可以使用 Android Studio 构建。

需要：

- JDK 17。
- Android Gradle Plugin 8.2.2。
- Gradle 8.2。
- Android SDK Platform 28。

APK 输出位置：

`app/build/outputs/apk/debug/app-debug.apk`

## 四、Android 9 权限与系统接口说明

Android 9 的 `AudioPolicyInterfaceImpl.getInputForAttr()` 对 `API_INPUT_MIX_CAPTURE` 同时检查：

- `recordingAllowed()`
- `captureAudioOutputAllowed()`

其中 `recordingAllowed()` 涉及 `RECORD_AUDIO` 权限检查。

因此诊断 APK 声明 `RECORD_AUDIO`，并在开始采集前请求运行时授权。

该权限只满足 Android 9 对 REMOTE_SUBMIX 输入的录音授权检查，不代表获得了系统播放音频采集权限。

工具使用反射访问 Android 系统专用的：

`android.media.audiopolicy`

这样可以避免编译时必须使用 system API jar，但不代表能够绕过运行时隐藏 API 限制。

如果目标 ROM 阻止反射访问，程序会显示相应异常。

是否能够使用这些系统接口，最终取决于目标 ROM 的实际实现和权限配置。

## 五、系统安装布局

以下是诊断工具的预定系统安装位置，仅用于后续部署研究。

**未经单独确认，不要执行系统分区修改。**

APK 目标位置：

`/system/priv-app/LiveSubAudioPolicyTest/LiveSubAudioPolicyTest.apk`

权限白名单目标位置：

`/system/etc/permissions/privapp-permissions-livesub-audio-test.xml`

重要事项：

1. 权限白名单 XML 是独立文件，不得覆盖或替换系统已有权限 XML。
2. APK 和权限白名单必须符合目标系统的分区及权限管理规则。
3. 安装到 `/system/priv-app` 不等于权限一定授予成功。
4. 必须检查实际权限状态。
5. 不要为了上传或构建诊断工具而修改 boot.img 或刷写固件。

Root 权限本身也不能证明应用已经获得 `CAPTURE_AUDIO_OUTPUT` 等系统权限。

## 六、设备验证步骤

以下步骤仅在部署方法已经单独确认、APK 安全安装后执行。

1. 按已经确认的部署方案安装 APK 和独立权限白名单。
2. 根据部署方案完成系统重新扫描或重启。
3. 打开诊断工具，检查 APK 路径和权限状态。
4. 如果程序请求 `RECORD_AUDIO`，按提示授权。
5. 在另一个应用中播放 YouTube 或其他媒体内容，并保持媒体持续播放。
6. 返回诊断工具，点击“开始采集”。
7. 等待至少 10 秒，观察 PCM 统计。
8. 观察 AudioTimestamp 周期性诊断记录。
9. 点击“停止并释放”。
10. 检查日志是否报告 AudioRecord 资源释放和 AudioPolicy 注销完成。

### PCM 结果判断

- 没有读取到 PCM 样本：采集没有产生有效数据。
- PCM 全零：需要确认媒体是否正在播放。
- 播放已确认有声的媒体时仍然全零：说明系统回环采集链路尚未打通，但不能仅凭这一现象确定是权限、AudioPolicy、ROM 音频策略还是 HAL 路由问题。
- 出现持续非零 PCM：说明系统播放音频回环采集链路初步成功，仍需进一步验证数据连续性和时间映射。

### AudioTimestamp 结果判断

需要结合连续日志检查：

- API 是否持续成功返回。
- 有效时间戳数量是否持续增加。
- framePosition 是否持续前进。
- nanoTime 是否持续前进。
- 是否发生倒退。
- framePosition 与应用读取帧数的关系是否可解释。
- 时间戳与调用时间之间的偏差是否存在明显异常。

这些检查属于诊断观察，不构成硬件时间戳精度的最终验收。

## 七、Logcat

通过 ADB 查看诊断日志：

```bash
adb logcat -s LiveSubAPTest:D
```

## 八、当前验证状态

已经完成：

- Android 9 系统音频采集接口源码研究。
- PCM 采集统计功能。
- AudioTimestamp 诊断功能。
- Android SDK Platform 28 实际 Gradle 构建。
- APK 打包和 GitHub Actions 构建产物上传。

尚未完成：

- 目标电视盒安装和启动验证。
- 目标 ROM 隐藏系统 API 访问验证。
- 系统权限实际授予验证。
- AudioPolicy 注册验证。
- 真实媒体播放时的非零 PCM 采集验证。
- 目标设备 AudioTimestamp 连续性和偏移关系验证。
- 时间戳质量最终判定。

本工具构建成功不代表目标设备采集成功，也不代表 LiveSub AI 第一阶段已经验收通过。

项目整体进度以根目录 `ROADMAP.md` 为准，核心架构和数据约束分别以 `ARCHITECTURE.md`、`CORE_DATA_CONTRACTS.md` 为准。
