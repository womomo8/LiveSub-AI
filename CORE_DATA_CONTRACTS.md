LiveSub AI — 核心数据契约

版本：1.0
文档性质：唯一核心数据契约文件
适用范围：LiveSub AI 全部模块、音频来源、识别引擎和后续扩展

---

一、文档地位与基本原则

本文件是 LiveSub AI 唯一的核心数据契约定义文件。

本文件统一定义：

- 核心身份体系；
- 原始音频数据；
- 音频采样位置和时间锚点；
- 预处理采样映射；
- ASR 输入流位置；
- 原始识别结果；
- 时间轴增强结果；
- 字幕记录；
- 翻译任务及结果关联；
- 时间单位、未知值、合法值和版本规则。

所有模块必须遵守本文件。

本文件与 "ARCHITECTURE.md" 共同构成项目最高级设计依据：

- "ARCHITECTURE.md" 定义系统架构、模块边界和处理原则。
- 本文件定义跨模块传递的数据结构及其语义。

代码与本文件冲突时，应修改代码，不得为了迁就现有实现而改变已经确认的数据契约。

核心数据契约需要变更时，必须先说明变更原因、影响范围、兼容性、迁移方案和验证方法。

本文件不记录开发进度、当前代码完成情况、临时测试结果或待办事项。

---

二、全局身份体系

系统必须严格区分以下身份。

身份| 类型| 含义
sessionId| String| 一次播放会话的唯一标识
generation| long| 会话代次，用于隔离同一会话生命周期中的旧任务
sourceId| String| 音频来源标识
timelineSegmentId| String| 一段连续音频时间轴的标识
segmentId| String| 一段连续 ASR 识别片段的标识
subtitleId| String| 一条字幕记录的唯一标识
subtitleVersion| long| 同一字幕记录英文文本的修订版本
sequence| long| 同一音频来源内的音频块顺序编号

2.1 身份关系

1. "sessionId" 标识播放会话，不得用其他身份代替。
2. "generation" 用于区分会话代次，旧代次任务不得修改新代次数据。
3. "sourceId" 用于区分系统音频、播放器音频等输入来源。
4. "timelineSegmentId" 标识连续音频时间段。
5. "segmentId" 标识连续 ASR 识别片段。
6. "subtitleId" 标识字幕记录，不等同于识别片段身份。
7. "subtitleVersion" 只表示同一字幕记录内部的英文文本版本。
8. "sequence" 用于检测音频块丢失、重复和乱序。

2.2 不得混用的身份

以下身份具有不同生命周期：

- 播放会话；
- 音频来源；
- 连续音频时间段；
- ASR 识别片段；
- 字幕记录；
- 字幕文本版本。

一个 "timelineSegmentId" 可以关联多个 "segmentId"。

一个 "segmentId" 必须明确关联所属的 "timelineSegmentId"；无法确定时必须标记不可用，不得伪造。

一个字幕记录可以对应一个识别片段的多个文本修订版本。

2.3 生命周期隔离

所有跨线程、跨队列、跨进程和异步返回的数据，必须能够关联其所属的会话及有效代次。

异步任务返回时必须检查：

- "sessionId" 是否仍然有效；
- "generation" 是否仍然有效；
- 对应字幕记录是否仍然存在；
- 对应文本版本是否仍然有效。

旧会话或旧版本的结果不得覆盖新数据。

---

三、统一原始音频数据 AudioFrame

"AudioFrame" 是所有音频来源进入 LiveSub AI 后使用的统一原始音频数据单元。

系统音频和播放器音频必须遵循同一数据契约。

3.1 核心字段

字段| 类型| 含义
sessionId| String| 播放会话标识
generation| long| 会话代次
sourceId| String| 音频来源标识
sequence| long| 当前来源内递增的音频块序号
timestampUs| long| 音频块读取完成附近的单调时钟时间
sampleRate| int| 原始音频采样率，单位 Hz
channels| int| 声道数
encoding| int| 音频编码标识
pcm16| short[]| PCM16 音频数据；仅适用于 PCM16 编码
sampleCount| int| 当前音频块每声道的采样帧数
sourceSampleFrameIndex| long| 当前音频块首采样帧在所属时间段内的位置
timelineSegmentId| String| 所属连续音频时间段
discontinuity| boolean| 当前音频块是否处于音频不连续之后
discontinuityReason| String| 不连续原因；没有原因时为空

"encoding" 必须有明确的编码标识定义。当前 PCM16 输入使用项目约定的 PCM16 编码值。其他编码不得仅凭数组类型推断。

3.2 timestampUs 的时间语义

"timestampUs" 使用 Android "elapsedRealtime" 单调时钟基准，单位为微秒。

它表示音频块读取完成附近的时间，不代表：

- 硬件首样本采集时间；
- 音频块中每个样本的精确采集时间；
- 播放器媒体 PTS；
- 视频播放时间；
- 字幕绝对时间。

不得将读取完成时间冒充硬件时间戳。

如果上游无法提供有效的单调时钟时间，必须使用明确的未知值，不得伪造时间。

3.3 sampleCount 的语义

"sampleCount" 表示每声道的采样帧数量，不是交错 PCM 数组中的元素数量。

例如：

48kHz、双声道、PCM16，PCM 数组包含 4096 个 short：

- short 数量：4096；
- 声道数：2；
- 每声道采样帧数：2048；
- "sampleCount"：2048；
- 音频时长约为 42.67ms。

对于交错 PCM 数据：

"pcm16.length = sampleCount × channels"

3.4 原始采样位置

同一连续音频时间段内，采样位置必须连续。

当前音频块结束位置：

"endSampleFrameIndex = sourceSampleFrameIndex + sampleCount"

下一块连续音频的起始位置必须等于上一块的结束位置。

"sourceSampleFrameIndex" 表示每声道采样帧位置，不是 PCM 数组索引。

采样位置不得因为队列消费速度、线程调度或识别器处理速度变化而改变。

3.5 AudioFrame 连续性约束

同一连续时间段内必须满足：

- 会话身份一致；
- 会话代次一致；
- 来源身份一致；
- 时间段身份一致；
- 音频块顺序有效；
- 采样位置连续；
- 音频格式明确。

发生音频缺口、来源切换或时间轴重建时，必须结束原时间段，并为后续连续音频建立新的 "timelineSegmentId"。

不得将缺口两侧的数据伪装成连续音频。

原始音频数据不得被预处理器直接修改。

---

四、采样位置和时间基准

4.1 原始采样位置

每个连续音频时间段独立维护原始采样位置。

设：

- "F"：原始采样率，单位 Hz；
- "N"：当前音频块每声道采样帧数；
- "P"：当前音频块首采样帧位置。

当前音频块结束位置：

"P_end = P + N"

所有采样位置必须使用明确的采样率和所属时间段解释。

不同采样率、不同来源或不同时间段的采样位置不得直接比较或相加。

4.2 时间基准必须分离

系统必须区分：

1. 原始音频采样位置；
2. 预处理输入采样位置；
3. 预处理输出采样位置；
4. ASR 输入流累计采样位置；
5. ASR 识别片段内部相对时间；
6. ASR 输入流内相对时间；
7. Android elapsedRealtime 单调时钟时间；
8. 播放器媒体时间；
9. 字幕显示时间。

这些时间基准不得混用。

4.3 统一时间单位

数据| 单位
采样位置| 采样帧
采样率| Hz
elapsedRealtime 时间| 微秒
字幕时间范围| 微秒
ASR 片段起点| 秒
Token 原始时间戳| 秒
时间不确定度| 微秒

不得在没有明确转换规则的情况下混合秒和微秒。

4.4 未知时间值

统一使用：

- 微秒未知值："UNKNOWN_TIME_US = -1L"
- 秒级 ASR 起点未知值："UNKNOWN_TIME_SECONDS = -1.0f"

未知值不代表零。

合法时间字段必须遵循各自的数据校验规则。

不得使用 "0" 代替未知时间。

---

五、音频时间锚点 AudioTimelineAnchor

"AudioTimelineAnchor" 用于建立原始音频采样位置与 Android elapsedRealtime 单调时钟之间的对应关系。

5.1 字段

字段| 类型| 含义
sessionId| String| 播放会话标识
generation| long| 会话代次
sourceId| String| 音频来源标识
timelineSegmentId| String| 连续音频时间段标识
sampleRate| int| 对应原始音频采样率
sampleFrameIndex| long| 锚点对应的原始采样帧位置
elapsedRealtimeUs| long| 锚点对应的单调时钟时间
anchorQuality| AnchorQuality| 时间锚点质量
uncertaintyUs| long| 时间不确定度

5.2 AnchorQuality

允许的状态：

- "MONOTONIC_ESTIMATED"：根据读取完成时间和采样位置估算。
- "HARDWARE_VERIFIED"：使用经过实际验证的硬件音频时间戳。
- "UNAVAILABLE"：无法建立可用时间锚点。

只有经过实际验证的硬件时间戳才能标记为 "HARDWARE_VERIFIED"。

根据读取完成时间推算的时间必须标记为 "MONOTONIC_ESTIMATED"。

5.3 uncertaintyUs

"uncertaintyUs" 表示时间锚点的不确定度，单位为微秒。

"UNKNOWN_TIME_US" 表示不确定度尚未测量，不代表误差为零。

没有实际测量依据时，不得填写一个看似精确的误差值。

5.4 读取完成时间估算

对于读取完成时间 "T_read"、每声道采样帧数 "N" 和采样率 "F"：

"T_start ≈ T_read - N × 1,000,000 / F"

该公式用于估算音频块首采样时间。

估算结果必须保留 "MONOTONIC_ESTIMATED" 质量标记。

不得把估算结果描述为硬件精确采集时间。

5.5 单锚点映射

在同一会话、同一代次、同一来源、同一连续时间段内，可以使用单锚点进行采样位置换算：

"T(P) = T0 + (P - P0) × 1,000,000 / F"

其中：

- "P"：待映射采样位置；
- "P0"：锚点采样位置；
- "T0"：锚点单调时钟时间；
- "F"：原始采样率。

映射必须校验完整身份，禁止跨会话、跨来源或跨时间段使用锚点。

单锚点换算只表示依据该锚点和采样率进行的时间估算，不代表已经验证了硬件时钟精度，也不代表媒体播放时间。

发生音频缺口或时间段重建时，必须重新建立映射，不得跨越缺口继续使用旧锚点。

---

六、预处理采样映射

预处理模块必须保留预处理输出样本与原始音频采样位置之间的对应关系。

不得把预处理输出采样位置覆盖原始音频采样位置。

6.1 统一映射对象

预处理映射必须能够表达以下信息：

字段| 含义
sessionId| 所属会话
generation| 所属会话代次
sourceId| 原始音频来源
timelineSegmentId| 连续音频时间段
sequence| 对应原始音频块序号
captureArrivalTimeUs| 原始音频块读取完成时间
inputSampleRate| 原始输入采样率
outputSampleRate| 预处理输出采样率
inputStartSample| 本批原始输入采样起始位置
inputEndSample| 本批原始输入采样结束位置
outputStartSample| 本批 ASR 输出采样起始位置
outputEndSample| 本批 ASR 输出采样结束位置
firstOutputSourceSampleIndex| 首个输出样本对应的原始输入采样中心位置
lastOutputSourceSampleIndex| 最后一个输出样本对应的原始输入采样中心位置
decimationPhase| 降采样相位
filterGroupDelaySamples| 滤波器群延迟，单位为输入采样帧
warmupSamplesSkipped| 本批预热跳过的输入采样帧数量
warmupState| 预热状态
discontinuity| 是否处于音频不连续后的重新处理阶段
mappingQuality| 采样位置映射质量

6.2 区间规则

所有输入和输出采样范围统一采用左闭右开区间：

"[startSample, endSample)"

因此：

- 区间包含 "startSample"；
- 不包含 "endSample"；
- 区间长度等于 "endSample - startSample"。

输入采样位置和输出采样位置属于不同采样空间，不得混用。

6.3 映射质量

"mappingQuality" 只描述采样位置映射的可靠程度，不代表绝对时间锚点已经验证。

采样映射有效不等于绝对时间有效。

绝对时间仍必须依赖有效的 "AudioTimelineAnchor"。

6.4 无输出样本

如果本批预处理没有产生有效输出样本：

- 不得伪造首个输出采样位置；
- 不得伪造最后一个输出采样位置；
- 不得伪造输出采样范围；
- 降采样相位必须明确标记不可用。

未知采样位置使用项目约定的未知采样位置值 "-1L"。

6.5 预热和滤波实现

滤波器群延迟、预热跳过数量、降采样相位必须具有明确的采样单位和映射语义。

具体滤波器阶数、系数、算法和内部实现可以优化或替换。

不得将某一版 FIR taps、滤波器长度或内部算法写成永久不变的数据契约。

实现替换时，必须保证输出采样位置仍然能够正确追溯到原始音频采样位置。

---

七、ASR 输入流累计采样位置

ASR 输入流必须维护独立于原始音频采样位置的累计采样位置。

7.1 位置定义

设：

- "F_ASR"：ASR 输入采样率；
- "M"：当前提交给识别器的输出样本数量；
- "A_start"：当前批次首样本位置；
- "A_end"：当前批次结束位置。

则：

"A_end = A_start + M"

ASR 输入采样位置必须能够追溯到所属的原始音频时间段和预处理映射。

不得将 ASR 输入采样位置直接解释为原始音频采样位置。

7.2 累计位置生命周期

1. 新建连续 ASR 输入流时，累计位置从该流的起点开始。
2. 正常连续音频输入时，累计位置持续递增。
3. 普通 ASR endpoint 结束一个识别片段，不自动重置 ASR 输入流累计位置。
4. 同一连续 ASR 输入流中的后续识别片段继续使用该流的累计位置。
5. 发生音频缺口并重建 ASR 输入流时，必须建立新的时间段和新的 ASR 输入流累计位置。
6. 新流的位置重置不得与旧流的位置混淆。
7. 预处理器输出位置重置后，必须通过新的 "timelineSegmentId" 和流身份隔离新旧位置。

7.3 缺口和拒绝输入

ASR 输入队列拒绝音频、丢失音频或取消音频批次时，必须记录受影响的输入样本位置范围。

发生缺口后，不得继续把后续音频当作原连续 ASR 输入流的一部分。

必须根据识别引擎能力结束或重建识别流。

缺口前已经生成的有效英文字幕必须保留。

---

八、SpeechResult 原始识别结果

"SpeechResult" 是语音识别引擎直接输出的原始识别结果。

它只保存识别引擎能够提供的信息，不负责生成或推断绝对字幕时间。

8.1 字段

字段| 类型| 含义
sessionId| String| 播放会话标识
generation| long| 会话代次
timelineSegmentId| String 或 null| 所属连续音频时间段
segmentId| String| 连续 ASR 识别片段标识
revision| long| 当前识别片段内的文本修订版本
text| String| 当前英文识别文本
stability| Stability| 识别文本稳定状态
isFinal| boolean| 是否为最终识别结果
captureArrivalTimeUs| long| 音频采集到达时间
asrSegmentStartTimeSeconds| float| ASR 识别片段在同一 ASR 输入流中的累计起点
tokens| String[]| 原始识别 token
tokenTimestampsSeconds| float[]| 原始 token 时间戳，单位秒
tokenTimestampOrigin| TokenTimestampOrigin| 原始 token 时间戳来源
tokenTimestampValidity| TokenTimestampValidity| 原始 token 时间戳有效性

兼容旧代码的 "timestampUs" 如果存在，只能作为 "captureArrivalTimeUs" 的兼容别名，不得改变其时间语义。新代码应使用 "captureArrivalTimeUs"。

"sourceId" 不属于当前 "SpeechResult" 原始数据字段；时间轴增强层需要时，必须从对应音频来源上下文取得，不得假装它由识别引擎原始结果提供。

8.2 Stability

允许的状态：

- "PARTIAL"：临时识别结果；
- "STABLE"：已经确认稳定的识别结果；
- "FINAL"：最终识别结果。

"isFinal" 必须与 "stability == FINAL" 保持一致。

如果识别引擎不能可靠确认稳定状态，应继续使用 "PARTIAL"，直到产生 "FINAL"。

8.3 revision 规则

每个 "segmentId" 独立维护 revision。

规则：

1. 第一次产生非空识别文本时，revision 从 1 开始。
2. 英文文本真正发生变化时，revision 增加 1。
3. 只有识别状态变化时，revision 不增加。
4. 文本和状态均未变化时，不产生无意义更新。
5. 即使 FINAL 与最后一次 PARTIAL 或 STABLE 文本相同，也必须发出 FINAL。
6. FINAL 文本相同时，保留当前 revision，不额外增加。
7. 新识别片段使用新的 "segmentId"，revision 重新从 1 开始。
8. 不同识别片段不得共用 revision 计数器。

8.4 asrSegmentStartTimeSeconds

该字段表示识别片段在同一 ASR 输入流中的累计起点，单位为秒。

它不是：

- elapsedRealtime；
- 音频采集到达时间；
- 媒体播放时间；
- 绝对字幕时间；
- 当前 AudioFrame 的起点。

统一未知值：

"UNKNOWN_TIME_SECONDS = -1.0f"

合法值只有两种情况：

1. 数值恰好等于 "-1.0f"：表示未知。
2. 数值大于或等于 "0.0f"：表示有效的 ASR 流内起点。

以下数值全部非法：

- 大于 -1.0f 且小于 0.0f 的负数；
- 小于 -1.0f 的数值；
- NaN；
- 正无穷；
- 负无穷。

不得把未知值当作零秒。

起点未知不得导致有效英文识别文本失效或被丢弃。

其他 ASR 引擎无法提供具有明确语义的片段起点时，必须使用 "UNKNOWN_TIME_SECONDS"。

8.5 Sherpa v1.12.40 时间语义

对于当前 Sherpa-ONNX v1.12.40 English Streaming Zipformer 配置：

- "asrSegmentStartTimeSeconds" 来源于 "OnlineRecognizerResult.startTime"。
- 它表示当前识别片段在同一 ASR 输入流中的累计相对起点。
- "tokenTimestampsSeconds" 表示当前识别片段内部的 token 相对时间。
- endpoint 结束识别片段，不等于重建 ASR 输入流。
- 在同一连续 ASR 输入流中，endpoint 后的新识别片段仍可使用该流的累计时间语义。

只有在确认两者属于同一 ASR 流、同一识别片段且时间语义有效时，才允许计算：

"ASR 流内 token 时间 = asrSegmentStartTimeSeconds + tokenTimestampsSeconds[i]"

计算结果仍然属于 ASR 流内相对时间，不是 elapsedRealtime，也不是媒体播放时间或绝对字幕时间。

不得将这一结果直接用于绝对字幕时间调度。

8.6 TokenTimestampOrigin

允许的状态：

- "UNKNOWN"：来源或时间语义未知；
- "UNAVAILABLE"：识别引擎没有提供可用 token 时间戳；
- "SHERPA_SEGMENT_RELATIVE"：Sherpa 提供的识别片段相对时间戳。

Origin 只表示来源和时间语义，不代表时间戳数组本身有效。

8.7 TokenTimestampValidity

允许的状态：

- "UNAVAILABLE"：没有可用 token 数据；
- "VALID"：token 与时间戳数量一致，且数值和顺序有效；
- "MISSING"：存在 token，但没有对应时间戳；
- "COUNT_MISMATCH"：token 与时间戳数量不一致；
- "INVALID"：时间戳包含非法数值或顺序异常。

原始 token 时间戳必须满足：

1. 所有时间戳均为有限数值。
2. 所有时间戳均大于或等于 0。
3. 时间戳必须按非递减顺序排列。
4. 当状态为 "VALID" 时，token 数量必须与时间戳数量一致。

Origin 和 Validity 必须分别管理。

来源已知不代表时间戳有效；时间戳有效也不代表其绝对时间锚点已经验证。

8.8 SpeechResult 校验

必须满足：

- "sessionId" 不为空；
- "generation" 不小于 0；
- "timelineSegmentId" 可以为 null，但不得为空字符串；
- "segmentId" 不为空；
- "revision" 大于或等于 1；
- "text" 不得为 null 或空白文本；
- "stability" 不得为 null；
- "captureArrivalTimeUs" 不得小于 "UNKNOWN_TIME_US"；
- "isFinal" 与 "stability" 一致；
- "asrSegmentStartTimeSeconds" 遵守第 8.4 节严格合法值规则；
- token 和时间戳数组必须防御性复制；
- token 时间戳校验失败不得使有效英文文本失效。

时间信息和 token 信息属于辅助数据，不得成为保存有效英文文本的前置条件。

---

九、SpeechTimelineResult 时间轴增强结果

"SpeechTimelineResult" 是时间轴处理层生成的增强结果。

它必须保留原始 "SpeechResult"，并独立保存时间轴映射结果。

不得修改原始识别数据来伪造时间信息。

9.1 字段

字段| 来源| 含义
sessionId| SpeechResult| 会话标识
generation| SpeechResult| 会话代次
timelineSegmentId| SpeechResult| 连续音频时间段
segmentId| SpeechResult| ASR 识别片段
revision| SpeechResult| 识别文本修订版本
sourceId| 音频来源上下文| 音频来源标识
text| SpeechResult| 原始识别文本
stability| SpeechResult| 原始识别状态
isFinal| SpeechResult| 是否最终结果
captureArrivalTimeUs| SpeechResult| 原始采集到达时间
asrSegmentStartTimeSeconds| SpeechResult| 原始 ASR 片段起点
tokens| SpeechResult| 原始 token
tokenTimestampsSeconds| SpeechResult| 原始 token 时间戳
tokenTimestampOrigin| SpeechResult| 原始时间戳来源
tokenTimestampValidity| SpeechResult| 原始时间戳有效性
tokenTimestampAnchorStatus| 时间轴处理层| token 时间锚点验证状态
startTimeUs| 时间轴处理层| 字幕时间范围起点
endTimeUs| 时间轴处理层| 字幕时间范围终点
timeQuality| 时间轴处理层| 整体字幕时间范围质量

9.2 原始字段保留

以下数据必须从 "SpeechResult" 原样保留：

- 会话身份；
- 会话代次；
- 音频时间段身份；
- 识别片段身份；
- revision；
- 英文文本；
- 识别状态；
- 最终状态；
- 采集到达时间；
- ASR 片段起点；
- 原始 token；
- 原始 token 时间戳；
- token 来源；
- token 有效性。

"asrSegmentStartTimeSeconds" 不得重新推算或改写。

原始 token 时间戳不得被映射后的时间覆盖。

9.3 时间轴增强字段

"sourceId" 来自对应音频来源上下文，不属于 "SpeechResult" 原始字段。

"startTimeUs" 和 "endTimeUs" 是时间轴处理层生成的字幕时间范围，不属于 "SpeechResult" 原始字段。

时间轴增强失败时，必须明确标记未知或无效时间，不得伪造时间。

9.4 TimeQuality

允许的状态：

- "HARDWARE_ANCHORED"：基于已经验证的硬件音频时间锚点；
- "MONOTONIC_ESTIMATED"：基于 elapsedRealtime 和采样位置估算；
- "SAMPLE_RELATIVE"：只有采样位置，尚无可靠绝对时间；
- "TOKEN_UNVERIFIED"：token 时间戳起点或映射关系尚未验证；
- "DISCONTINUOUS"：对应音频时间段存在不连续情况；
- "INVALID"：时间信息不可使用。

时间质量不得替代英文识别状态。

时间质量无效时，仍必须保留有效英文文本。

9.5 TokenTimestampAnchorStatus

该状态只属于 "SpeechTimelineResult"，不属于原始 "SpeechResult"。

允许的状态：

- "VERIFIED"：token 时间戳与对应音频采样位置或时间锚点之间的关系已经通过源码核实和必要测试验证；
- "UNVERIFIED"：时间戳存在，但对应关系尚未完成验证；
- "UNAVAILABLE"：没有可用时间戳或无法建立对应关系。

必须满足：

- Origin 表示来源和时间语义；
- Validity 表示原始数组的数据有效性；
- AnchorStatus 表示时间轴增强阶段的锚点验证状态。

三者不能互相替代。

仅有源码语义依据，不足以将端到端时间映射标记为 "VERIFIED"。

9.6 时间范围校验

"startTimeUs" 和 "endTimeUs" 使用微秒。

未知值统一为 "UNKNOWN_TIME_US"。

如果两者均有效，则：

"endTimeUs >= startTimeUs"

不得产生结束时间早于开始时间的有效时间范围。

时间范围未知或无效不得导致有效英文识别文本被丢弃。

---

十、字幕记录 SubtitleRecord

字幕记录是系统保存字幕内容的可靠数据来源。

字幕记录与显示调度队列分离。

字幕记录不得依赖显示队列存在。

10.1 字段

字段| 类型| 含义
subtitleId| String| 字幕记录唯一标识
sessionId| String| 所属播放会话
generation| long| 会话代次
sourceId| String 或 null| 音频来源
startTimeUs| long| 字幕时间范围起点
endTimeUs| long| 字幕时间范围终点
englishText| String| 英文字幕文本
chineseText| String 或 null| 中文字幕文本
englishStatus| EnglishStatus| 英文处理状态
chineseStatus| ChineseStatus| 中文翻译状态
subtitleVersion| long| 英文文本修订版本
createdAt| long| 记录创建时间
updatedAt| long| 记录更新时间

"createdAt" 和 "updatedAt" 使用系统墙上时钟的毫秒时间，仅用于记录管理和诊断，不得作为音频时间轴或字幕播放时间。

10.2 EnglishStatus

允许的状态：

- "EMPTY"：尚无有效英文文本；
- "PARTIAL"：临时英文文本；
- "STABLE"：稳定英文文本；
- "FINAL"：最终英文文本；
- "ERROR"：英文识别发生错误。

有效英文文本一旦达到保存条件，就必须独立保存。

10.3 ChineseStatus

允许的状态：

- "NOT_REQUESTED"：尚未请求翻译；
- "QUEUED"：等待翻译；
- "TRANSLATING"：正在翻译；
- "SUCCESS"：翻译成功；
- "FAILED"：翻译失败；
- "CANCELLED"：翻译取消。

中文状态与英文状态独立管理。

中文翻译失败不得修改英文识别状态。

10.4 subtitleVersion 规则

"subtitleVersion" 标识同一字幕记录当前英文文本版本。

规则：

1. 新建字幕记录时，版本从 1 开始。
2. 英文文本实际变化时，版本增加 1。
3. 仅英文状态变化而文本不变时，版本不增加。
4. 文本和状态均不变时，不产生无意义更新。
5. 英文文本发生变化时，旧中文翻译必须失效。
6. 旧版本翻译不得应用到新版本。
7. 版本不得在不同 "subtitleId" 之间共用。

10.5 时间范围规则

"startTimeUs" 和 "endTimeUs" 使用微秒。

未知值为 "UNKNOWN_TIME_US"。

如果起止时间均有效，则结束时间不得早于开始时间。

时间范围未知时，仍必须允许保存有效英文字幕。

10.6 字幕记录与显示调度分离

字幕记录必须能够独立存在。

以下操作不得删除字幕记录：

- 关闭字幕显示；
- 清空显示调度队列；
- 显示服务重启；
- 显示窗口隐藏；
- 时间轴暂时不可用；
- 中文翻译失败。

显示调度必须能够根据仍然有效的字幕记录重新建立。

---

十一、翻译任务和结果关联

翻译任务必须与对应的字幕记录和英文文本版本绑定。

11.1 TranslationTask

统一逻辑字段：

字段| 类型| 含义
taskId| String| 翻译任务唯一标识
sessionId| String| 所属播放会话
generation| long| 会话代次
subtitleId| String| 对应字幕记录
subtitleVersion| long| 提交翻译时的英文文本版本
sourceText| String| 提交翻译的英文文本
sourceLanguage| String| 源语言
targetLanguage| String| 目标语言

翻译任务必须保存提交时的文本版本。

不得只依赖字幕 ID 判断翻译结果是否有效。

11.2 TranslationResult

统一逻辑字段：

字段| 类型| 含义
taskId| String| 对应翻译任务
sessionId| String| 所属播放会话
generation| long| 会话代次
subtitleId| String| 对应字幕记录
subtitleVersion| long| 对应英文文本版本
translatedText| String 或 null| 中文字幕结果
status| ChineseStatus| 翻译状态
errorCode| String 或 null| 错误标识
completedAt| long| 翻译完成时间

"completedAt" 使用系统墙上时钟毫秒时间，仅用于诊断，不作为字幕时间。

11.3 翻译结果有效性

翻译结果返回时必须同时检查：

- "sessionId"；
- "generation"；
- "taskId"；
- "subtitleId"；
- "subtitleVersion"。

任一身份或版本不匹配，翻译结果不得应用到字幕记录。

英文文本发生变化后，旧版本翻译结果必须被拒绝。

翻译失败、超时、取消或异常，不得删除、覆盖或阻塞英文字幕。

翻译任务的数据结构可以随内部实现优化，但不得破坏上述身份和版本关联规则。

---

十二、时间映射与字幕时间的边界

12.1 原始时间和映射时间分离

原始 ASR 时间戳、ASR 流内相对时间、采样位置和 elapsedRealtime 时间属于不同数据。

任何时间转换都必须产生独立的映射结果。

不得覆盖：

- 原始 token 时间戳；
- 原始 ASR 片段起点；
- 原始采样位置；
- 原始音频采集到达时间。

12.2 时间映射失败

时间映射失败时：

1. 保留有效英文识别结果；
2. 保留字幕记录；
3. 明确标记时间不可用或质量不足；
4. 不得伪造起止时间；
5. 不得把未知时间当作零；
6. 不得将时间轴故障归因于英文识别失败。

12.3 音频不连续

发生音频缺口时：

- 原时间段结束；
- 新音频建立新的 "timelineSegmentId"；
- 旧时间锚点不得跨越缺口使用；
- 预处理映射必须重新建立；
- ASR 输入流按新的连续时间段重建；
- 缺口之前已经生成的有效字幕记录必须保留。

---

十三、全局数据校验原则

所有核心数据结构必须遵守以下原则：

1. 身份字段不得为空或伪造。
2. 未知值必须使用明确约定的未知值。
3. 不同时间基准不得混用。
4. 不同采样空间不得混用。
5. 所有采样范围必须明确单位和区间边界。
6. 所有异步结果必须关联会话代次。
7. 所有字幕翻译结果必须关联字幕版本。
8. 原始识别文本不得因为时间信息缺失而丢弃。
9. 原始 token 数据不得被时间轴映射结果覆盖。
10. 时间轴质量不得替代识别状态。
11. 翻译状态不得替代英文识别状态。
12. 显示调度状态不得替代字幕记录状态。
13. 不得通过放宽校验规则来掩盖数据来源或映射错误。

---

十四、数据契约变更管理

以下内容属于核心数据契约：

- 全局身份体系及身份之间的关系；
- AudioFrame 原始音频语义；
- 采样位置及采样帧单位；
- elapsedRealtime 时间基准；
- 时间锚点身份和质量；
- 预处理采样映射的输入输出边界；
- ASR 输入流累计位置生命周期；
- SpeechResult 原始识别字段；
- ASR 片段起点和未知值规则；
- token 原始时间戳语义；
- SpeechTimelineResult 原始字段与增强字段的边界；
- SubtitleRecord 字段和版本规则；
- 翻译任务与字幕版本的关联规则；
- 英文字幕独立保存和故障隔离所需的数据关系。

改变上述契约前，必须说明：

1. 原契约是什么；
2. 为什么必须修改；
3. 实际遇到的问题；
4. 新契约是什么；
5. 影响哪些数据结构和模块；
6. 是否破坏已有数据兼容性；
7. 是否需要迁移旧数据；
8. 是否影响目标 Android 9、ARM32 和 2GB RAM 设备；
9. 如何验证新契约；
10. 如何保证英文字幕不会因时间轴或翻译故障丢失。

不得为了适配某个当前实现而随意修改核心数据契约。

---

最终原则：所有核心数据必须具有明确身份、明确来源、明确单位和明确生命周期。未知信息必须明确表示，不得伪造；时间映射和翻译异常不得破坏有效英文字幕。
