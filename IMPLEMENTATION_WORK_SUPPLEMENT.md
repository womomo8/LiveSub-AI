
# LiveSub AI — 实施工作补充说明

- 版本：1.0
- 日期：2026-12-23
- 文档性质：实施阶段补充记录
- 适用设备：CM311-1SA / S905L3A-B
- 适用架构：ARCHITECTURE.md 2.0
- 关联文件：README.md、ARCHITECTURE.md、CORE_DATA_CONTRACTS.md、ROADMAP.md、AI_DEVELOPMENT_RULES.md

---

## 1. 文档目的

本文档用于记录 LiveSub AI 当前实施阶段的实际验证结果、技术研究结论、待解决风险和下一步工作。

本文档是项目实施阶段的补充记录，不属于核心架构或核心数据契约文件，不替代、不覆盖 ARCHITECTURE.md、CORE_DATA_CONTRACTS.md 和 ROADMAP.md。所有实施工作必须遵守 AI_DEVELOPMENT_RULES.md。

所有技术结论必须区分：

- 已验证：有实际设备或可复现的测试证据。
- 部分验证：已验证部分条件，但完整链路尚未通过。
- 待验证：尚无充分证据。
- 候选方案：研究中，尚未确定为最终实现。

不得把候选方案或静态分析结论描述为已实现。

## 2. 目标设备与不可忽略的约束

| 项目 | 当前目标 |
|---|---|
| 设备 | CM311-1SA |
| SoC | Amlogic S905L3A-B |
| Android | Android TV 9 |
| API | 28 |
| ABI | armeabi-v7a |
| RAM | 2GB |
| Kernel | 4.9.113 |
| Root | SuperSU 2.82 |
| SELinux | Permissive（当前设备状态） |

所有原生推理库、模型和音频组件必须检查 ARM32 ABI、Android API、NDK 运行时和实际内存占用。

不得以 ARM64 设备运行成功代替目标设备验证。

## 3. Boot 部署与系统启动入口

### 3.1 已验证事实

1. 原始 boot.img 已找回并核验 SHA-256。
2. 原始镜像为 Android boot image header v0。
3. 原始镜像尚未修改或刷入设备。
4. ROM 的 early-init 阶段包含原有 Zygote 启动指令。
5. 不得删除、移动或延迟 ROM 原有 Zygote 启动指令。
6. /vendor/etc/fstab.amlogic 中的 /cache 没有 latemount 标记。
7. /cache 由 init.amlogic.rc 的 fs 阶段 mount_all 挂载。
8. /cache 实际可用空间约 58MB。
9. 设备 toybox mount 支持 bind mount 和 tmpfs。
10. /cache bind mount 已在设备实际测试成功。
11. tmpfs 挂载已在设备实际测试成功。
12. 使用 SuperSU mount-master 创建的测试挂载能够传播到 PID1 和 SystemServer。
13. 当前 SELinux 状态为 Permissive。

原始 boot.img SHA-256：

61a963851063f52391af7dc20f4d2c59b67029a35856f0d215e88800c115c205

### 3.2 当前部署研究方向

当前优先研究 init 的 post-fs 阶段作为系统目录部署入口。

选择该方向的原因：

- /cache 已在 fs 阶段挂载。
- post-fs 位于 SystemServer 正式启动之前的启动流程中。
- init 的同步 exec 可以在脚本执行完成后继续后续启动。
- 不需要修改原有 Zygote 启动顺序。
- 不依赖 bootcomplete 后才启动的用户脚本机制。

部署脚本应由 init 直接以 root 身份执行，不应假定 SuperSU daemon 在该阶段已经可用。

### 3.3 当前尚未验证

以下事项不能标记为已完成：

1. 完整保留 /system/priv-app 原有应用目录。
2. 完整保留 /system/etc/permissions 原有 XML。
3. 新增 LiveSub AI APK 后 PackageManager 能正确扫描。
4. 特权权限 allowlist 能正确生效。
5. CAPTURE_AUDIO_OUTPUT 实际授予。
6. LiveSub AI 服务能在目标启动阶段正常运行。
7. 设备重启后部署能够稳定恢复。

### 3.4 部署安全要求

- 不得删除原有系统应用。
- 不得覆盖或丢失系统权限 XML。
- 不得改变原有 Zygote 启动顺序。
- 不得将未经验证的 boot.img 交给用户刷机。
- 必须保留原始镜像和恢复方案。
- 部署失败不能导致设备无法正常启动。
- 必须先完成 PC 静态验证，再进行设备验证。

## 4. ARM32 英文 ASR 技术评估

### 4.1 主要候选：sherpa-onnx

当前优先研究 sherpa-onnx。

原因：

- 官方工程提供 Android 集成方案。
- 支持 ARM32 Android 构建路线。
- 有流式英文语音识别模型。
- 可以持续接收音频帧。
- 具有可替换的识别模型和推理接口。

当前优先评估的模型：

sherpa-onnx-streaming-zipformer-en-20M-2023-02-17

该模型属于英文流式识别候选，体积较小，适合作为低资源设备的第一轮验证对象。

### 4.2 备用候选：Vosk

Vosk Android 具有 ARM32 支持路线，并有小型英文离线模型。

需要进一步比较：

- 识别准确率。
- 连续识别能力。
- CPU 占用。
- 内存占用。
- 英文字幕延迟。
- 对新闻、纪录片、访谈和影视对白的适应能力。

### 4.3 对照候选：whisper.cpp

whisper.cpp 有 Android ARM32 构建路线。

当前只作为识别质量和分段识别能力的对照候选，不直接确定为主实时引擎。

需要重点评估：

- 连续音频分段策略。
- 推理速度。
- 模型内存峰值。
- CPU 占用和温度。
- 长时间运行稳定性。

### 4.4 ASR 最终选型要求

不能只依据模型文件大小、电脑测试或 ARM64 测试作出决定。

必须在目标设备验证：

1. 原生库能够以 armeabi-v7a 加载。
2. Android 9 能正常运行。
3. 模型可以实际加载。
4. 连续音频输入不会持续积压。
5. 英文字幕能够稳定生成。
6. 识别速度能够满足实时播放。
7. CPU 和温度处于可接受范围。
8. 与中文翻译并行时仍有足够资源。
9. 模型许可证允许项目预期的使用和分发方式。

在目标设备通过测试之前，ASR 引擎状态仍为 NEEDS VALIDATION。

## 5. 音频输入与核心字幕引擎

继续遵守现有架构：

- 系统音频是首选输入路径。
- 播放器直接供音是备用输入路径。
- 两种来源必须进入统一 AudioInput。
- 两种来源必须共用同一套 ASR、翻译、字幕记录、调度和显示系统。

音频帧至少保留：

- sessionId
- generation
- sourceId
- sequence
- timestampUs
- sampleRate
- channels
- encoding
- data

音频数据与控制消息分离。

大块音频优先评估共享内存环形缓冲区，控制消息使用 Binder/AIDL 等 IPC。

系统音频是否真正可采集，必须以真实播放音频的采集结果为依据。

设备存在 REMOTE_SUBMIX 配置或音频设备节点，不等于实际采集成功。

## 6. 字幕可靠性与故障隔离

以下原则不可改变：

1. 英文识别结果优先保存。
2. 英文字幕不等待中文翻译。
3. 中文翻译失败不能删除英文字幕。
4. 翻译超时、取消或异常不能阻塞英文识别。
5. 离线识别失败不能破坏已经生成的英文字幕。
6. 字幕记录和显示调度分离。
7. 音频时钟只负责同步，不决定字幕记录是否存在。
8. 会话 ID 和 generation 必须隔离旧异步任务。
9. 调度队列可以从字幕记录重建。
10. 字幕总开关关闭时停止或隐藏全部 AI 字幕输出。

显示模式必须支持：

- 仅英文
- 仅中文
- 英文和中文双语
- 关闭全部字幕

## 7. VoxNexus 翻译能力复用

VoxNexus-TV-Translator 与 LiveSub AI 保持独立。

LiveSub AI 可以复用 VoxNexus 成熟的翻译核心，但不能要求用户必须启动或安装 VoxNexus 应用。

集成前必须检查：

1. JNI 和原生库依赖。
2. ARM32 ABI。
3. Android 9 兼容性。
4. 模型加载方式。
5. 推理内存峰值。
6. 翻译接口是否能够独立调用。
7. 模型和运行时许可证。

翻译模块不得成为英文字幕链路的依赖。

## 8. 下一步实施顺序

### 第一项：完成 Boot 部署方案

- 明确 post-fs 执行入口。
- 明确目录保留和合并机制。
- 明确部署脚本及失败回滚。
- 完成 PC 静态验证。
- 生成不用于直接刷机的验证报告。

### 第二项：完成 ARM32 ASR 选型

- 核查 sherpa-onnx ARM32 原生库。
- 确认具体英文流式模型。
- 检查模型许可证。
- 比较 Vosk 和 whisper.cpp。
- 建立目标设备测试方案。
- 最终以目标设备实测确定主引擎。

### 第三项：建立正式 Android 工程基础

- 确定 Gradle、SDK 和 NDK 兼容版本。
- 建立模块结构。
- 建立统一服务生命周期。
- 建立会话和 generation 管理。
- 建立日志和资源监控。
- 确保工程能够在 Android 9 ARM32 安装运行。

### 第四项：完成音频入口验证

- 系统音频真实采集。
- 统一音频帧协议。
- 音频格式转换。
- 缓冲和时间戳管理。
- 播放器供音备用接口。

### 第五项：建设完整字幕链路

- 英文 ASR。
- 英文字幕记录。
- 异步中文翻译。
- 字幕调度。
- 独立显示。
- 故障恢复。
- 四种显示模式。

## 9. 当前状态汇总

| 项目 | 当前状态 |
|---|---|
| 设备 Root | 已验证 |
| /cache 挂载 | 已验证 |
| bind mount | 已验证 |
| tmpfs | 已验证 |
| 挂载传播至 PID1 | 已验证 |
| 挂载传播至 SystemServer | 已验证 |
| post-fs 部署方案 | 候选实施方向 |
| 完整系统目录合并 | 待验证 |
| PackageManager 扫描 | 待验证 |
| 特权权限授予 | 待验证 |
| 系统音频真实采集 | 待验证 |
| ARM32 ASR 主引擎 | 待选型 |
| 英文实时字幕 | 待实现 |
| VoxNexus 翻译集成 | 待验证 |
| 独立字幕显示 | 待验证 |

## 10. 文档维护规则

本文件只记录实施进度和补充说明。

如果实施过程需要改变已经确认的架构：

1. 先说明变更原因。
2. 分析影响范围。
3. 检查接口兼容性。
4. 检查 Android 9、ARM32 和 2GB RAM 约束。
5. 按 AI_DEVELOPMENT_RULES.md 第九节规定的变更纪律提出正式架构变更，并在获得确认前暂停相关实施。
6. 更新相关正式文档。
7. 审查通过后再实施。

不得用本文件绕过架构决策流程。

---

最终目标不变：

建设一个能够独立运行、支持未来播放器接入、英文字幕可靠、中文翻译高质量、适合 Android 9 ARM32 电视盒长期运行的系统级实时智能字幕系统。
