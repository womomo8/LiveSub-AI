LiveSub AI — 核心数据契约

版本：2.0
文档性质：核心数据契约
适用范围：LiveSub AI 的音频输入、音频预处理、语音识别、时间轴处理、字幕记录、离线翻译及后续播放器接入。

---

一、文档地位与依据

本文件定义 LiveSub AI 跨模块传递的数据结构、字段语义、时间单位、模型资源和生命周期约束。

本文件与 "ARCHITECTURE.md" 共同构成项目设计依据：

- "ARCHITECTURE.md" 定义系统架构、模块边界和处理原则。
- 本文件定义模块之间的数据结构及其语义。

1.1 事实依据优先级

涉及已有实现的数据结构和接口时，必须遵循以下优先级：

1. LiveSub AI 测试版实际源码及其数据类。
2. 独立项目 VoxNexus-TV-Translator 的实际引擎、JNI 和模型实现。
3. LiveSub 对上述实现的封装和集成代码。
4. 本文件中的统一逻辑约定。
5. 尚未实现的后续扩展设计。

不得为了维持旧文档中的描述而改变实际代码已经确定的数据语义。

不得将规划中的类型、字段、接口或行为描述为测试版已经实现。

1.2 数据契约范围

本文件定义：

- 会话与音频来源身份；
- 原始音频帧；
- 音频采样位置；
- 音频时间锚点；
- PCM 预处理输出；
- ASR 输入流；
- 原始识别结果；
- 时间轴增强结果；
- 字幕记录；
- 翻译任务与结果；
- VoxNexus 模型及 JNI 接口；
- Sherpa-ONNX 模型资源；
- 模型使用租约；
- 后续播放器输入的数据边界。

具体算法、滤波器系数、推理内部实现和界面布局不属于本文件的永久数据契约。

---

二、全局身份体系

系统需要区分以下身份：

身份| 类型| 含义
"sessionId"| String| 一次字幕处理会话的唯一标识
"generation"| long| 会话代次，用于隔离旧任务与新任务
"sourceId"| String| 音频或字幕来源标识
"timelineSegmentId"| String| 一段连续音频时间轴的标识
"segmentId"| String| 一个连续 ASR 识别片段的标识
"revision"| long| 同一识别片段内的文本修订版本
"subtitleId"| String| 一条字幕记录的唯一标识
"subtitleVersion"| long| 同一字幕记录的英文文本版本
"sequence"| long| 同一音频来源内的音频帧顺序编号
"taskId"| String| 一项翻译任务的唯一标识

2.1 身份关系

- "sessionId" 标识一次字幕处理会话。
- "generation" 标识该会话当前有效代次。
- "sourceId" 标识输入来源。
- "timelineSegmentId" 标识连续音频时间段。
- "segmentId" 标识识别引擎产生的连续识别片段。
- "subtitleId" 标识持久化字幕记录。
- "revision" 只属于识别片段。
- "subtitleVersion" 只属于字幕记录。
- "taskId" 只属于翻译任务。

这些身份不能相互替代。

一个音频时间段可以产生多个 ASR 识别片段。

一个识别片段可以产生多个文本修订结果。

一条字幕记录可以经历多次英文文本更新。

一个字幕版本可以关联一次或多次翻译尝试，但旧版本的翻译结果不得覆盖新版本。

2.2 生命周期隔离

异步处理的数据必须能够关联所属会话及代次。

任务返回时至少需要检查：

- 会话是否仍然有效；
- "generation" 是否匹配；
- 字幕记录是否仍然存在；
- "subtitleVersion" 是否匹配；
- 当前任务是否仍是该字幕的有效任务。

旧代次、旧字幕版本和已取消任务的结果不得污染当前数据。

---

三、原始音频数据 AudioFrame

"AudioFrame" 是音频采集层向音频处理层传递的原始音频数据单元。

当前实现的数据结构以 PCM16 为基础。

3.1 实际字段

字段| 类型| 含义
"sessionId"| String| 会话标识
"generation"| long| 会话代次
"sourceId"| String| 音频来源标识
"sequence"| long| 音频帧顺序编号
"timestampUs"| long| 音频块读取完成附近的时间
"sampleRate"| int| 原始采样率，Hz
"channels"| int| 声道数
"encoding"| int| 音频编码标识
"pcm16"| short[]| PCM16 交错音频数据
"sampleCount"| int| 每声道采样帧数
"sourceSampleFrameIndex"| long| 当前块首采样帧位置
"timelineSegmentId"| String| 所属连续音频时间段
"discontinuity"| boolean| 是否处于音频不连续之后
"discontinuityReason"| String| 不连续原因

3.2 时间戳语义

"timestampUs" 使用 Android "elapsedRealtime" 单调时钟基准，单位为微秒。

它表示音频块读取完成附近的时间。

它不表示：

- 硬件首样本的精确采集时间；
- 音频块中每个样本的硬件时间；
- 播放器媒体 PTS；
- 视频播放时间；
- 字幕的绝对时间。

不得将读取完成时间描述为硬件采集时间。

3.3 当前 PCM 格式

当前预处理器要求：

属性| 值
采样率| 48000 Hz
声道数| 2
编码| PCM16
编码标识| 2
数据类型| "short[]"

交错双声道 PCM 数据必须满足：

"pcm16.length = sampleCount × channels"

例如，4096 个 "short"、双声道：

- PCM 数组元素数量：4096；
- 声道数：2；
- 每声道采样帧数：2048；
- "sampleCount"：2048。

3.4 采样位置

"sourceSampleFrameIndex" 表示当前块首采样帧在所属连续音频时间段中的位置。

它不是 PCM 数组下标。

当前块结束位置：

"endSampleFrameIndex = sourceSampleFrameIndex + sampleCount"

同一连续时间段内，正常连续音频块的采样位置必须连续。

发生丢帧、队列溢出、来源切换或时间轴重建时，必须标记不连续，并建立新的连续时间段。

当前实现中，队列丢弃最旧音频块时使用的原因标识为：

"QUEUE_OVERFLOW_DROP_OLDEST"

3.5 数据所有权

"AudioFrame" 保存传入的 "short[]" 引用，不会在构造时自动复制 PCM 数组。

调用方必须保证音频数组在消费完成之前不会被复用或修改。

"copyWithTimelineSegment()" 会创建新的 "AudioFrame"，但与原对象共享 PCM 数组。

因此，复制时间轴元数据不代表复制音频数据。

---

四、时间基准与采样位置

系统必须严格区分以下时间或位置：

数据| 单位
原始音频采样位置| 每声道采样帧
原始音频采样率| Hz
预处理输入采样位置| 输入采样帧
预处理输出采样位置| 输出采样点
ASR 输入采样位置| ASR 采样点
ASR 片段起点| 秒
Token 原始时间戳| 秒
"elapsedRealtime" 时间| 微秒
字幕时间范围| 微秒
记录创建和更新时间| 毫秒

不同采样空间的位置不得直接相加或比较。

4.1 未知时间值

当前实现使用：

- 微秒未知值："-1L"
- ASR 秒级未知值："-1.0f"
- 未知采样位置："-1L"

未知值不代表零。

不得将未知值替换为零，也不得将未知值参与正常时间计算。

4.2 采样位置换算

在采样率不变、时间段连续的前提下：

"durationUs = sampleCount × 1000000 / sampleRate"

采样位置转换为时间必须明确：

- 采样率；
- 所属时间段；
- 参考采样位置；
- 参考时间；
- 时间锚点质量。

不得跨来源或跨时间段使用同一个锚点。

---

五、音频时间锚点 AudioTimelineAnchor

"AudioTimelineAnchor" 用于建立原始音频采样位置与 Android "elapsedRealtime" 时间之间的映射。

5.1 实际字段

字段| 类型| 含义
"sessionId"| String| 会话标识
"generation"| long| 会话代次
"sourceId"| String| 音频来源
"timelineSegmentId"| String| 连续音频时间段
"sampleRate"| int| 采样率
"sampleFrameIndex"| long| 锚点对应采样帧
"elapsedRealtimeUs"| long| 锚点对应单调时钟时间
"anchorQuality"| AnchorQuality| 锚点质量
"uncertaintyUs"| long| 时间不确定度

5.2 AnchorQuality

允许的状态：

状态| 含义
"MONOTONIC_ESTIMATED"| 根据读取完成时间和采样长度估算
"HARDWARE_VERIFIED"| 经过验证的硬件时间戳
"UNAVAILABLE"| 无法建立有效时间锚点

当前音频采集实现通过读取完成时间估算块首采样时间。

估算公式：

"estimatedStartUs = timestampUs - sampleCount × 1000000 / sampleRate"

当前这种估算必须标记为：

"MONOTONIC_ESTIMATED"

不得标记为 "HARDWARE_VERIFIED"。

5.3 不确定度

"uncertaintyUs" 表示时间锚点的不确定度。

"-1L" 表示尚未测量。

没有实际测量依据时，不得填写看似精确的误差值。

5.4 映射约束

在相同会话、代次、来源、时间段和采样率下：

"T(P) = T0 + (P - P0) × 1000000 / F"

其中：

- "P" 为待映射采样位置；
- "P0" 为锚点采样位置；
- "T0" 为锚点单调时钟时间；
- "F" 为采样率。

映射结果的质量不得高于原始锚点质量。

发生音频缺口或时间段重建时，必须重新建立映射。

---

六、PCM 预处理与 ProcessedAudio

当前预处理器为：

"Pcm16AudioPreprocessor"

它将原始双声道 PCM16 转换为 Sherpa-ONNX 所需的单声道浮点采样数据。

6.1 实际输入输出格式

属性| 输入| 输出
采样率| 48000 Hz| 16000 Hz
声道数| 2| 1
数据类型| PCM16 "short[]"| "float[]"
编码| PCM16| 浮点采样
采样关系| 原始采样帧| 降采样输出点

当前处理包括：

1. 读取双声道 PCM16；
2. 双声道转单声道；
3. FIR 滤波；
4. 按 3 倍抽取；
5. 输出 16 kHz 浮点采样数据；
6. 记录输出样本与原始采样位置的映射。

6.2 ProcessedAudio 字段

字段| 类型| 含义
"sessionId"| String| 会话标识
"generation"| long| 会话代次
"sourceId"| String| 原始音频来源
"timelineSegmentId"| String| 连续音频时间段
"sequence"| long| 对应原始音频帧序号
"captureArrivalTimeUs"| long| 原始音频读取完成时间
"samples"| float[]| 单声道输出采样
"inputSampleRate"| int| 输入采样率
"outputSampleRate"| int| 输出采样率
"inputStartSample"| long| 输入区间起点
"inputEndSample"| long| 输入区间终点
"outputStartSample"| long| 输出区间起点
"outputEndSample"| long| 输出区间终点
"firstOutputSourceSampleIndex"| long| 首个输出样本对应的原始采样位置
"lastOutputSourceSampleIndex"| long| 最后一个输出样本对应的原始采样位置
"decimationPhase"| int| 抽取相位
"filterGroupDelaySamples"| int| 滤波群延迟，单位为输入采样帧
"warmupSamplesSkipped"| int| 预热阶段跳过的输入采样帧数
"warmupState"| WarmupState| 预热状态
"discontinuity"| boolean| 是否处于不连续后的重新处理阶段
"mappingQuality"| MappingQuality| 映射质量

6.3 采样区间

输入和输出采样范围均采用左闭右开区间：

"[startSample, endSample)"

区间长度：

"endSample - startSample"

输入采样位置与输出采样位置属于不同采样空间。

不得把两者视为同一坐标。

6.4 当前预处理状态

预处理器维护：

- 已处理输入采样帧数；
- 已输出采样点数；
- 下一预期原始采样位置；
- FIR 历史状态；
- 待处理的不连续状态。

预处理器发生不连续后必须重置相应状态，不能把缺口两侧的数据当成连续滤波输入。

6.5 映射原则

"ProcessedAudio" 的映射信息必须与实际输出样本一致。

没有输出样本时，不得伪造输出范围或首尾映射位置。

"mappingQuality" 只描述采样映射可靠性，不代表绝对时间已经验证。

FIR 系数、滤波器内部长度及具体算法属于实现细节，不是永久固定的数据契约。

---

七、ASR 输入数据

当前语音识别使用 Sherpa-ONNX Streaming Zipformer。

ASR 输入为预处理后的：

- 16000 Hz；
- 单声道；
- "float[]"；
- 浮点采样数据。

ASR 输入采样位置属于独立的 ASR 采样空间。

不得直接把原始音频采样位置当作 ASR 输入采样位置。

7.1 连续输入规则

同一连续识别流中，正常提交的 ASR 输入采样必须按顺序推进。

普通 endpoint 结束一个识别片段，不等于重建整个 ASR 输入流。

发生音频缺口、识别流重建或来源切换时，必须隔离新旧输入流。

缺口前已经产生的有效英文字幕必须保留。

---

八、原始识别结果 SpeechResult

"SpeechResult" 是识别引擎直接输出的识别结果。

它保存原始识别文本和识别引擎提供的时间信息，不负责生成最终字幕时间范围。

8.1 实际字段

字段| 类型| 含义
"sessionId"| String| 会话标识
"generation"| long| 会话代次
"timelineSegmentId"| String| 连续音频时间段，可为 null
"segmentId"| String| ASR 识别片段标识
"revision"| long| 当前片段文本修订版本
"text"| String| 英文识别文本
"stability"| Stability| 识别稳定状态
"isFinal"| boolean| 是否最终结果
"captureArrivalTimeUs"| long| 音频采集到达时间
"timestampUs"| long| 兼容旧字段的时间别名
"asrSegmentStartTimeSeconds"| float| ASR 片段在输入流中的起点
"tokens"| String[]| 原始识别 token
"tokenTimestampsSeconds"| float[]| 原始 token 时间戳
"tokenTimestampOrigin"| TokenTimestampOrigin| token 时间戳来源
"tokenTimestampValidity"| TokenTimestampValidity| token 时间戳有效状态

"timestampUs" 是兼容字段，语义与 "captureArrivalTimeUs" 相同。

新代码应使用 "captureArrivalTimeUs"。

"sourceId" 不属于当前 "SpeechResult" 的原始字段。时间轴处理层需要来源信息时，从对应音频上下文取得。

8.2 Stability

允许的状态：

- "PARTIAL"
- "STABLE"
- "FINAL"

"isFinal" 必须与 "stability == FINAL" 一致。

识别结果的文本修订版本属于 "segmentId"，不得与字幕记录的 "subtitleVersion" 混用。

8.3 revision

每个 "segmentId" 独立维护 "revision"。

- 第一次产生有效文本时从 1 开始。
- 英文文本实际变化时增加。
- 只有状态变化时不增加。
- 文本和状态均未变化时不产生无意义更新。
- 最终结果即使文本与上一次相同，也必须能够表达最终状态。
- 新识别片段使用新的 "segmentId"。

8.4 ASR 片段起点

"asrSegmentStartTimeSeconds" 单位为秒。

未知值：

"-1.0f"

合法值：

- "-1.0f"：未知；
- 大于或等于 "0.0f"：有效的 ASR 流内起点。

NaN、无穷大及其他负数均非法。

它不代表：

- "elapsedRealtime"；
- 音频采集到达时间；
- 媒体播放时间；
- 绝对字幕时间。

8.5 Token 时间戳

"tokens" 和 "tokenTimestampsSeconds" 是原始识别引擎数据。

两者必须独立保存。

"TokenTimestampOrigin"：

- "UNKNOWN"
- "UNAVAILABLE"
- "SHERPA_SEGMENT_RELATIVE"

"TokenTimestampValidity"：

- "UNAVAILABLE"
- "VALID"
- "MISSING"
- "COUNT_MISMATCH"
- "INVALID"

有效时间戳必须：

- 数值有限；
- 不小于零；
- 按非递减顺序排列；
- 与 token 数量一致。

Token 数据无效不得使有效英文识别文本失效。

8.6 Sherpa 时间语义

当前 Sherpa-ONNX 实现中：

- "asrSegmentStartTimeSeconds" 来自识别结果的 "startTime"；
- "tokenTimestampsSeconds" 是当前识别片段内部的相对时间；
- 两者均以秒为单位；
- 两者均不是媒体绝对时间。

只有在来源、片段和时间语义一致时，才能计算：

"asrSegmentStartTimeSeconds + tokenTimestampsSeconds[i]"

结果仍属于 ASR 流内相对时间。

不得将其直接视为字幕绝对时间。

---

九、时间轴增强结果 SpeechTimelineResult

"SpeechTimelineResult" 是时间轴处理层生成的增强结果。

它保留原始 "SpeechResult" 的识别信息，并单独保存时间轴处理结果。

不得通过修改原始 "SpeechResult" 来存储时间轴推算结果。

9.1 实际字段

字段| 类型| 含义
"sessionId"| String| 原始会话标识
"generation"| long| 原始会话代次
"timelineSegmentId"| String| 原始时间段标识
"segmentId"| String| 原始识别片段标识
"revision"| long| 原始识别修订版本
"sourceId"| String| 音频来源
"text"| String| 原始识别文本
"stability"| Stability| 原始识别状态
"isFinal"| boolean| 是否最终识别结果
"captureArrivalTimeUs"| long| 原始采集到达时间
"asrSegmentStartTimeSeconds"| float| 原始 ASR 片段起点
"startTimeUs"| long| 时间轴处理后的起点
"endTimeUs"| long| 时间轴处理后的终点
"timeQuality"| TimeQuality| 时间范围质量
"tokens"| String[]| 原始 token 副本
"tokenTimestampsSeconds"| float[]| 原始 token 时间戳副本
"tokenTimestampOrigin"| TokenTimestampOrigin| 原始时间戳来源
"tokenTimestampValidity"| TokenTimestampValidity| 原始时间戳有效状态
"tokenTimestampAnchorStatus"| TokenTimestampAnchorStatus| 时间戳锚点验证状态

9.2 TimeQuality

允许的状态：

- "HARDWARE_ANCHORED"
- "MONOTONIC_ESTIMATED"
- "SAMPLE_RELATIVE"
- "TOKEN_UNVERIFIED"
- "DISCONTINUOUS"
- "INVALID"

时间质量描述字幕时间范围的可靠程度。

不得仅凭存在 token 时间戳就将时间标记为硬件锚定。

9.3 TokenTimestampAnchorStatus

允许的状态：

- "VERIFIED"
- "UNVERIFIED"
- "UNAVAILABLE"

原始 token 时间戳有效，不等于已经完成与音频时间轴的锚点验证。

9.4 当前映射约束

时间轴处理层使用：

- 音频时间锚点；
- 预处理采样映射；
- ASR 片段起点；
- token 时间戳；
- 当前连续时间段身份。

当前实现将 Sherpa token 时间映射回原始采样位置，再尝试映射到 "elapsedRealtime"。

必须保留以下区别：

1. 原始 token 时间戳；
2. ASR 流内相对时间；
3. 原始音频采样位置；
4. 单调时钟时间；
5. 最终字幕时间范围。

当前 token 时间映射不能因为数值换算成功就自动视为已验证的绝对字幕时间。

9.5 时间未知时的处理

当时间轴信息不可用时：

- 保留原始英文文本；
- 保留识别状态；
- 保留原始 token 数据；
- "startTimeUs" 或 "endTimeUs" 使用 "-1L"；
- 记录对应时间质量；
- 不得伪造字幕时间。

时间映射失败不得丢弃有效英文识别结果。

---

十、字幕记录 SubtitleRecord

"SubtitleRecord" 是字幕持久化层的核心记录。

它将英文原文和中文译文分开保存，并分别维护状态。

10.1 实际字段

字段| 类型| 含义
"subtitleId"| String| 字幕记录唯一标识
"sessionId"| String| 会话标识
"generation"| long| 会话代次
"sourceId"| String| 来源标识
"startTimeUs"| long| 字幕起点
"endTimeUs"| long| 字幕终点
"englishText"| String| 英文原文
"chineseText"| String| 中文译文
"englishStatus"| EnglishStatus| 英文状态
"chineseStatus"| ChineseStatus| 中文状态
"subtitleVersion"| long| 英文文本版本
"createdAt"| long| 创建时间
"updatedAt"| long| 更新时间

10.2 EnglishStatus

允许的状态：

- "EMPTY"
- "PARTIAL"
- "STABLE"
- "FINAL"
- "ERROR"

10.3 ChineseStatus

允许的状态：

- "NOT_REQUESTED"
- "QUEUED"
- "TRANSLATING"
- "SUCCESS"
- "FAILED"
- "CANCELLED"

英文状态与中文状态独立。

中文翻译失败不得把有效英文字幕改成无效数据。

10.4 subtitleVersion

新建字幕记录时：

"subtitleVersion = 1"

只有英文文本实际变化时才增加版本。

状态单独变化时不增加版本。

英文文本发生变化时：

- 增加 "subtitleVersion"；
- 清除旧中文译文；
- 将中文状态重置为 "NOT_REQUESTED"。

英文文本未变化时，状态更新不得无故清除已有中文译文。

10.5 时间范围

"startTimeUs" 和 "endTimeUs" 单位为微秒。

未知值为 "-1L"。

合法时间范围必须满足：

- 未知值不得小于 "-1L"；
- 两个时间均有效时，终点不得早于起点；
- 时间未知不得阻止有效英文文本保存。

10.6 记录时间

"createdAt" 和 "updatedAt" 使用毫秒时间值。

它们用于记录数据创建和更新，不得与字幕播放时间混用。

10.7 字幕来源

当前 "SubtitleRecord" 保存 "sourceId"，但不直接保存 ASR 的 "segmentId" 和 "revision"。

不得将识别片段身份强行当作字幕记录身份。

---

十一、翻译任务 TranslationCoordinator

"TranslationCoordinator" 负责字幕翻译任务的提交、调度、取消和结果回写。

翻译任务不是字幕记录本身。

11.1 翻译语言

当前协调器使用：

参数| 值
源语言| "en"
目标语言| "zh-Hans"

11.2 Engine 接口

当前翻译引擎抽象接口的核心调用为：

"translate(sourceText, sourceLanguage, targetLanguage)"

并提供：

- "cancel()"
- "close()"

引擎负责翻译推理，不负责字幕记录、字幕持久化和字幕显示。

11.3 任务关联字段

一项翻译任务至少绑定：

字段| 含义
"taskId"| 翻译任务身份
"sessionId"| 所属会话
"generation"| 所属代次
"subtitleId"| 所属字幕记录
"subtitleVersion"| 对应英文版本
"sourceText"| 本次翻译使用的英文原文
"sourceLanguage"| 源语言
"targetLanguage"| 目标语言

11.4 任务提交条件

当前协调器只接受：

- 英文状态为 "STABLE"；
- 或英文状态为 "FINAL"。

不对 "PARTIAL" 英文文本提交正式翻译任务。

已经成功翻译的相同字幕版本不重复提交。

任务必须匹配当前活动会话和代次。

11.5 队列规则

当前协调器使用单工作线程的 "ThreadPoolExecutor"。

等待队列容量：

"MAX_PENDING_TASKS = 2"

队列满时，任务提交会被拒绝，并按失败状态处理。

不得将任务队列描述为无限容量。

11.6 任务状态

任务提交和执行期间，字幕中文状态按实际阶段更新：

- "QUEUED"
- "TRANSLATING"
- "SUCCESS"
- "FAILED"
- "CANCELLED"

11.7 结果有效性

翻译结果回写前必须匹配：

- "sessionId"
- "generation"
- "subtitleId"
- "subtitleVersion"

当前字幕记录版本不匹配时，旧翻译结果不得覆盖记录。

翻译结果为空或引擎异常时，不得伪造成功状态。

11.8 取消和关闭

取消任务必须阻止无效结果回写。

关闭协调器时必须：

1. 停止接受新任务；
2. 处理已提交任务；
3. 等待翻译工作线程结束；
4. 关闭翻译引擎；
5. 释放引擎持有的模型使用租约。

字幕数据库必须在协调器完成关闭之前保持可用。

---

十二、VoxNexus 离线翻译模型

LiveSub 使用 VoxNexus 的本地 GGUF 翻译模型。

VoxNexus-TV-Translator 是独立维护的翻译项目。LiveSub 复用其 C++ 推理技术和 JNI 调用方式，但不要求最终用户额外安装 VoxNexus APK。

12.1 模型文件

模型名称：

"VoxNexus-MT-0.6B-Q4_0.gguf"

模型版本：

"1.0"

官方模型大小约：

"362.85 MB"

官方 SHA-256：

"8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97"

模型下载地址：

"https://github.com/womomo8/VoxNexus-TV-Translator/releases/download/model-v1.0/VoxNexus-MT-0.6B-Q4_0.gguf"

模型文件与 APK 分离。

更新 LiveSub APK 不意味着必须重新下载模型。

12.2 LiveSub 模型路径

当前 LiveSub 模型管理器使用：

"files/models/voxnexus/VoxNexus-MT-0.6B-Q4_0.gguf"

其中 "files" 指应用私有目录。

实际完整路径由 Android "Context.getFilesDir()" 确定。

模型管理器通过 "getModelFile()" 返回规范化文件路径。

不得将 "content://" URI 直接传给 native 引擎。

12.3 模型文件检查

当前模型管理器检查：

- 文件是否存在；
- 文件是否可读取；
- 文件长度是否至少包含 GGUF 文件头；
- 前四个字节是否为 "GGUF"。

GGUF magic 检查只能证明文件具有有效的基本文件头。

它不代表完整模型结构已经验证，也不代表 native 推理一定能够成功加载。

12.4 模型导入与替换

当前模型管理器使用：

- ".importing" 临时文件；
- ".previous" 备份文件；
- 有界复制缓冲区；
- 文件同步；
- GGUF 文件头检查；
- rename 切换；
- 失败时恢复旧模型。

不得把这套流程描述为所有文件系统环境下都绝对原子。

替换失败时应尽可能保留旧模型和备份文件。

12.5 模型使用租约

"VoxNexusModelManager.ModelUseLease" 用于保护正在被 native 引擎使用的模型文件。

模型加载前取得租约。

引擎关闭 native context 后才释放租约。

模型导入和替换必须遵守模型访问锁。

模型文件不能在 native context 仍使用期间被替换。

---

十三、VoxNexus JNI 引擎接口

LiveSub 使用自己的 JNI 共享库：

"livesub_voxnexus"

它复用 VoxNexus 的 C++ 推理引擎，不复用独立应用的 Activity 或界面。

13.1 LiveSub JNI 方法

当前 LiveSub 封装的 native 方法为：

方法| Java 返回类型| 含义
"nativeLoad(String modelPath)"| void| 加载模型并初始化 native context
"nativeTranslate(String sourceText, String sourceLanguage, String targetLanguage)"| String| 执行翻译并返回译文
"nativeCancel()"| void| 请求取消当前翻译
"nativeClose()"| void| 释放 native context

这些是 LiveSub 自身的 JNI 方法签名。

不得将独立 VoxNexus APK 中的 JNI 方法签名直接当作 LiveSub 的 Java 接口。

13.2 引擎上下文

C++ 层使用 VoxNexus native context 管理推理模型。

上下文初始化成功后才能执行翻译。

同一时间不允许重复创建多个互相冲突的全局 native context。

13.3 翻译方向

当前翻译方向为：

- 英文："en"
- 简体中文："zh-Hans"

独立 VoxNexus 的 native 推理调用使用这两个语言标识。

LiveSub Java 层将语言参数传给自己的 JNI 封装，由封装转交给 native 推理引擎。

13.4 流式回调

VoxNexus native 推理接口支持流式进度回调。

回调内容属于生成过程中的部分译文。

部分译文不等于最终完成结果。

只有 native 翻译调用正常完成并返回最终结果，才能作为正式翻译结果交给协调器保存。

回调内容不得直接绕过 "TranslationCoordinator" 修改字幕记录。

13.5 取消

取消通过 native 取消接口请求。

取消请求与翻译任务的最终结束是两个不同事件。

发出取消请求不代表 native 推理已经结束。

必须等待翻译调用实际退出后，才能安全释放 native context 和模型资源。

13.6 资源释放

native context 关闭前，必须确保没有仍在执行的翻译调用。

"VoxNexusTranslationEngine.close()" 必须在翻译工作结束后调用。

native context 关闭后才能释放模型使用租约。

---

十四、Sherpa-ONNX 英文 ASR 模型

当前英文识别使用：

Sherpa-ONNX Streaming Zipformer English 20M。

模型来源：

"csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"

14.1 模型目录

当前 LiveSub 模型管理器使用：

"files/models/english-streaming-zipformer/"

下载暂存目录：

"files/models/english-streaming-zipformer.download/"

替换备份目录：

"files/models/english-streaming-zipformer.previous/"

14.2 必须具备的四个文件

文件| 用途
"encoder-epoch-99-avg-1.int8.onnx"| Encoder
"decoder-epoch-99-avg-1.onnx"| Decoder
"joiner-epoch-99-avg-1.int8.onnx"| Joiner
"tokens.txt"| Token 词表

四个文件缺一不可。

14.3 文件校验

当前管理器对三个 ONNX 文件执行 SHA-256 检查。

文件| SHA-256
"encoder-epoch-99-avg-1.int8.onnx"| "3810755ce7c3ab26b42a8bcf39d191308fa27fb0f53358823ba46141d03b7eb3"
"decoder-epoch-99-avg-1.onnx"| "45a7f940ecfb53d89fa270ad11b88b961e53a317203eb24b1c8e95ed208b0f30"
"joiner-epoch-99-avg-1.int8.onnx"| "e085d73b593cf9b0707f370dbd656d58327d3fe36d80d849202ef81df02cb01e"

"tokens.txt" 执行结构检查：

- 文件存在且可读取；
- 至少 500 行；
- 第一行为 "<blk> 0"；
- 最后一行为 "#1 501"。

模型目录校验必须覆盖四个文件。

14.4 模型配置

当前识别配置：

配置项| 值
模型类型| "zipformer"
Provider| "cpu"
模型线程数| 1
输入采样率| 16000 Hz
Feature Dim| 80
Dither| 0.0
Endpoint| 启用
Decoding Method| "greedy_search"

当前 Sherpa-ONNX 版本为：

"1.12.40"

14.5 模型租约

ASR 模型管理器使用 "ModelUseLease"。

启动 ASR 前必须校验完整模型目录并取得有效租约。

模型下载或导入期间不得替换正在使用的模型目录。

ASR 引擎关闭后才释放租约。

---

十五、播放器输入的数据边界

播放器接入是系统统一数据体系的后续输入能力。

本节定义跨模块逻辑契约，不表示测试版已经存在全部对应 Java 类或接口。

播放器输入必须进入统一字幕处理体系，不得建立一套与系统音频字幕完全分离的字幕数据模型。

15.1 播放器音频

播放器提供音频时，输入最终必须能够转换为统一音频帧语义。

逻辑输入至少需要表达：

- 播放会话；
- 来源身份；
- 音频格式；
- PCM 数据；
- 采样位置；
- 连续时间段；
- 不连续状态。

进入统一音频处理层后，遵循 "AudioFrame" 和 "ProcessedAudio" 的数据约定。

15.2 播放器已有字幕

播放器能够提供已有字幕时，字幕文本可以直接进入字幕记录和翻译流程。

已有字幕不经过 ASR。

逻辑输入至少需要表达：

- 会话身份；
- 来源身份；
- 英文原文；
- 字幕时间范围；
- 字幕状态；
- 字幕来源版本或更新标识。

已有字幕必须进入统一 "SubtitleRecord" 体系。

不得把播放器已有字幕伪装成 "SpeechResult"。

15.3 播放状态与媒体时间

播放器需要能够传递以下状态：

- 播放；
- 暂停；
- 恢复；
- seek；
- stop；
- end；
- 媒体切换。

播放器媒体时间与 Android "elapsedRealtime" 必须分开保存。

播放器媒体时间不能直接冒充音频采集时间。

15.4 来源选择

播放器同时提供音频和字幕时，输入来源由播放器能力和用户设置决定。

不得强制认定播放器字幕永远优先，也不得强制所有字幕都必须经过 ASR。

15.5 时间轴隔离

发生 seek、媒体切换或播放时间轴重建时，必须隔离旧时间轴的数据。

旧字幕、旧翻译任务和旧播放状态不得污染新媒体会话。

播放器输入和系统音频输入最终必须遵循相同的字幕记录、版本校验和翻译结果有效性规则。

---

十六、数据状态与故障隔离

16.1 英文与中文分离

英文识别和中文翻译是两个独立阶段。

英文识别结果必须能够独立保存。

中文翻译失败不得删除英文文本。

16.2 时间信息与文本分离

时间轴映射失败时，仍然可以保存有效英文文本。

Token 时间戳缺失时，仍然可以保存有效英文文本。

不得把时间戳完整性作为保存英文识别文本的前置条件。

16.3 翻译与字幕记录分离

翻译失败、取消或超时，只能影响对应翻译任务及中文状态。

不得破坏英文文本、英文状态或其他字幕记录。

16.4 模型与任务分离

模型加载失败时不得创建可用的翻译任务。

模型替换必须等待模型使用租约释放。

模型导入失败不得主动删除唯一可用的旧模型。

16.5 取消与资源释放分离

取消请求不等于任务已经结束。

必须确认工作线程退出后才能释放其仍在使用的 native 资源。

---

十七、数据契约变更规则

修改已有数据契约时，必须检查：

1. 实际源码中的字段和类型；
2. 数据创建位置；
3. 数据传递路径；
4. 数据消费位置；
5. 持久化结构；
6. 时间单位；
7. 未知值语义；
8. 异步任务关联；
9. 模型资源路径；
10. JNI 调用边界。

变更必须说明：

- 变更原因；
- 影响模块；
- 与已有数据的兼容关系；
- 是否需要数据迁移；
- 验证方式。

不得为了让文档表面一致而篡改实际接口语义。

不得把临时实现参数、开发进度、构建次数或测试记录写入核心数据契约。

---

十八、最终数据原则

LiveSub AI 的核心数据必须遵循以下原则：

1. 原始音频、预处理音频和 ASR 输入属于不同数据阶段。
2. 原始采样位置、输出采样位置和 ASR 时间不能混用。
3. "SpeechResult" 保存原始识别结果。
4. "SpeechTimelineResult" 保存时间轴增强结果。
5. "SubtitleRecord" 保存字幕持久化数据。
6. "subtitleVersion" 只表示英文字幕文本版本。
7. 翻译任务必须绑定会话、代次、字幕身份和文本版本。
8. 中文翻译不得破坏英文原文。
9. VoxNexus 负责本地翻译推理，LiveSub 负责字幕任务和数据管理。
10. ASR 模型与 VoxNexus 翻译模型是两套独立模型资源。
11. 模型文件与 APK 分离，模型生命周期由 LiveSub 管理。
12. 时间未知必须明确表达，不得伪造时间。
13. 播放器输入最终进入统一字幕记录体系。
14. 任何异步结果都必须验证所属会话、代次和版本。
15. 已确认的数据语义不得被后续实现随意改变。
