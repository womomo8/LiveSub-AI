
# 构建与验证状态

最后更新日期：2026-12-24

## 一、目标设备

- 设备：CM311-1SA / S905L3A-B
- 系统：Android 9 / API 28
- CPU 架构：ARM32
- 采集格式：48 kHz、双声道、PCM16
- RAM：2GB
- Root：已具备

## 二、Android 9 系统音频接口

已确认 Android 9 AOSP 存在以下接口和权限检查：

- `AudioManager.registerAudioPolicy(AudioPolicy)`
- `AudioPolicy.createAudioRecordSink(AudioMix)`
- `REMOTE_SUBMIX` 系统播放音频回环采集
- `RECORD_AUDIO` 录音授权检查
- `CAPTURE_AUDIO_OUTPUT` 系统播放音频采集授权检查
- `MODIFY_AUDIO_ROUTING` AudioPolicy 路由管理权限

目标设备的实际采集结果见下文，不能再将系统播放音频采集标记为尚未验证。

## 三、诊断工具构建

状态：已成功。

- GitHub 提交：`62a89b20ff6712977dad24655c71d1b9b7c6eac9`
- 工作流：`Build AudioPolicy diagnostic APK`
- 工作流运行编号：`10`
- Android SDK Platform 28：成功
- Gradle 8.2：成功
- `:app:assembleDebug`：成功
- APK 打包：成功
- 构建产物上传：成功

## 四、目标电视盒 PCM 实机采集

<成功> 

状态：**已成功，两次实机采集均获得真实、非零 PCM 数据。**

诊断应用包名：

`com.womomo8.livesub.audiopolicytest`

两次实测结果：

| 项目 | 第一次 | 第二次 |
|---|---:|---:|
| AudioRecord 状态 | 3 | 3 |
| 完整样本数 | 2,658,304 | 5,992,448 |
| 非零样本比例 | 46.95% | 15.62% |
| RMS | 988.7 | 413.3 |
| Peak | 9529 | 8471 |

两次测试均获得了真实、非零的系统播放 PCM 数据。

测试结束时执行了：

- 停止采集
- 释放 AudioRecord
- 注销 AudioPolicy

### 本项结论

**目标电视盒的系统播放音频回环采集已经实机验证成功。**

这项测试不再列为待完成任务，不得要求用户重复测试。

## 五、AudioTimestamp 时间戳

当前已有时间戳诊断代码，使用：

`AudioRecord.getTimestamp(AudioTimestamp, AudioTimestamp.TIMEBASE_BOOTTIME)`

仍需区分：

- API 调用成功
- 时间戳字段有效
- framePosition 连续性
- nanoTime 连续性
- 与实际 PCM 读取位置的对应关系

在没有完整数据证据前，不将时间戳质量认定为 `HARDWARE_VERIFIED`。

不得因为时间戳尚未完成最终判定，而否定已经成功的 PCM 采集结果。

## 六、正式应用接入状态

正式应用包名：

`com.womomo8.livesub`

当前已经建立：

- 独立音频采集服务进程
- AudioPolicy 采集入口
- AIDL 跨进程接口
- SharedMemory PCM 数据传输
- 核心进程音频接收客户端

相关文件：

- `SystemAudioPolicyInput.java`
- `SystemAudioCaptureService.java`
- `AudioCaptureClient.java`
- `SharedPcmBuffer.java`
- `IAudioCaptureService.aidl`
- `IAudioCaptureCallback.aidl`

需要与诊断工具的成功结果严格区分：

诊断工具已经证明目标设备可以采集系统播放 PCM。

正式应用的独立进程、共享内存和核心接收链路仍需以正式应用运行结果验收，不能直接把诊断工具的结果当作正式应用跨进程验收结果。

## 七、特权权限部署

正式应用需要检查并正确获得：

- `CAPTURE_AUDIO_OUTPUT`
- `MODIFY_AUDIO_ROUTING`

当前新增部署脚本：

`tools/deployment/install-privileged-app.sh`

该脚本尚未实机执行。

部署前需要确认目标 ROM 的特权应用扫描、权限白名单和系统目录处理方式。

不得在没有安全部署方案的情况下要求用户执行脚本或修改系统分区。

## 八、当前状态汇总

| 项目 | 状态 |
|---|---|
| 目标设备 Root | 已验证 |
| Android 9 系统音频接口 | 已确认 |
| 诊断工具 Android 构建 | 已成功 |
| 目标设备 AudioRecord 初始化 | 已成功 |
| 目标设备系统播放 PCM 采集 | **已成功，两次** |
| 非零 PCM 数据 | **已成功，两次** |
| AudioRecord 释放 | 已执行 |
| AudioPolicy 注销 | 已执行 |
| AudioTimestamp 最终质量判定 | 待完成 |
| 正式应用独立进程接入 | 已实现代码，待正式应用验收 |
| SharedMemory 跨进程接收 | 已实现代码，待正式应用验收 |
| 正式应用特权部署 | 待确认部署方案 |
| 英文实时字幕 | 待完成 |

## 九、当前工作重点

不再重复研究或测试已经成功的基础 PCM 采集。

后续工作集中在：

1. 完成正式应用的特权权限部署。
2. 验证正式应用独立进程和共享内存接收链路。
3. 将真实 PCM 输入正式英文流式 ASR。
4. 实现英文字幕生成和独立显示。
5. 保证中文翻译失败不影响英文字幕。

所有工作继续遵守 `ARCHITECTURE.md`、`CORE_DATA_CONTRACTS.md` 和 `AI_DEVELOPMENT_RULES.md`。
