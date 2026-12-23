LiveSub AI — 技术设计规范

项目名称：LiveSub AI
中文名称：实时智能字幕
仓库：womomo8/LiveSub-AI
文档性质：正式技术设计规范
文档版本：2.0
修订日期：2026-12-23
适用架构：ARCHITECTURE.md 2.0

---

一、文档目的

本文档定义 LiveSub AI 的具体技术设计，包括：

1. Android 工程结构。
2. 服务与进程边界。
3. 音频输入接口。
4. 音频数据传输。
5. 英文语音识别接口。
6. 中文翻译接口。
7. 字幕数据模型。
8. 字幕调度机制。
9. 系统字幕显示接口。
10. 会话与异步任务管理。
11. 线程和队列管理。
12. 持久化与缓存。
13. 服务生命周期。
14. 故障恢复。
15. 资源管理和性能监控。
16. 测试与验收。

本文档必须与 ARCHITECTURE.md 和 ARCHITECTURE_DECISIONS.md 保持一致。

本文档定义的是目标技术设计，不代表所有模块已经完成实现。

---

二、目标运行环境

2.1 当前主要目标设备

项目| 目标
设备| CM311-1SA
SoC| Amlogic S905L3A-B
系统| Android TV 9
API| 28
ABI| armeabi-v7a
CPU 架构| ARM32
RAM| 2GB
系统权限| Root 已确认，具体特权权限待验证

2.2 兼容性原则

所有原生推理库、音频库和第三方运行时必须检查：

- ARM32 ABI。
- Android API 兼容性。
- NDK 运行时兼容性。
- JNI 调用兼容性。
- 依赖库完整性。
- 模型格式兼容性。
- 实际运行内存。

不得仅凭 ARM64 设备运行成功，就认为 ARM32 电视盒能够运行。

不得仅凭模型文件能够复制到电视盒，就认为模型能够加载。

2.3 基础技术原则

优先采用：

- Android 原生服务能力。
- Java/Kotlin 管理层。
- 必要的 C/C++ 原生推理和音频组件。
- 明确的 JNI 接口。
- 可替换的模型推理接口。
- 有界缓冲区和有界任务队列。

具体语言和构建模块的划分应根据依赖情况确定，不为追求技术形式而增加复杂度。

---

三、工程结构设计

LiveSub AI 使用一个 GitHub 仓库和一个 Android 产品工程。

内部按职责组织代码。

建议逻辑结构：

LiveSub-AI/
│
├── app/
│   ├── MainActivity
│   ├── settings/
│   └── service/
│
├── core/
│   ├── session/
│   ├── lifecycle/
│   ├── coordinator/
│   └── events/
│
├── audio/
│   ├── input/
│   ├── processing/
│   ├── buffer/
│   ├── clock/
│   └── transport/
│
├── speech/
│   ├── engine/
│   ├── recognition/
│   ├── result/
│   └── model/
│
├── translation/
│   ├── engine/
│   ├── queue/
│   ├── result/
│   └── model/
│
├── subtitle/
│   ├── model/
│   ├── repository/
│   ├── status/
│   └── version/
│
├── scheduler/
│   ├── timeline/
│   ├── queue/
│   ├── clock/
│   └── recovery/
│
├── presentation/
│   ├── backend/
│   ├── overlay/
│   ├── style/
│   └── controller/
│
├── integration/
│   ├── systemaudio/
│   ├── player/
│   └── protocol/
│
├── storage/
│   ├── database/
│   ├── preferences/
│   └── cache/
│
├── monitoring/
│   ├── metrics/
│   ├── diagnostics/
│   └── logging/
│
├── docs/
│
├── README.md
├── ROADMAP.md
├── ARCHITECTURE.md
├── TECHNICAL_DESIGN.md
└── ARCHITECTURE_DECISIONS.md

以上为逻辑组织建议。

最终是否将这些目录拆成独立 Gradle 模块，必须根据真实依赖关系决定。

不得为了目录数量增加构建复杂度。

---

四、系统服务和进程设计

4.1 总体设计

系统分为三个逻辑区域：

1. 音频接入区域。
2. 核心字幕引擎区域。
3. 字幕显示区域。

这些是逻辑职责边界，不代表必须创建三个独立 Android 进程。

4.2 音频接入服务

职责：

- 系统音频采集。
- 音频输入状态管理。
- 音频帧生成。
- 共享缓冲区写入。
- 音频输入异常检测。
- 输入服务恢复。

系统音频采集必须使用经过验证的 Android 9 权限和音频接口。

不能假设普通应用、Root 应用或放入 priv-app 的 APK 自动拥有所有音频特权。

4.3 核心字幕引擎服务

职责：

- 会话管理。
- 音频数据接收。
- 音频格式处理。
- 英文语音识别。
- 中文翻译。
- 字幕记录管理。
- 字幕时间调度。
- 资源管理。
- 运行状态监控。

核心引擎内部应当采用明确的模块接口，防止识别、翻译和调度互相直接控制。

4.4 字幕显示服务

职责：

- 创建字幕显示窗口。
- 接收显示任务。
- 管理字幕模式。
- 更新字幕内容。
- 隐藏和恢复字幕。
- 服务异常后重建显示。

显示层是否采用独立进程，需要通过 2GB RAM 设备上的稳定性测试决定。

4.5 IPC 原则

跨进程通信主要用于：

- 服务控制。
- 会话事件。
- 状态变化。
- 少量元数据。
- 音频缓冲区管理。
- 错误和诊断信息。

实时音频大块数据优先使用共享内存传递。

不得通过高频 Binder 调用不断复制大块音频数据。

---

五、统一音频输入接口

5.1 AudioInput

所有音频来源必须实现统一 AudioInput 接口。

逻辑接口：

interface AudioInput {
    void initialize(AudioInputConfig config);

    void start(AudioSession session);

    void stop();

    AudioInputState getState();

    void setAudioFrameListener(AudioFrameListener listener);

    void release();
}

该接口是逻辑定义，实际实现需要结合 Android 服务和 IPC 结构确定。

系统音频和播放器音频分别实现适配器，但不得各自实现一套识别和翻译流程。

5.2 音频来源类型

建议统一定义：

SYSTEM_AUDIO
PLAYER_AUDIO

每个来源具有独立 sourceId。

同一会话内应避免两个音频来源意外同时向识别引擎输入同一段音频。

来源切换必须有明确的会话和时间处理规则。

5.3 AudioFrame 数据结构

统一音频帧至少包含：

AudioFrame
 ├── sessionId
 ├── generation
 ├── sourceId
 ├── sequence
 ├── timestampUs
 ├── sampleRate
 ├── channels
 ├── encoding
 └── data

字段定义：

字段| 用途
sessionId| 播放会话标识
generation| 会话代次
sourceId| 音频来源
sequence| 音频帧序号
timestampUs| 音频时间戳
sampleRate| 采样率
channels| 声道数
encoding| 音频编码格式
data| 音频数据

sequence 用于检测丢帧、重复帧和乱序。

timestampUs 必须有明确时间基准，不能只定义一个数字而不定义其来源。

5.4 音频处理标准

内部建议采用：

- PCM16。
- 16kHz。
- 单声道。

这是候选标准，最终根据 ASR 引擎输入要求确定。

不同输入格式必须在音频处理层转换。

转换过程不能破坏音频时间关系。

5.5 音频帧处理规则

每个音频帧必须经过：

1. 会话有效性检查。
2. 代次检查。
3. 序号检查。
4. 时间戳检查。
5. 格式检查。
6. 缓冲区容量检查。
7. 必要的音频格式转换。
8. 交付识别引擎。

不符合当前会话的数据必须丢弃，并记录诊断原因。

---

六、音频共享内存和 IPC 设计

6.1 目标

系统音频接入服务与核心字幕引擎之间，需要高效传递连续音频数据。

优先使用共享内存环形缓冲区。

Binder/AIDL 负责控制和状态通信。

6.2 环形缓冲区逻辑

Audio Producer
      |
      v
+-------------------------+
|     Shared Memory       |
|                         |
|  Frame 001              |
|  Frame 002              |
|  Frame 003              |
|  Frame 004              |
|  ...                    |
+-------------------------+
      |
      v
Audio Consumer
      |
      v
Audio Processing

6.3 缓冲区元数据

每个缓冲区需要管理：

- bufferId。
- sessionId。
- generation。
- readPosition。
- writePosition。
- capacity。
- frameSequence。
- frameTimestamp。
- bufferState。

实际读写同步机制需要在 Android 9 环境下验证。

6.4 缓冲区满处理

缓冲区必须有上限。

发生缓冲区满时：

1. 记录缓冲区满事件。
2. 检查消费者处理速度。
3. 统计丢帧。
4. 根据实时语音处理策略恢复正常输入。
5. 不得无限增加内存。

不能通过无上限缓存来掩盖识别速度不足。

6.5 服务断开处理

如果音频服务或核心引擎崩溃：

- 旧共享缓冲区不得直接视为有效。
- 重新确认 sessionId 和 generation。
- 重新初始化缓冲区。
- 检查音频来源是否仍在播放。
- 恢复后建立新的有效输入状态。

具体共享内存 API、同步方式和缓冲区容量属于待验证实现。

---

七、播放会话管理

7.1 AudioSession

每次有效播放会话必须建立独立标识。

逻辑结构：

AudioSession
 ├── sessionId
 ├── generation
 ├── sourceId
 ├── startTime
 ├── playbackState
 ├── clockState
 └── sessionStatus

7.2 会话状态

建议状态：

IDLE
INITIALIZING
ACTIVE
PAUSED
SEEKING
RECOVERING
STOPPING
ENDED
ERROR

状态变化必须经过统一会话管理器。

7.3 会话开始

收到有效播放开始事件：

1. 创建 sessionId。
2. 设置 generation。
3. 初始化音频输入。
4. 初始化音频时间基准。
5. 初始化识别状态。
6. 建立字幕记录上下文。
7. 开始音频处理。

7.4 暂停

暂停不应删除当前会话字幕。

应暂停或冻结时间推进，并保存必要的会话状态。

7.5 恢复

恢复时重新确认：

- 音频来源。
- 播放状态。
- 时间基准。
- 缓冲区状态。

不得盲目继续使用已经失效的时间戳。

7.6 SEEK

SEEK 是当前会话内的时间位置变化。

处理流程：

1. 标记旧调度任务失效。
2. 更新媒体时间基准。
3. 更新时钟映射。
4. 清理不再适用的显示任务。
5. 根据有效字幕记录重建调度。

普通 SEEK 不必然创建新的 sessionId。

7.7 新播放会话

更换视频或播放来源时：

1. 结束旧会话。
2. 增加 generation。
3. 创建新 sessionId。
4. 初始化新音频来源。
5. 建立新字幕上下文。

---

八、英文语音识别接口

8.1 SpeechEngine 统一接口

所有语音识别引擎必须通过统一的 SpeechEngine 接口接入。

SpeechEngine 负责：

- 接收经过预处理的音频。
- 管理识别会话。
- 管理连续识别片段。
- 输出 PARTIAL、STABLE 和 FINAL 识别结果。
- 维护识别文本 revision。
- 正确处理音频不连续。
- 隔离不同 sessionId 和 generation 的识别结果。

识别引擎不得直接操作字幕窗口，也不得直接承担字幕显示调度职责。

各识别引擎可以使用不同的底层 API，但对外输出必须遵守 ASR_RESULT_CONTRACT.md。



8.2 识别结果数据结构

SpeechResult 是识别引擎输出的基础结果。

逻辑字段：

SpeechResult
 ├── sessionId
 ├── generation
 ├── timelineSegmentId
 ├── segmentId
 ├── revision
 ├── text
 ├── stability
 ├── isFinal
 ├── captureArrivalTimeUs
 ├── asrSegmentStartTimeSeconds
 ├── tokens
 ├── tokenTimestampsSeconds
 ├── tokenTimestampOrigin
 └── tokenTimestampValidity

字段定义：

- sessionId：播放会话标识。
- generation：播放会话代次。
- timelineSegmentId：连续音频时间段标识。
- segmentId：连续 ASR 识别片段标识。
- revision：当前识别片段的文本修订版本。
- text：当前识别文本。
- stability：识别结果状态。
- isFinal：是否已经完成当前识别片段。
- captureArrivalTimeUs：音频采集到达时间。
- asrSegmentStartTimeSeconds：识别引擎提供的原始 ASR 识别片段起点，单位为秒；不可用时使用 UNKNOWN_TIME_SECONDS。
- tokens：识别引擎提供的原始 token 文本。
- tokenTimestampsSeconds：识别引擎提供的原始 token 时间戳，单位为秒。
- tokenTimestampOrigin：原始 token 时间戳的来源及时间语义。
- tokenTimestampValidity：原始 token 时间戳数组的数据有效性。

timelineSegmentId 尚不可用时，必须明确表示不可用，不得伪造时间段身份。

captureArrivalTimeUs 只能表示音频采集到达时间，不得将其直接当作媒体播放时间或字幕绝对时间。

asrSegmentStartTimeSeconds 必须保留识别引擎提供的原始片段起点，不得重新推算或改写。UNKNOWN_TIME_SECONDS 表示起点不可用，不得当作有效的零秒起点，也不得解释为 elapsedRealtime、媒体播放时间或绝对字幕时间。

tokenTimestampsSeconds 必须保留原始 ASR 时间语义，不得直接解释为 elapsedRealtime、媒体播放时间或绝对字幕时间。

tokenTimestampOrigin 与 tokenTimestampValidity 必须分别管理。

Token 数据属于可选数据。缺失或无效不得导致有效英文识别文本被丢弃。

SpeechResult 的完整字段和生命周期规则以 ASR_RESULT_CONTRACT.md 为准。


8.3 识别结果生命周期

系统必须区分三种识别状态：

- PARTIAL：临时识别结果。
- STABLE：已确认稳定的识别结果。
- FINAL：当前识别片段的最终结果。

PARTIAL：

- 表示识别引擎当前产生的临时文本。
- 后续音频可能使文本发生变化。
- 后续结果必须更新同一个 segmentId。
- 不得每收到一次回调就创建一条新的字幕记录。

STABLE：

- 只有识别引擎能够明确确认文本稳定时才能使用。
- 不能仅凭文本短时间没有变化就认定为 STABLE。
- 无法可靠判断稳定性的引擎应继续输出 PARTIAL，直到 FINAL。

FINAL：

- 表示当前识别片段已经结束。
- 必须封存当前识别片段。
- 即使 FINAL 文本与最后一次 PARTIAL 或 STABLE 完全相同，也必须完成封存。
- 不得因为重复文本而创建新的字幕记录。
- 后续音频必须进入新的识别片段。

isFinal 必须与 stability 保持一致：

- PARTIAL：isFinal = false。
- STABLE：isFinal = false。
- FINAL：isFinal = true。

8.4 revision 修订规则

每个 segmentId 独立维护 revision。

规则：

1. 第一次产生非空识别文本时，revision 从 1 开始。
2. 英文文本真正发生变化时，revision 增加 1。
3. 只有 stability 状态变化时，revision 不增加。
4. 文本和状态都没有变化时，不产生无意义更新。
5. FINAL 与最后一次临时文本相同时，保留原 revision，但仍然必须输出 FINAL。
6. 新 segmentId 必须重新开始自己的 revision 生命周期。

revision 只表示同一个识别片段内部的文本修订版本。

不同 segmentId 之间不得共用 revision 计数器。



8.5 时间轴结果与识别结果分离

SpeechResult 不负责伪造或推断尚未验证的媒体时间。

时间轴映射由独立的时间轴处理层负责。

经过时间轴映射处理后，可以形成 SpeechTimelineResult。

逻辑字段：

SpeechTimelineResult
 ├── sessionId
 ├── generation
 ├── timelineSegmentId
 ├── segmentId
 ├── revision
 ├── sourceId
 ├── text
 ├── stability
 ├── isFinal
 ├── captureArrivalTimeUs
 ├── asrSegmentStartTimeSeconds
 ├── tokens
 ├── tokenTimestampsSeconds
 ├── tokenTimestampOrigin
 ├── tokenTimestampValidity
 ├── tokenTimestampAnchorStatus
 ├── startTimeUs
 ├── endTimeUs
 └── timeQuality

字段语义：

- 原始识别身份、文本和状态必须从 SpeechResult 保留。
- captureArrivalTimeUs 保留原始音频采集到达时间，仅用于追溯和诊断。
- asrSegmentStartTimeSeconds 必须原样保留 SpeechResult 中的 ASR 片段起点，不得重新推算或改写。
- 当 asrSegmentStartTimeSeconds 为 UNKNOWN_TIME_SECONDS 时，时间轴结果也必须保留该未知状态。
- tokens 保留原始识别 token。
- tokenTimestampsSeconds 保留原始 ASR 秒级时间戳，不得覆盖或改写。
- tokenTimestampOrigin 保留原始时间戳来源及时间语义。
- tokenTimestampValidity 保留原始时间戳数组的有效性。
- tokenTimestampAnchorStatus 独立表示原始时间戳与音频采样位置或绝对时间之间的对应关系是否已经验证。
- startTimeUs 和 endTimeUs 表示时间轴处理层生成的字幕时间范围。
- timeQuality 表示整体字幕时间范围的质量。

tokenTimestampAnchorStatus 使用以下状态：

- VERIFIED：对应关系已经通过源码核实和必要测试验证。
- UNVERIFIED：时间戳存在，但其时间锚点或对应关系尚未验证。
- UNAVAILABLE：没有可用的时间戳或无法建立对应关系。

tokenTimestampAnchorStatus 只属于 SpeechTimelineResult，不属于 SpeechResult 原始识别字段。

tokenTimestampAnchorStatus、tokenTimestampOrigin 和 tokenTimestampValidity 必须分别管理，三者不能互相替代。

原始 token 时间戳与映射后的采样位置、绝对时间属于不同数据。

未来如果需要增加映射后的 token 采样位置或绝对时间，必须使用独立字段，明确单位、时间基准和映射质量，不得复用 tokenTimestampsSeconds。

时间信息必须区分已验证、估算、相对采样位置和不可用等情况。

Sherpa token 时间戳的起点语义尚未经过源码核实和实际验证时，不得直接转换为绝对字幕时间。

时间信息不可用时，必须明确标记，不得伪造时间，也不得因此丢弃有效英文文本。

具体时间映射规则以 AUDIO_TIMELINE_SPEC.md 和 ASR_RESULT_CONTRACT.md 为准。

当前仓库尚未实现独立的 SpeechTimelineResult 数据类。本节定义的是目标数据契约，不代表该类已经实现或时间映射已经完成。


8.6 音频不连续与识别片段管理

发生以下情况时，必须正确处理当前识别片段：

- 音频采集发生缺口。
- 音频队列丢帧。
- ASR 输入队列拒绝音频。
- 音频来源发生切换。
- 预处理器时间轴重建。
- 识别流需要重新建立。

处理规则：

1. 识别出当前连续音频段已经结束。
2. 按识别引擎能力处理缺口之前尚未封存的识别结果。
3. 不得将缺口两侧的音频错误合并。
4. 建立新的连续音频时间段。
5. 建立新的识别片段身份。
6. 保持当前有效 sessionId 和 generation。
7. 不得删除缺口之前已经产生的有效英文字幕。

音频时间段身份和识别片段身份是两个不同概念，不能使用同一个字段互相替代。

8.7 英文字幕生成流程

识别结果必须经过统一校验和字幕记录管理。

处理流程：

SpeechResult
    |
    v
Result Validation
    |
    v
Session / Generation Validation
    |
    v
Recognition Segment Tracking
    |
    v
Subtitle Record Management
    |
    +------> Subtitle Repository
    |
    +------> Display Scheduler
    |
    +------> Translation Queue

同一个识别片段必须关联稳定的 subtitleId。

后续 PARTIAL、STABLE 和 FINAL 结果应更新同一条字幕记录。

只有英文文本真正发生变化时，SubtitleRecord.subtitleVersion 才增加。

识别状态变化不能单独增加 subtitleVersion。

翻译任务必须关联：

- sessionId
- generation
- subtitleId
- subtitleVersion
- sourceText

旧版本翻译结果不得覆盖新版本字幕。

英文字幕保存和显示不能等待中文翻译。

字幕记录与显示调度必须保持分离。

8.8 ASR 异常与故障隔离

识别异常时：

- 记录错误及对应会话身份。
- 停止无效识别任务。
- 检查音频输入和预处理状态。
- 检查模型状态。
- 按策略恢复识别。
- 正确结束或重建识别片段。
- 保留已经产生的有效英文字幕。

以下情况不得导致有效英文文本被删除：

- 时间戳缺失。
- token 时间戳无效。
- 时间轴映射失败。
- 音频发生不连续。
- 识别流重新建立。
- 中文翻译失败、超时或取消。

时间轴异常不能被当作英文识别失败。

中文翻译异常不能影响英文字幕记录。

8.9 接口实施与兼容要求

当前仓库中的 SpeechResult 仍属于早期简化实现。

在完成统一结果契约之前，不得将其视为已经满足全部目标要求。

后续实现必须遵循以下顺序：

1. 核对 AudioFrame 和预处理器的时间轴元数据。
2. 建立 timelineSegmentId 和 segmentId 的身份管理。
3. 完善 SpeechResult。
4. 实现识别片段生命周期和 revision。
5. 将必要的时间轴元数据传递到识别结果处理层。
6. 建立 SpeechTimelineResult。
7. 将识别结果连接到 SubtitleRecord。
8. 增加生命周期、缺口、重复 FINAL 和旧会话隔离测试。

迁移过程中必须保持现有音频采集能力和已核实的 Sherpa-onnx v1.12.40 API 兼容性。

不得擅自改变现有 timestampUs 的采集到达时间语义。

本章定义目标技术接口和处理规则，不代表所有功能已经完成实现。

---

九、中文翻译接口

9.1 TranslationEngine

翻译引擎必须通过统一接口接入。

逻辑定义：

interface TranslationEngine {
    void initialize(TranslationConfig config);

    TranslationResult translate(TranslationRequest request);

    void cancel(String taskId);

    void release();

    TranslationEngineState getState();
}

实际实现可以使用同步或异步调用，但外部必须有明确任务状态和取消机制。

9.2 TranslationRequest

TranslationRequest
 ├── taskId
 ├── sessionId
 ├── generation
 ├── subtitleId
 ├── subtitleVersion
 ├── sourceLanguage
 ├── targetLanguage
 └── sourceText

默认语言方向：

English -> Chinese

9.3 TranslationResult

TranslationResult
 ├── taskId
 ├── sessionId
 ├── generation
 ├── subtitleId
 ├── subtitleVersion
 ├── translatedText
 ├── status
 └── errorCode

9.4 翻译队列

翻译队列必须有容量限制。

支持：

- 排队。
- 去重。
- 任务合并。
- 超时。
- 取消。
- 失败重试。
- 过期任务清理。

9.5 翻译结果验证

返回结果必须检查：

1. sessionId。
2. generation。
3. subtitleId。
4. subtitleVersion。
5. 任务是否仍然有效。

不匹配时拒绝更新字幕记录。

9.6 翻译失败策略

翻译失败时，将对应中文字幕状态标记为失败或待重试。

英文字幕状态不变。

不能因为中文翻译失败而删除英文文本。

9.7 VoxNexus 接入

VoxNexus 的成熟翻译能力应通过独立适配层接入。

建议逻辑接口：

VoxNexusTranslationAdapter
              |
              v
      TranslationEngine
              |
              v
       TranslationQueue

适配层必须负责：

- 模型初始化。
- 输入文本转换。
- 输出文本转换。
- 推理任务取消。
- 运行时错误处理。
- 资源释放。

不得让 LiveSub AI 依赖 VoxNexus 的 UI、Activity 或应用启动流程。

必须验证 ARM32 原生库、JNI、推理运行时和模型兼容性。

---

十、字幕数据模型

10.1 SubtitleRecord

字幕记录是系统的主要数据来源。

建议字段：

SubtitleRecord
 ├── subtitleId
 ├── sessionId
 ├── generation
 ├── sourceId
 ├── startTimeUs
 ├── endTimeUs
 ├── englishText
 ├── chineseText
 ├── englishStatus
 ├── chineseStatus
 ├── subtitleVersion
 ├── createdAt
 └── updatedAt

10.2 英文状态

建议：

EMPTY
PARTIAL
STABLE
FINAL
ERROR

10.3 中文状态

建议：

NOT_REQUESTED
QUEUED
TRANSLATING
SUCCESS
FAILED
CANCELLED

英文和中文状态必须分别维护。

10.4 字幕版本

每次有效文本修订必须更新 subtitleVersion。

翻译任务必须记录提交时的版本。

旧版本翻译结果不得覆盖更新后的字幕。

10.5 字幕更新

相同字幕片段的临时结果和稳定结果应当通过统一字幕标识更新。

不得每收到一次 ASR 修订就无条件创建一条新字幕。

字幕合并和断句策略需要通过实际识别效果验证。

---

十一、字幕存储接口

建议逻辑接口：

interface SubtitleRepository {

    void insert(SubtitleRecord record);

    void update(SubtitleRecord record);

    SubtitleRecord getById(String subtitleId);

    List<SubtitleRecord> getBySession(
        String sessionId
    );

    List<SubtitleRecord> getForTimeline(
        String sessionId,
        long startTimeUs,
        long endTimeUs
    );

    void deleteExpired(long cutoffTime);
}

实际数据库接口应支持异步操作，避免数据库写入阻塞音频和识别线程。

11.1 持久化原则

需要持久化：

- 已确认的英文字幕。
- 已完成的中文翻译。
- 必要的字幕状态。
- 必要的会话关联信息。

不需要把每一个原始音频帧永久写入数据库。

临时 ASR 结果可以根据性能和恢复需求决定是否短暂保存。

11.2 数据清理

必须有：

- 字幕保留策略。
- 过期记录清理。
- 临时数据清理。
- 缓存容量限制。

不得因为用户关闭字幕显示而清除字幕数据。

数据库技术选型和具体保留周期待目标设备验证。

---

十二、字幕时间调度

12.1 SubtitleScheduler

建议接口：

interface SubtitleScheduler {

    void startSession(AudioSession session);

    void schedule(SubtitleRecord record);

    void update(SubtitleRecord record);

    void remove(String subtitleId);

    void pause();

    void resume();

    void seek(long mediaTimeUs);

    void rebuild();

    void stopSession();
}

12.2 调度数据

调度队列至少需要：

- subtitleId。
- sessionId。
- generation。
- startTimeUs。
- endTimeUs。
- subtitleVersion。
- displayState。

调度队列不得成为字幕的唯一存储位置。

12.3 时间基准

系统必须区分：

- 系统单调时间。
- 音频采集时间。
- 播放器媒体时间。
- 字幕时间。

不同时间基准必须有明确映射关系。

不得简单地把系统当前时间当成视频播放时间。

12.4 时钟失效

时钟失效时：

- 暂停或调整调度。
- 保留字幕记录。
- 记录时钟异常。
- 等待时间基准恢复。
- 重建显示队列。

12.5 队列重建

重建时根据：

- 当前 sessionId。
- 当前 generation。
- 当前媒体时间。
- 有效字幕记录。
- 当前显示模式。

重新计算需要显示的字幕任务。

不得直接把历史全部字幕一次性显示出来。

---

十三、字幕显示接口

13.1 SubtitleDisplayBackend

建议接口：

interface SubtitleDisplayBackend {

    void initialize(DisplayConfig config);

    void show(SubtitleDisplayData data);

    void update(SubtitleDisplayData data);

    void hide();

    void setMode(SubtitleDisplayMode mode);

    void setStyle(SubtitleStyle style);

    void release();

    DisplayState getState();
}

13.2 显示数据

SubtitleDisplayData
 ├── subtitleId
 ├── sessionId
 ├── generation
 ├── englishText
 ├── chineseText
 ├── startTimeUs
 ├── endTimeUs
 └── displayMode

显示层不得自行调用 ASR 或翻译引擎。

13.3 显示模式

ENGLISH_ONLY
CHINESE_ONLY
BILINGUAL
OFF

总开关关闭时，所有 AI 字幕必须隐藏。

13.4 显示后端

允许实现不同显示后端：

- SystemOverlayBackend。
- AccessibilityOverlayBackend。
- CompatibilityOverlayBackend。

它们只是统一接口的不同实现。

不允许建立多套字幕记录和调度系统。

13.5 显示异常

显示异常时：

- 隐藏或释放异常窗口。
- 保留字幕记录。
- 保留识别状态。
- 恢复后重建有效显示内容。

---

十四、线程模型

线程设计必须保障实时音频链路。

不能让耗时任务占用音频处理线程。

14.1 逻辑任务类别

建议分为：

任务类别| 主要工作
Audio Input| 音频接入
Audio Processing| 音频转换和分帧
ASR| 英文语音识别
Translation| 中文翻译
Subtitle Storage| 字幕数据写入
Scheduler| 时间调度
Presentation| 字幕显示
Monitoring| 状态监控

14.2 线程原则

- 音频输入线程不得执行模型推理。
- 音频处理线程不得执行数据库重操作。
- ASR 线程不得等待中文翻译。
- 翻译线程不得阻塞 ASR。
- 显示线程不得执行耗时推理。
- 监控线程不得影响实时音频处理。

14.3 线程数量

线程数量不能提前随意固定。

必须通过目标设备测试确定。

尤其需要验证：

- ASR 与翻译并行时的 CPU 占用。
- 原生推理线程数量。
- 音频处理延迟。
- 内存峰值。
- 播放卡顿情况。

14.4 线程异常

线程异常必须被统一监控。

单个翻译任务异常不得导致整个字幕系统退出。

---

十五、队列设计

系统所有持续增长的队列必须有容量限制。

15.1 音频队列

保存待处理音频帧。

要求：

- 有界。
- 支持丢帧统计。
- 支持会话隔离。
- 支持异常清理。

15.2 ASR 结果队列

管理识别结果和字幕修订。

要求：

- 临时结果合并。
- 稳定结果优先保存。
- 防止重复字幕。
- 防止旧结果污染新会话。

15.3 翻译队列

要求：

- 有界。
- 独立于 ASR。
- 任务去重。
- 超时取消。
- 必要重试。
- 优先处理仍然有效的字幕。

15.4 显示调度队列

要求：

- 可清空。
- 可重建。
- 只保存必要调度信息。
- 不承担字幕永久存储职责。

15.5 队列拥塞处理

发生拥塞时，优先保护：

1. 音频输入。
2. 英文识别。
3. 英文字幕记录。
4. 英文字幕显示。
5. 中文翻译。

不得通过删除有效英文字幕来缓解翻译积压。

---

十六、统一事件机制

模块之间应使用明确事件或接口通知状态变化。

建议事件：

AUDIO_INPUT_STARTED
AUDIO_INPUT_STOPPED
AUDIO_FRAME_RECEIVED
AUDIO_INPUT_ERROR

SESSION_STARTED
SESSION_PAUSED
SESSION_RESUMED
SESSION_SEEKED
SESSION_ENDED

ASR_PARTIAL_RESULT
ASR_STABLE_RESULT
ASR_FINAL_RESULT
ASR_ERROR

TRANSLATION_QUEUED
TRANSLATION_STARTED
TRANSLATION_SUCCEEDED
TRANSLATION_FAILED
TRANSLATION_CANCELLED

SUBTITLE_CREATED
SUBTITLE_UPDATED
SUBTITLE_SCHEDULED

CLOCK_INVALID
CLOCK_RECOVERED

DISPLAY_STARTED
DISPLAY_UPDATED
DISPLAY_HIDDEN
DISPLAY_ERROR

SERVICE_STARTED
SERVICE_STOPPED
SERVICE_CRASHED
SERVICE_RECOVERED

所有会话相关事件必须携带适用的 sessionId 和 generation。

字幕相关事件还必须携带 subtitleId 和必要的版本信息。

事件处理必须避免无限循环和重复提交。

---

十七、服务生命周期设计

17.1 系统启动

系统启动完成后：

1. 初始化 LiveSub AI 管理服务。
2. 检查配置。
3. 检查存储。
4. 检查系统音频接入能力。
5. 检查核心引擎。
6. 检查模型和运行时状态。
7. 初始化字幕显示服务。
8. 进入待命状态。

17.2 播放开始

检测到有效音频输入后：

1. 建立会话。
2. 初始化音频缓冲。
3. 启动音频处理。
4. 启动英文识别。
5. 启动字幕记录流程。
6. 按需启动中文翻译。
7. 启动字幕调度和显示。

17.3 播放结束

1. 停止当前音频输入。
2. 结束识别任务。
3. 处理已完成的字幕。
4. 取消无效翻译任务。
5. 清理当前显示队列。
6. 隐藏字幕。
7. 释放不再需要的资源。
8. 返回待命状态。

17.4 服务重启

服务重启必须重新确认：

- 当前播放来源。
- 当前播放状态。
- 当前会话有效性。
- 当前音频时间基准。
- 当前模型状态。

不能仅凭数据库中存在旧 sessionId 就认定会话仍然有效。

---

十八、故障隔离和恢复机制

18.1 音频接入故障

处理：

- 标记输入异常。
- 记录错误原因。
- 保留已保存字幕。
- 尝试恢复音频来源。
- 重新建立有效输入状态。

18.2 ASR 故障

处理：

- 停止无效推理任务。
- 检查音频输入和模型状态。
- 保留已经生成的字幕。
- 恢复识别任务。

18.3 翻译故障

处理：

- 结束失败任务。
- 标记翻译状态。
- 保留英文字幕。
- 按策略重试。
- 不影响英文识别和显示。

18.4 调度故障

处理：

- 清理异常调度队列。
- 保留字幕记录。
- 重新获取有效时间基准。
- 重建显示队列。

18.5 显示故障

处理：

- 释放异常窗口。
- 重新初始化显示后端。
- 根据有效字幕记录恢复显示。

18.6 核心进程故障

处理：

1. 记录崩溃信息。
2. 重新初始化核心引擎。
3. 检查持久化字幕。
4. 清理无效临时任务。
5. 检查音频来源。
6. 创建或恢复有效会话。
7. 重建必要的调度和显示状态。

故障恢复不能依赖所有内存状态都仍然存在。

---

十九、VoxNexus 翻译能力集成设计

LiveSub AI 与 VoxNexus-TV-Translator 保持独立项目。

建议建立独立适配层。

技术评估顺序：

1. 检查 VoxNexus 翻译核心与应用界面的依赖关系。
2. 确认模型运行时和 JNI 依赖。
3. 检查 ARM32 兼容性。
4. 检查 Android 9 兼容性。
5. 检查模型内存峰值。
6. 检查推理调用方式。
7. 确认是否可以作为独立库或 JNI 模块复用。
8. 确认许可证和分发要求。
9. 在 LiveSub AI 中通过 TranslationEngine 适配。

如果不能直接复用应用内部代码，应优先抽取可复用的翻译核心。

不能为了集成翻译而破坏 VoxNexus 已经稳定的独立项目。

不得把 VoxNexus 应用启动作为 LiveSub AI 的运行前提。

---

二十、资源管理

20.1 统一资源管理器

建议建立统一 ResourceManager。

负责监控和协调：

- CPU。
- 内存。
- 模型加载。
- 模型释放。
- 音频缓冲。
- ASR 任务。
- 翻译任务。
- 显示资源。
- 系统温度。

20.2 资源优先级

最高优先级：

音频接入与处理。

第二优先级：

英文识别和英文字幕记录。

第三优先级：

英文字幕显示。

第四优先级：

中文翻译。

第五优先级：

非必要缓存和辅助任务。

20.3 模型管理

模型加载必须具备：

- 加载状态。
- 加载失败处理。
- 内存检查。
- 运行状态检查。
- 释放机制。
- 重新加载机制。

模型大小不能代替实际内存测量。

20.4 内存预算

不能在未实测的情况下承诺 ASR 和翻译模型可以同时常驻。

必须分别测量：

- ASR 单独运行内存。
- 翻译单独运行内存。
- 两者并行内存。
- 音频缓冲占用。
- 显示和系统服务占用。
- 长时间运行后的内存变化。

根据实测结果决定模型加载和并行策略。

20.5 资源不足策略

资源不足时：

1. 优先保证音频输入。
2. 优先保证英文识别。
3. 保证英文字幕记录。
4. 保证英文字幕显示。
5. 降低或暂停中文翻译负载。
6. 释放非必要缓存。

任何资源管理策略都不能以删除有效英文字幕作为正常处理方式。

---

二十一、配置管理

配置应当集中管理。

建议配置项目：

LiveSubConfig
 ├── subtitleEnabled
 ├── displayMode
 ├── englishEnabled
 ├── chineseEnabled
 ├── fontSize
 ├── subtitlePosition
 ├── backgroundOpacity
 ├── audioSourceMode
 ├── speechModelConfig
 ├── translationModelConfig
 └── resourcePolicy

默认显示模式建议：

BILINGUAL

字幕总开关默认开启。

用户可以在设置界面调整。

配置修改不能造成正在运行的会话状态异常。

模型配置改变时，应通过受控流程重新加载模型。

---

二十二、日志与诊断

所有关键模块必须输出结构化诊断信息。

建议记录：

- 时间。
- 模块。
- 事件类型。
- sessionId。
- generation。
- subtitleId（适用时）。
- 错误码。
- 处理耗时。
- 当前状态。

关键监控指标：

audio_input_rate
audio_frame_dropped
audio_buffer_usage
audio_processing_latency

asr_processing_latency
asr_result_count
asr_error_count

translation_queue_size
translation_latency
translation_error_count

subtitle_record_count
scheduler_queue_size
scheduler_rebuild_count

display_error_count
service_restart_count

cpu_usage
memory_usage
temperature

日志必须有大小限制和清理策略。

默认不应无限记录原始音频或完整私人字幕内容。

---

二十三、测试策略

测试必须分层进行。

23.1 接口测试

验证：

- AudioInput。
- SpeechEngine。
- TranslationEngine。
- SubtitleRepository。
- SubtitleScheduler。
- SubtitleDisplayBackend。

23.2 数据和状态测试

验证：

- 会话标识。
- 代次隔离。
- 字幕版本。
- 翻译状态。
- 调度队列重建。
- 旧异步回调拒绝。

23.3 故障测试

必须模拟：

- 音频输入中断。
- ASR 失败。
- 翻译失败。
- 翻译超时。
- 翻译取消。
- 显示服务崩溃。
- 核心服务重启。
- 时钟失效。
- 播放跳转。
- 会话切换。

特别验收：

中文翻译发生任何故障时，已经生成的英文字幕必须继续正常保留和显示。

23.4 设备测试

必须在 CM311-1SA / S905L3A-B、Android 9、ARM32、2GB RAM 目标设备上验证。

测试：

- 模型加载。
- 音频输入。
- 识别延迟。
- 翻译延迟。
- 内存峰值。
- CPU 占用。
- 温度。
- 视频播放流畅度。
- 字幕覆盖。
- 长时间运行。
- 服务恢复。

---

二十四、待验证技术清单

以下内容尚不能标记为已实现或已验证：

项目| 当前状态
系统级音频采集| 待验证
系统音频特权部署| 待验证
系统启动和后台服务机制| 待验证
共享内存环形缓冲区| 设计已确定，具体实现待验证
Binder/AIDL 控制协议| 设计方向已确定，具体实现待验证
播放器通用音频接入| 接口设计待实现
ASR 最终模型| 待选型和设备测试
ASR ARM32 推理能力| 待验证
VoxNexus 翻译核心集成| 待验证
ASR 与翻译并行运行| 待验证
字幕数据库| 待选型和测试
系统字幕窗口| 待验证
全屏视频覆盖| 待验证
最终线程数量| 待测试
最终内存预算| 待测试
长时间稳定性| 待测试

技术状态必须准确标记：

- 已实现。
- 已验证。
- 部分验证。
- 待验证。
- 计划实现。

不能把设计完成误写为代码实现完成。

---

二十五、技术设计变更管理

技术实现发生变化时，必须检查：

1. 是否改变核心架构原则。
2. 是否影响其他模块接口。
3. 是否影响 Android 9。
4. 是否影响 ARM32。
5. 是否影响 2GB RAM 资源预算。
6. 是否影响英文字幕优先机制。
7. 是否影响翻译故障隔离。
8. 是否影响字幕记录和调度分离。
9. 是否影响播放器兼容接口。
10. 是否需要数据迁移。

如果改变核心架构原则，必须先更新 ARCHITECTURE_DECISIONS.md。

如果只改变模块内部实现，也必须保证公开接口和整体行为保持一致。

所有重要变更必须保留变更原因和测试结果。

---

二十六、最终技术验收标准

LiveSub AI 必须最终达到以下标准：

1. 系统音频能够独立接入。
2. 兼容播放器能够直接供音。
3. 两种输入共用同一字幕引擎。
4. 英文语音能够实时识别。
5. 英文字幕能够独立保存和显示。
6. 中文翻译能够异步执行。
7. 翻译失败不影响英文字幕。
8. 字幕记录不依赖显示调度队列。
9. 音频时钟异常不导致字幕记录丢失。
10. 旧会话任务不能污染新会话。
11. 字幕显示独立于播放器控件。
12. 支持四种字幕显示模式。
13. 服务异常后能够恢复。
14. 在目标 ARM32 电视盒上能够稳定运行。
15. 长时间播放时资源占用可控。

最终原则：系统音频入口、播放器音频入口、识别、翻译、字幕数据、时间调度和显示必须从一开始形成完整技术体系。实现顺序可以分阶段，但不能通过临时简化破坏最终架构。

---

本文件是 LiveSub AI 的正式技术设计规范。

ARCHITECTURE.md 定义整体架构。

ARCHITECTURE_DECISIONS.md 记录架构决策及其理由。

TECHNICAL_DESIGN.md 定义具体技术接口和实现约束。

三份文件共同构成 LiveSub AI 的正式技术基线。
