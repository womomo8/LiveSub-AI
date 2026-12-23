LiveSub AI — 音频时间轴规范

- 项目：LiveSub AI
- 文件："AUDIO_TIMELINE_SPEC.md"
- 版本：1.0
- 状态：技术规范提案，待仓库提交
- 适用设备：CM311-1SA / S905L3A-B
- 目标系统：Android 9 / API 28 / ARM32
- 依据：ARCHITECTURE.md 2.0、TECHNICAL_DESIGN.md 2.0、ARCHITECTURE_DECISIONS.md 1.0

---

一、目的

本规范统一 LiveSub AI 从音频采集、音频预处理、语音识别到字幕记录的时间轴定义。

解决以下问题：

1. 音频帧时间戳没有明确到样本位置。
2. 音频队列丢帧后，后续音频仍可能被当作连续音频处理。
3. 48kHz 到 16kHz 转换没有完整的样本位置映射。
4. FIR 滤波器存在延迟，不能忽略其时间影响。
5. Sherpa token 时间戳可能缺失，且时间戳起点语义尚未完全确认。
6. partial 和 final 识别结果需要对应同一段音频。
7. 音频时间映射失效时，不能丢弃已经生成的英文字幕。

本规范只定义时间轴和数据约束，不代表相关功能已经实现。

二、基本原则

2.1 时间基准

系统必须区分：

- "elapsedRealtime"：Android 系统单调时间。
- "captureArrivalTime"：音频块读取完成后记录的时间。
- "sourceSamplePosition"：原始音频采样位置。
- "asrSamplePosition"：送入识别器的采样位置。
- "tokenTimestamp"：识别器提供的 token 时间信息。
- "mediaTime"：未来播放器可能提供的媒体播放时间。

不得把这些时间直接混为一谈。

2.2 样本位置优先

音频时间轴首先以采样位置和采样率定义。

系统单调时间负责建立样本位置与实际运行时间之间的映射。

不能只依赖每个音频块的到达时间推算所有字幕时间。

2.3 字幕可靠性

时间戳缺失、时间映射失效、音频发生缺口，都不能成为删除有效英文识别结果的理由。

时间信息不足时，可以降低同步精度，但必须保留英文字幕内容。

2.4 原始音频保护

原始采集音频不得因为 ASR 输入格式要求而被修改。

48kHz 双声道到 16kHz 单声道的转换只能发生在预处理层。

不得为了方便时间映射而改变原始音频采集质量。

三、原始音频时间轴

3.1 AudioFrame 必须保留的信息

AudioFrame 是所有音频来源进入 LiveSub AI 后使用的统一原始音频数据单元。

系统音频和播放器音频必须遵循同一数据契约，不得各自定义不同的核心音频帧结构。

统一字段：

字段 | 类型 | 含义
sessionId | String | 播放会话唯一标识
generation | long | 会话代次
sourceId | String | 音频来源标识
sequence | long | 当前来源内递增的音频块序号
timelineSegmentId | String | 连续音频时间段标识
timestampUs | long | AudioRecord 或音频来源读取完成时的 elapsedRealtime 单调时钟时间
sampleRate | int | 原始音频采样率
channels | int | 原始音频声道数
encoding | AudioEncoding | 原始音频编码格式
sampleCount | int | 当前音频块每声道的采样帧数
sourceSampleFrameIndex | long | 当前音频块首采样帧在所属时间段内的位置
discontinuity | boolean | 当前音频块是否标记时间轴不连续
discontinuityReason | String | 时间轴不连续原因；无缺口时为空
data | byte[] 或 short[] | 原始音频数据，具体类型由 encoding 决定

字段约束：

1. sessionId 和 generation 必须共同用于隔离播放会话。
2. sourceId 用于区分系统音频和播放器音频来源。
3. sequence 用于检测丢帧、重复帧和乱序。
4. timelineSegmentId 表示连续音频时间段，不等同于 ASR segmentId。
5. timestampUs 只表示读取完成附近的单调时钟时间，不代表硬件首样本时间或媒体播放时间。
6. sourceSampleFrameIndex 表示每声道采样帧位置，不是 PCM 数组元素位置。
7. sampleCount 表示每声道采样帧数，不是交错 PCM 数组中的 short 数量。
8. 同一 timelineSegmentId 内，连续音频块的采样位置必须连续。
9. 发生音频缺口、来源切换或时间轴重建时，必须建立新的 timelineSegmentId。
10. 原始音频 data 不得被预处理器直接修改。
11. 无法确定时间信息时必须明确标记，不得伪造时间戳或采样位置。

采样位置计算：

当前块结束位置：

P_end = sourceSampleFrameIndex + sampleCount

下一个连续音频块的起始位置必须等于前一个块的结束位置。

音频采样帧数量必须按每声道计算。

例如：

48kHz、双声道、4096 个 short：

- PCM short 数量：4096。
- 声道数：2。
- 每声道采样帧数：2048。
- 音频时长：约 42.67ms。

AudioFrame 是原始音频数据契约。

预处理采样映射必须由独立的 PreprocessTimelineMapping 表达，不得把预处理后的采样位置覆盖原始采样位置。

3.2 采样位置

每个连续音频时间段必须建立独立的采样位置计数。

设：

- (F)：原始采样率。
- (N)：当前音频块每声道采样帧数。
- (P)：当前块首采样帧位置。

则当前块结束位置为：

[
P_{end}=P+N
]

下一个连续音频块的起始位置必须等于前一个块的结束位置。

不得把 PCM short 数量直接当作采样帧位置。

3.3 单调时钟锚点

当前 Android 9 采集实现使用：

"SystemClock.elapsedRealtimeNanos() / 1000L"

该时间是在 "AudioRecord.read()" 成功返回后取得。

因此它表示读取完成附近的时间，不是已经证明的硬件首样本时间。

必须分别保存：

- 读取完成时间。
- 音频块采样帧数量。
- 采样率。
- 推算的块首时间。
- 时间锚点质量。

可以使用以下估算：

[
T_{start}\approx T_{readEnd}-\frac{N}{F}\times10^6
]

但必须标记为估算值，不能冒充硬件精确时间。

未来如果目标设备支持并通过验证，可以使用 AudioRecord 硬件时间戳建立更准确的锚点。

3.4 时间映射

在同一连续时间段内：

[
T(P)=T_0+\frac{P-P_0}{F}\times10^6
]

其中：

- (P_0)：时间锚点对应的采样位置。
- (T_0)：锚点对应的 elapsedRealtime 微秒。
- (F)：原始采样率。

如果发生音频缺口，必须建立新的时间段和新的映射锚点。

禁止跨越缺口继续使用旧映射。

四、音频缺口和丢帧处理

4.1 缺口检测

必须利用以下信息检测输入不连续：

- sequence 是否连续。
- sampleCount 是否有效。
- sourceSampleFrameIndex 是否连续。
- sessionId 是否一致。
- generation 是否一致。
- 上游队列是否发生丢帧。

4.2 音频缺口的来源

至少需要识别：

1. 采集层异常。
2. 音频帧队列丢弃旧块。
3. 音频处理线程未能及时消费。
4. ASR 输入队列拒绝音频块。
5. 输入来源切换。
6. 音频采集服务异常恢复。

不能只统计丢帧数量，而不把缺口传递给下游。

4.3 缺口处理规则

检测到缺口时：

1. 记录缺口位置和原因。
2. 结束当前连续音频时间段。
3. 不得把缺口两侧音频伪装成连续数据。
4. 清理或重置预处理器的历史滤波状态。
5. 处理缺口前已经产生的识别结果。
6. 根据识别引擎能力结束或重建识别段。
7. 为后续音频建立新的时间段。
8. 保留之前已经生成的英文字幕。

缺口之前的有效英文字幕不能因为后续识别器重置而被删除。

4.4 队列丢帧

队列仍然必须有界。

队列满时可以根据实时性策略丢弃音频，但必须把丢弃事件传递给音频处理层。

不能只依靠 "droppedCount()" 统计总量。

当前实现中的队列会丢弃最旧音频块。未来必须让消费者能够确定实际缺失的序号范围。

ASR 自身拒绝音频块也属于时间轴缺口，必须与采集队列丢帧采用统一的下游处理规则。

五、预处理时间映射

5.1 输入与输出

当前目标转换：

- 输入：48kHz 双声道 PCM16。
- 输出：16kHz 单声道 Float。
- 降采样比例：3:1。

原始音频帧必须保持不变。

预处理器必须同时维护：

- 输入采样帧位置。
- 输出采样位置。
- 输入采样率。
- 输出采样率。
- 降采样相位。
- FIR 滤波器延迟。
- 滤波器预热状态。
- 时间段标识。

5.2 FIR 延迟

当前实现采用 15 tap FIR。

如果滤波器系数对称，其理论群延迟为：

[
D=\frac{15-1}{2}=7
]

即输入采样域中的 7 个采样帧。

在48kHz下：

[
D_t=\frac{7}{48000}\times10^6
\approx145.83\ \mu s
]

实际输出样本对应的输入采样位置，还取决于降采样相位和实现中的样本索引约定。

因此不能只凭 15 tap 就直接给所有输出样本加减固定延迟。

实现必须明确记录：

- FIR 系数和版本。
- 降采样相位。
- 输出样本对应的输入采样位置。
- 滤波器群延迟。
- 预热阶段的处理规则。

不得重复补偿同一段滤波延迟。

5.3 预热和重置

预处理器在新时间段开始时必须初始化滤波历史。

发生音频缺口时，不得继续使用缺口之前的滤波历史。

重置后必须重新记录：

- 输入起始位置。
- 输出起始位置。
- 降采样相位。
- 滤波器预热状态。

预热阶段是否输出样本，必须在实现和测试中明确，不能让时间映射默默跳过样本。

5.4 映射要求

每批输出 FloatArray 必须能够追溯到：

- 所属 sessionId。
- generation。
- sourceId。
- 连续时间段标识。
- 输入采样位置范围。
- 输出采样位置范围。
- 对应的时间锚点。

不能只把 "float[]" 和最近一次音频块的 timestamp 传给 ASR。


六、ASR 输入时间轴

6.1 ASR 累计采样位置

每个连续 ASR 输入流必须维护独立的累计样本位置。

设：

- F_ASR：ASR 输入采样率。
- M：当前提交给识别器的样本数量。
- A_start：当前批次首样本位置。
- A_end：当前批次结束位置。

则：

A_end = A_start + M

当前目标采样率为：

F_ASR = 16000

ASR 输入采样位置必须能够追溯到所属的原始音频时间段和预处理映射。

ASR 输入位置不能代替原始音频采样位置。

6.2 ASR 输入队列

ASR 队列满载、拒绝音频块或取消音频任务时，必须记录受影响的输入样本位置范围。

后续音频不能继续被视为与之前的 ASR 输入连续。

发生缺口时，必须通知识别引擎结束或重建当前识别片段。

6.3 两种不同的时间段身份

系统必须严格区分以下两个标识：

timelineSegmentId：

- 表示连续音频时间段。
- 由音频时间轴管理层维护。
- 用于关联原始音频采样位置、预处理映射和时间锚点。
- 音频发生缺口或时间轴重建时，应建立新的时间段身份。

segmentId：

- 表示连续 ASR 识别片段。
- 由识别结果生命周期管理层维护。
- 用于关联同一识别片段的 PARTIAL、STABLE 和 FINAL 结果。
- 同一个识别片段的文本修订必须保持相同 segmentId。
- 识别片段结束后，后续识别必须使用新的 segmentId。

两者不是同一个概念，不得互相替代。

一个 timelineSegmentId 可以关联一个或多个 segmentId。

一个 segmentId 必须明确关联其所属的 timelineSegmentId；无法确定时必须标记不可用，不得伪造。

6.4 会话身份

所有 ASR 输入和识别结果必须保留：

- sessionId
- generation
- timelineSegmentId
- segmentId（识别结果产生后）

sessionId 和 generation 负责会话及代次隔离。

timelineSegmentId 负责连续音频时间段管理。

segmentId 负责连续 ASR 识别片段管理。

不得使用 segmentId 代替 sessionId 或 generation。

6.5 音频不连续时的身份处理

发生以下情况时，必须重新评估当前时间段和识别片段：

- 原始音频采集发生缺口。
- 音频队列丢帧。
- ASR 输入队列拒绝音频。
- 音频来源发生切换。
- 预处理器时间轴重建。
- 识别流需要重新建立。

处理要求：

1. 结束缺口之前的连续音频时间段。
2. 按识别引擎能力处理当前未封存的识别结果。
3. 正确封存已经完成的识别片段。
4. 为后续连续音频建立新的 timelineSegmentId。
5. 为后续识别片段建立新的 segmentId。
6. 保持当前有效 sessionId 和 generation。
7. 保留缺口之前已经产生的有效英文字幕。

不得把缺口两侧的音频合并成一个连续时间段。

不得因为识别流重建而删除之前已经生成的英文字幕。

6.6 识别结果关联

SpeechResult 必须携带：

- sessionId
- generation
- timelineSegmentId
- segmentId
- revision
- text
- stability
- isFinal
- captureArrivalTimeUs

其中：

- timelineSegmentId 表示连续音频时间段身份。
- segmentId 表示连续识别片段身份。
- revision 表示同一识别片段内部的文本修订版本。
- captureArrivalTimeUs 表示音频采集到达时间，不是媒体播放时间。

SpeechResult 的完整字段和生命周期规则以 ASR_RESULT_CONTRACT.md 为准。

时间轴映射完成后，形成 SpeechTimelineResult。

SpeechTimelineResult 必须保留原始识别结果的会话身份、时间段身份、识别片段身份、文本、状态和 revision，并补充经过验证或明确标记质量的时间信息。

具体时间映射规则以本文件前述章节和 ASR_RESULT_CONTRACT.md 为准。


七、Sherpa 识别时间戳

7.1 可选字段

Sherpa 的 token timestamps 可能存在，也可能缺失。

必须支持：

- timestamps 有效。
- timestamps 缺失。
- timestamps 数量与 tokens 不一致。
- timestamps 数值无效。
- timestamps 时间锚点尚未确认。

任何情况下都不能因为时间戳不可用而丢弃有效英文文本。


7.2 Token 数据

SpeechResult 原始识别结果应尽可能保留：

- text。
- tokens。
- tokenTimestampsSeconds。
- tokenTimestampOrigin。
- tokenTimestampValidity。
- segmentId。
- sessionId。
- generation。
- recognition revision。
- isFinal。

tokenTimestampsSeconds 的单位为秒，必须保留识别引擎提供的原始时间戳。

tokenTimestampOrigin 表示原始时间戳的来源及时间语义。

tokenTimestampValidity 表示原始 token 与时间戳数组的数据有效性。

tokenTimestampAnchorStatus 不属于 SpeechResult 原始识别字段，只属于时间轴增强后的 SpeechTimelineResult。

tokenTimestampAnchorStatus 独立表示原始时间戳能否可靠地映射到音频采样位置或绝对时间。

如果底层 API 没有提供某个原始字段，必须明确标记不可用，不得伪造。

7.3 时间戳锚点

在固定版本 Sherpa v1.12.40 中，必须进一步核实 tokenTimestampsSeconds 的相对时间起点及其与输入音频采样位置的对应关系。

在没有源码或设备测试证据之前：

- 不得认为它相对于系统开机时间。
- 不得认为它相对于 elapsedRealtime。
- 不得认为它一定相对于整个 session 开始。
- 不得认为 endpoint reset 后一定从零开始。
- 不得直接转换为绝对字幕时间。
- 不得仅凭时间戳数值有效，就认为时间锚点已经验证。

时间轴增强阶段必须为 tokenTimestampAnchorStatus 明确设置以下状态：

- VERIFIED：对应关系已经通过源码核实和必要测试验证。
- UNVERIFIED：时间戳存在，但其时间锚点或对应关系尚未验证。
- UNAVAILABLE：没有可用的时间戳或无法建立对应关系。

只有 VERIFIED 的时间戳，才允许参与正式绝对时间换算。

tokenTimestampAnchorStatus 不得替代 tokenTimestampOrigin 或 tokenTimestampValidity。

7.4 Token 时间范围

一个 token 的时间戳不等于已经获得完整的 token 起止区间。

Sherpa 只提供单个时间点时：

- 不得伪造精确 token duration。
- 可以结合后续 token、endpoint 和音频范围推导字幕区间。
- 推导值必须标记为估算。
- 必须保留原始 token 时间戳。
- 任何映射后的采样位置或绝对时间都必须使用独立字段，不得覆盖 tokenTimestampsSeconds。

八、partial 与 final 识别结果

8.1 结果修订

流式识别会反复更新当前文本。

同一识别片段的 partial 结果必须更新同一字幕候选记录。

不能每收到一次 partial 就无条件创建一条新字幕。

8.2 版本管理

每次有效文本变化必须增加 revision。

final 结果应封存对应识别片段。

如果 final 与最后一个 partial 相同，也必须正确完成封存，不能重复创建字幕。

8.3 时间信息

partial 结果的时间范围允许随着识别更新而修订。

final 结果生成后，应保存最终确认的文本和时间范围。

时间范围暂时无法确认时，可以保留文本并标记时间质量，不得删除英文字幕。

九、字幕时间质量

字幕时间信息必须能够表达质量等级。

建议：

状态| 含义
HARDWARE_ANCHORED| 使用已验证的硬件音频时间锚点
MONOTONIC_ESTIMATED| 使用 elapsedRealtime 和采样位置估算
SAMPLE_RELATIVE| 只有采样位置，尚无可靠绝对时间
TOKEN_UNVERIFIED| token 时间戳锚点尚未验证
DISCONTINUOUS| 音频时间段存在缺口
INVALID| 时间信息不可使用

时间质量不能代替字幕文本状态。

字幕文本有效但时间无效时，仍然必须保留字幕记录。

十、故障隔离

以下异常不得导致英文字幕丢失：

- token timestamps 缺失。
- token timestamps 无效。
- 时间锚点未验证。
- 预处理时间映射失败。
- 音频队列丢帧。
- ASR 队列拒绝音频。
- 音频时间段重新建立。
- 时钟暂时不可用。
- 中文翻译失败。

系统应分别处理字幕内容和字幕显示同步。

时间同步失败时，可以暂缓显示或采用经过明确标记的备用显示策略，但不得删除字幕记录。

十一、目标数据结构

以下是逻辑数据合同，不要求一次性实现所有字段。

11.1 AudioTimelineAnchor

- sessionId
- generation
- sourceId
- timelineSegmentId
- sampleRate
- sampleFrameIndex
- elapsedRealtimeUs
- anchorQuality
- uncertaintyUs

11.2 AudioBlockTimeline

- sessionId
- generation
- sourceId
- sequence
- timelineSegmentId
- sourceSampleFrameIndex
- sampleCount
- readCompletedElapsedRealtimeUs
- estimatedStartElapsedRealtimeUs
- discontinuity
- discontinuityReason

11.3 PreprocessTimelineMapping

PreprocessTimelineMapping 表示一批预处理输出样本与原始音频采样位置之间的映射关系。

它必须能够独立关联所属会话、音频来源和连续时间段。

字段：

- sessionId：所属播放会话。
- generation：所属会话代次。
- sourceId：原始音频来源。
- sequence：对应原始音频块序号。
- timelineSegmentId：所属连续音频时间段。
- captureArrivalTimeUs：原始音频块读取完成时的单调时钟时间。
- inputSampleRate：原始输入采样率。
- outputSampleRate：预处理输出采样率。
- inputStartSample：本批原始输入采样起始位置。
- inputEndSample：本批原始输入采样结束位置，不包含该位置。
- outputStartSample：本批 ASR 输出采样起始位置。
- outputEndSample：本批 ASR 输出采样结束位置，不包含该位置。
- firstOutputSourceSampleIndex：首个输出样本对应的原始输入采样中心位置。
- lastOutputSourceSampleIndex：最后一个输出样本对应的原始输入采样中心位置。
- decimationPhase：本批输出使用的降采样相位；没有输出样本时必须明确标记不可用。
- filterGroupDelaySamples：滤波器群延迟，单位为输入采样帧。
- warmupSamplesSkipped：本批因滤波器预热而跳过的输入采样帧数量。
- warmupState：滤波器预热状态。
- discontinuity：本批是否处于音频不连续后的重新处理阶段。
- mappingQuality：采样位置映射质量。

字段约束：

1. 所有身份字段必须与对应原始音频块一致。
2. inputStartSample 和 inputEndSample 使用原始输入采样位置。
3. outputStartSample 和 outputEndSample 使用 ASR 输出采样位置。
4. 输入和输出采样位置不得混用。
5. 输入、输出范围采用左闭右开的区间定义。
6. firstOutputSourceSampleIndex 和 lastOutputSourceSampleIndex 表示滤波器补偿后的输入采样中心位置，不是输出采样位置。
7. filterGroupDelaySamples 必须明确使用输入采样帧作为单位。
8. warmupSamplesSkipped 必须记录实际跳过的输入采样帧数量。
9. 音频不连续后必须重新建立映射，不得跨越缺口继续使用旧映射。
10. 没有有效输出样本时，不得伪造首尾输出映射位置。
11. mappingQuality 只描述采样映射的可靠程度，不代表绝对时间锚点已经验证。

时间关系：

PreprocessTimelineMapping 负责建立：

原始输入采样位置
        ↓
预处理输出采样位置

AudioTimelineAnchor 负责建立：

原始输入采样位置
        ↓
elapsedRealtime 单调时钟

两者结合后，时间轴处理层才能计算经过质量标记的绝对时间。

预处理映射本身不得把采样位置直接解释为媒体播放时间。



11.4 SpeechTimelineResult

逻辑字段：

- sessionId
- generation
- timelineSegmentId
- segmentId
- revision
- sourceId
- text
- stability
- isFinal
- captureArrivalTimeUs
- tokens
- tokenTimestampsSeconds
- tokenTimestampOrigin
- tokenTimestampValidity
- tokenTimestampAnchorStatus
- startTimeUs
- endTimeUs
- timeQuality

字段语义：

- 原始识别身份、文本和状态必须从 SpeechResult 保留。
- captureArrivalTimeUs 保留原始采集到达时间，仅用于追溯和诊断。
- tokens 保留原始识别 token。
- tokenTimestampsSeconds 保留原始 ASR 秒级时间戳，不得覆盖或改写。
- tokenTimestampOrigin 保留原始时间戳来源及时间语义。
- tokenTimestampValidity 保留原始 token 时间戳数组的有效性。
- tokenTimestampAnchorStatus 独立表示原始时间戳与音频采样位置或绝对时间之间的对应关系是否已经验证。

tokenTimestampAnchorStatus 使用以下状态：

- VERIFIED：对应关系已经通过源码核实和必要测试验证。
- UNVERIFIED：时间戳存在，但其时间锚点或对应关系尚未验证。
- UNAVAILABLE：没有可用的时间戳或无法建立对应关系。

tokenTimestampAnchorStatus、tokenTimestampOrigin 和 tokenTimestampValidity 必须分别管理，三者不能互相替代。

startTimeUs 和 endTimeUs 表示时间轴处理层生成的字幕时间范围。

timeQuality 表示整体字幕时间范围的质量。

原始 token 时间戳与映射后的采样位置、绝对时间属于不同数据。

未来如果需要增加映射后的 token 采样位置或绝对时间，必须使用独立字段，明确单位、时间基准和映射质量，不得复用 tokenTimestampsSeconds。

SpeechTimelineResult 必须保留 SpeechResult 的原始识别身份、文本状态和 Token 原始数据。

时间信息不可用时，必须明确标记，不得伪造时间，也不得因此丢弃有效英文文本。

当前仓库尚未实现独立的 SpeechTimelineResult 数据类。本节定义的是目标时间轴增强结果契约，不代表该类已经实现或时间映射已经完成。

十二、测试与验收

所有关键时间映射必须经过单元测试和目标设备验证。

12.1 原始采样位置

- [ ] 连续音频块采样位置连续。
- [ ] 双声道 PCM 的采样帧数量计算正确。
- [ ] 不同块大小不会导致时间轴错误。
- [ ] 采样位置不会因队列消费速度变化而改变。

12.2 丢帧

- [ ] 音频队列丢弃旧块能够被发现。
- [ ] ASR 队列拒绝音频能够被发现。
- [ ] 缺口前后时间段不会错误拼接。
- [ ] 缺口之前的英文字幕保留。
- [ ] 缺口之后能够重新建立时间映射。

12.3 预处理

- [ ] 48kHz 到 16kHz 的采样位置映射正确。
- [ ] FIR 延迟补偿没有重复计算。
- [ ] 降采样相位能够正确记录。
- [ ] 预热阶段处理正确。
- [ ] 重置后不会残留旧滤波历史。
- [ ] 原始音频不受预处理修改。

12.4 Sherpa

- [ ] token timestamps 存在时正确保存。
- [ ] token timestamps 缺失时仍能输出英文字幕。
- [ ] token 数量不匹配时不使用错误时间戳。
- [ ] partial 修订不会重复创建字幕。
- [ ] final 能正确封存识别片段。
- [ ] endpoint reset 后时间轴行为经过验证。

12.5 目标设备

必须在 CM311-1SA / S905L3A-B、Android 9、ARM32、2GB RAM 环境验证：

- [ ] 连续运行时间轴稳定性。
- [ ] 实际音频缺口恢复。
- [ ] 长时间采样位置累计误差。
- [ ] ASR 识别时间映射。
- [ ] 时间同步异常时英文字幕仍然保留。
- [ ] 不因时间轴管理造成明显播放卡顿。

十三、实施顺序

不得一次性把全部功能堆进一个修改。

建议按以下顺序实施：

1. 明确现有 AudioFrame 时间戳语义。
2. 增加采样帧数量和连续采样位置。
3. 建立缺口事件和时间段标识。
4. 为预处理器增加输入输出样本映射。
5. 将时间映射信息传递到 ASR 输入。
6. 跟踪固定版本 Sherpa token timestamps。
7. 建立识别片段和 partial/final 修订关联。
8. 建立字幕时间质量标记。
9. 增加自动化测试。
10. 在目标电视盒完成实际同步测试。

每一步都必须先核对仓库现有代码，避免重复实现已有能力。

十四、与现有架构的关系

本规范落实以下既有决策：

- ADR-003：统一音频输入协议及明确时间基准。
- ADR-005：英文字幕优先。
- ADR-006：字幕记录和显示调度分离。
- ADR-007：音频时钟只负责同步，不决定字幕存在。
- ADR-008：sessionId 和 generation 隔离。
- ADR-009：识别与翻译异步解耦。
- ADR-016：以目标设备实际测试决定技术参数。

本规范不改变：

- 系统音频和播放器音频双入口架构。
- 独立字幕核心引擎。
- 英文字幕优先原则。
- 字幕记录与显示调度分离原则。
- VoxNexus 与 LiveSub AI 独立维护原则。

如未来需要改变上述架构原则，必须遵循 ADR-017，先进行正式架构审查。

---

文档状态说明：

本文件定义目标数据合同和技术约束。所有尚未完成的代码、源码核实和目标设备测试仍然属于待实现或待验证事项，不得仅凭文档存在就标记为完成。
