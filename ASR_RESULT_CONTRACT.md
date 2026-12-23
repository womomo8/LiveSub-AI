
# LiveSub AI — ASR 识别结果统一契约

- 项目：LiveSub AI
- 文件：ASR_RESULT_CONTRACT.md
- 文档版本：1.1
- 文档状态：正式实施契约
- 目标设备：CM311-1SA / S905L3A-B
- 目标系统：Android 9 / API 28 / ARM32
- 适用范围：所有语音识别引擎及所有音频输入来源

---

## 一、文档目的

本文件用于统一语音识别引擎、音频时间轴处理层和字幕记录管理层之间的结果数据契约。

本文件补充以下正式技术文档：

- ARCHITECTURE.md
- ARCHITECTURE_DECISIONS.md
- TECHNICAL_DESIGN.md
- AUDIO_TIMELINE_SPEC.md

本文件不改变已经确定的产品总体架构。

无论底层使用哪一种语音识别框架，所有识别引擎都必须遵循相同的结果生命周期和数据规则。

## 二、核心身份体系

系统必须区分三个层次的身份信息。

### 2.1 播放会话身份

字段：

- sessionId
- generation

用于标识一次播放会话，并防止旧会话的识别结果修改新会话的数据。

### 2.2 音频时间段身份

字段：

- timelineSegmentId

用于标识一个连续的音频时间段。

发生音频不连续，或者时间映射必须重新建立时，应建立新的时间段。

### 2.3 语音识别片段身份

字段：

- segmentId

用于标识一次播放会话内部的一段连续语音识别流。

一个识别片段只能关联一个音频时间段。

音频缺口两侧的数据不得被错误合并到同一个识别片段。

以下身份不能相互替代：

- sessionId：标识播放会话。
- generation：标识会话代次。
- timelineSegmentId：标识连续音频时间段。
- segmentId：标识连续语音识别片段。
- subtitleId：标识字幕记录。

## 三、识别结果生命周期

每个识别片段都有独立且有顺序的结果生命周期。

支持三种识别状态：

- PARTIAL：临时识别结果。
- STABLE：已确认稳定的识别结果。
- FINAL：最终识别结果。

### 3.1 PARTIAL（临时结果）

PARTIAL 表示识别引擎当前产生的临时文本。

随着后续音频进入，文本可能多次发生变化。

处理规则：

- 后续 PARTIAL 必须更新同一个识别片段。
- 不得每收到一次回调就创建一条新的字幕记录。
- 文本变化时更新对应版本。
- 文本没有变化时不得无意义地重复更新。

### 3.2 STABLE（稳定结果）

STABLE 表示识别引擎能够明确确认已经稳定的文本。

不能仅仅因为一段文字短时间内没有变化，就认定它已经稳定。

如果底层识别引擎不能可靠提供稳定性信息，就应继续使用 PARTIAL，直到产生 FINAL。

### 3.3 FINAL（最终结果）

FINAL 表示当前识别片段已经结束。

FINAL 必须封存当前识别片段。

即使 FINAL 的文本与最后一次 PARTIAL 或 STABLE 完全相同，也必须完成封存。

不得因此创建重复字幕记录。

片段封存之后，后续音频必须进入新的识别片段。

## 四、文本修订版本规则

每个识别片段独立维护 revision。

规则如下：

1. 第一次产生非空识别文本时，revision 从 1 开始。
2. 每次英文文本真正发生变化，revision 增加 1。
3. 只有识别状态发生变化时，revision 不增加。
4. 文本和状态都没有变化时，不产生无意义的更新。
5. 即使 FINAL 文本与最后一次临时结果相同，也必须发出 FINAL。
6. FINAL 文本相同时，保留当前 revision，不额外增加。
7. 新识别片段开始时，revision 重新从 0 开始；第一次产生非空文本后变为 1。

revision 只表示同一个识别片段内部的文本修订版本。

不同识别片段之间不得共用 revision 计数器。

## 五、SpeechResult 结果契约

SpeechResult 是语音识别引擎直接输出的原始识别结果。

它只表示识别引擎在当前时刻能够提供的信息，不负责生成或推断绝对字幕时间。

逻辑字段：

- sessionId
- generation
- timelineSegmentId
- segmentId
- revision
- text
- stability
- isFinal
- captureArrivalTimeUs
- asrSegmentStartTimeSeconds
- tokens
- tokenTimestampsSeconds
- tokenTimestampOrigin
- tokenTimestampValidity

### 5.1 身份字段

sessionId 和 generation 必须存在。

每个非空识别结果都必须具有 segmentId。

当上游时间轴层已经建立 timelineSegmentId 时，必须传递该字段。

如果时间轴映射尚未建立，必须明确表示不可用，不得伪造一个具有错误含义的标识。

### 5.2 文本和版本

text 必须保存经过规范化的识别文本。

revision 必须遵循第四节的规则。

空识别结果不得创建普通字幕记录。

### 5.3 识别状态

stability 使用以下状态：

- PARTIAL
- STABLE
- FINAL

isFinal 必须与识别状态保持一致：

- FINAL 对应 isFinal = true。
- PARTIAL 对应 isFinal = false。
- STABLE 对应 isFinal = false。

不得出现状态互相矛盾的结果。

### 5.4 音频采集到达时间

captureArrivalTimeUs 表示与识别输入相关的音频采集到达时间。

它主要用于诊断和输入时间信息追踪。

它不能自动代表：

- 媒体播放时间。
- 字幕开始时间。
- 字幕结束时间。
- 已验证的硬件音频时间戳。
- 已验证的 token 时间戳起点。

未知时间使用 UNKNOWN_TIME_US 表示，当前值为 -1。

现有 timestampUs 字段是兼容旧代码的别名，含义仍然是音频采集到达时间，不代表媒体播放时间。

该兼容字段应标记为废弃；新代码应使用 captureArrivalTimeUs。

不得擅自改变现有字段的时间语义。

### 5.5 Token 原始数据

tokens 保存识别引擎提供的原始 token 文本。

tokenTimestampsSeconds 保存识别引擎提供的原始 token 时间戳，单位为秒。

tokenTimestampsSeconds 必须保留原始 ASR 时间语义，不得直接解释为：

- elapsedRealtime。
- 媒体播放时间。
- 字幕绝对时间。
- 原始音频采样位置。

tokenTimestampOrigin 表示原始 token 时间戳的来源及时间语义。

当前支持：

- UNKNOWN：时间戳来源或语义未知。
- UNAVAILABLE：识别引擎没有提供可用时间戳。
- SHERPA_SEGMENT_RELATIVE：Sherpa 提供的识别片段相对时间戳。

tokenTimestampValidity 表示原始 token 时间戳数组的有效性。

当前支持：

- UNAVAILABLE：token 和时间戳均不可用。
- VALID：token 与时间戳数量一致，且时间戳数值有效。
- MISSING：存在 token，但没有对应时间戳。
- COUNT_MISMATCH：token 与时间戳数量不一致。
- INVALID：时间戳包含非法数值或顺序异常。

tokenTimestampOrigin 与 tokenTimestampValidity 必须分别管理。

来源已知不代表时间戳有效；时间戳有效也不代表其绝对时间锚点已经验证。

token 数据属于可选数据。缺失或无效不得导致有效英文识别文本被丢弃。

### 5.6 当前数据结构约束

当前 SpeechResult 构造过程必须满足以下约束：

1. sessionId 不得为空。
2. generation 不得小于 0。
3. timelineSegmentId 可以为 null，但不得为空字符串。
4. segmentId 不得为空。
5. revision 必须大于或等于 1。
6. text 不得为 null 或空白文本。
7. stability 不得为 null。
8. captureArrivalTimeUs 不得小于 UNKNOWN_TIME_US。
9. isFinal 必须与 stability == FINAL 保持一致。
10. token 数组和时间戳数组必须采用防御性复制，不能允许外部修改内部数据。
11. token 时间戳必须经过数量、数值和顺序校验。
12. token 时间戳校验失败不得使有效英文文本失效。
13. asrSegmentStartTimeSeconds 必须保留识别引擎提供的原始片段起点，单位为秒。
14. asrSegmentStartTimeSeconds 不得小于 UNKNOWN_TIME_SECONDS，且必须为有限数值。
15. UNKNOWN_TIME_SECONDS 表示起点不可用；不得将其当作有效的零秒起点。
16. 不得把 asrSegmentStartTimeSeconds 解释为 elapsedRealtime、媒体播放时间或绝对字幕时间。
17. 不得因为片段起点不可用而丢弃有效英文识别文本。

这些约束是当前数据结构的有效性要求，不得由后续实现随意放宽。


## 六、SpeechTimelineResult 时间轴增强结果

SpeechTimelineResult 是经过时间轴处理层增强后的识别结果。

它由时间轴处理层结合 SpeechResult、原始音频采样映射和已经建立的时间锚点生成。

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
- asrSegmentStartTimeSeconds
- startTimeUs
- endTimeUs
- timeQuality
- tokens
- tokenTimestampsSeconds
- tokenTimestampOrigin
- tokenTimestampValidity
- tokenTimestampAnchorStatus

字段语义：

- 原始识别身份、文本和状态必须从 SpeechResult 保留。
- captureArrivalTimeUs 保留原始采集到达时间，仅用于追溯和诊断。
- asrSegmentStartTimeSeconds 必须原样保留 SpeechResult 中的 ASR 片段起点，不得重新推算或改写。
- 当 asrSegmentStartTimeSeconds 为 UNKNOWN_TIME_SECONDS 时，时间轴结果也必须保留该未知状态。
- startTimeUs 和 endTimeUs 表示时间轴处理层生成的字幕时间范围。
- timeQuality 表示整体字幕时间范围的质量。
- tokens 保留原始识别 token。
- tokenTimestampsSeconds 保留原始 ASR 秒级 token 时间戳，不得覆盖或改写。
- tokenTimestampOrigin 保留原始 token 时间戳来源及时间语义。
- tokenTimestampValidity 保留原始 token 时间戳数组的有效性。
- tokenTimestampAnchorStatus 表示原始 token 时间戳与音频采样位置或绝对时间之间的对应关系是否已经验证。

tokenTimestampAnchorStatus 使用以下状态：

- VERIFIED：对应关系已经通过源码核实和必要测试验证。
- UNVERIFIED：时间戳存在，但其时间锚点或对应关系尚未验证。
- UNAVAILABLE：没有可用的时间戳或无法建立对应关系。

tokenTimestampAnchorStatus、tokenTimestampOrigin 和 tokenTimestampValidity 必须分别管理，三者不能互相替代。

SpeechTimelineResult 必须完整保留原始 SpeechResult 的：

- sessionId。
- generation。
- timelineSegmentId。
- segmentId。
- revision。
- text。
- stability。
- isFinal
- captureArrivalTimeUs
- asrSegmentStartTimeSeconds
- startTimeUs

原始 token 时间戳与时间轴映射后的时间信息属于不同数据。

未来如果需要增加映射后的 token 采样位置或绝对时间，必须使用独立字段，明确单位、时间基准和映射质量，不得复用 tokenTimestampsSeconds。

当输入来源没有提供经过验证的时间锚点时，不得伪造绝对时间。

时间信息不可用时，必须明确标记，不得因此丢弃有效英文文本。

注意：当前仓库尚未实现独立的 SpeechTimelineResult 数据类。这里定义的是目标时间轴增强结果契约，不代表该类已经存在或已经完成时间映射。


## 七、时间质量管理

时间质量与英文识别状态必须独立管理。

即使时间信息暂时不可用，也必须允许系统保留有效英文文本。

支持以下时间质量状态：

- HARDWARE_ANCHORED：使用已经验证的硬件音频时间锚点。
- MONOTONIC_ESTIMATED：使用 elapsedRealtime 和采样位置估算。
- SAMPLE_RELATIVE：只有采样位置，尚无可靠绝对时间。
- TOKEN_UNVERIFIED：token 时间戳起点尚未验证。
- DISCONTINUOUS：音频时间段存在缺口。
- INVALID：时间信息不可使用。

规则：

1. 未知时间必须明确表示。
2. 不得伪造 startTimeUs 和 endTimeUs。
3. 有效时间区间不得出现结束时间早于开始时间的情况。
4. 估算时间必须保留估算质量标记。
5. 未验证的 token 时间戳不得转换为绝对字幕时间。
6. 时间信息无效不能导致有效英文文本失效。

现有 SubtitleRecord.UNKNOWN_TIME_US 可以继续用于表示未知字幕时间。


## 八、Token 时间戳规则

Token 信息属于可选数据。

如果所选 ASR 引擎能够提供 token 数据，系统应尽可能保留原始 token 和原始时间戳。

SpeechResult 原始数据字段：

- tokens
- tokenTimestampsSeconds
- tokenTimestampOrigin
- tokenTimestampValidity

SpeechTimelineResult 时间轴增强字段：

- tokenTimestampAnchorStatus

tokenTimestampsSeconds 的单位为秒，表示 ASR 引擎提供的原始时间戳。

不得把它直接解释为 elapsedRealtime、媒体播放时间、字幕绝对时间或音频采样位置。

tokenTimestampOrigin 与 tokenTimestampValidity 必须独立管理：

- Origin 描述时间戳来源及其时间语义。
- Validity 描述原始时间戳数组的数据有效性。

tokenTimestampAnchorStatus 只用于表示时间轴增强阶段对原始时间戳锚点及对应关系的验证状态：

- VERIFIED：对应关系已经通过源码核实和必要测试验证。
- UNVERIFIED：对应关系尚未验证。
- UNAVAILABLE：没有可用时间戳或无法建立对应关系。

不得因为 token 时间戳缺失或无效而丢弃有效英文文本。

不得假设 token 时间戳一定相对于：

- Android 系统启动时间。
- elapsedRealtime。
- 播放会话开始时间。
- 当前识别流开始时间。

Sherpa-onnx v1.12.40 的 token 时间戳起点语义，以及 endpoint reset 后的时间行为，必须经过源码核实和实际验证后才能启用绝对时间转换。

在验证完成之前，禁止直接把 token 时间戳当作绝对字幕时间。

原始 token 时间戳必须始终保留。任何未来的采样位置映射或绝对时间转换，都必须产生独立的映射结果，不得修改原始数据。

### 8.1 ASR 识别片段起点

asrSegmentStartTimeSeconds 是识别引擎提供的原始识别片段起点，单位为秒。

对于当前 Sherpa-ONNX v1.12.40 English Streaming Zipformer 配置：

- 该字段来自 OnlineRecognizerResult.startTime。
- 表示当前识别片段在同一 ASR 音频流中的累计相对起点。
- endpoint 重置后，新的识别片段起点继续依据同一音频流的累计特征帧位置计算。
- 它不是当前 AudioCommand 的起点，也不是音频采集到达时间。

tokenTimestampsSeconds 仍然表示当前识别片段内部的 token 相对时间。

只有在确认两者属于同一 ASR 流、同一识别片段且时间语义有效时，才可以计算：

ASR 流内 token 时间 =
asrSegmentStartTimeSeconds + tokenTimestampsSeconds[i]

计算结果仍属于 ASR 流内的相对时间，不得直接作为绝对字幕时间。

其他 ASR 引擎如果无法提供具有明确语义的片段起点，必须使用 UNKNOWN_TIME_SECONDS。

## 九、识别结果与字幕记录的关联

一个识别片段必须对应一个稳定的字幕身份。

关联身份：

- sessionId
- generation
- segmentId

字幕管理器必须保存该识别片段对应的 subtitleId。

结果处理规则：

1. 第一次出现非空 PARTIAL 或 STABLE 文本时，创建字幕记录。
2. 后续文本修订更新同一条字幕记录。
3. 只有状态变化时，更新同一条记录，不增加英文文本版本。
4. 收到 FINAL 后，封存同一条字幕记录。
5. FINAL 与最后一次文本相同时，不得重复创建字幕。
6. 新识别片段必须获得新的 subtitleId。
7. 旧 sessionId 或旧 generation 的结果必须拒绝处理。

SubtitleRecord.subtitleVersion 用于管理英文文本修订。

只有英文文本真正变化时，subtitleVersion 才增加。

英文状态变化不能单独导致 subtitleVersion 增加。

翻译任务必须继续携带：

- sessionId
- generation
- subtitleId
- subtitleVersion
- sourceText

翻译完成后，只有会话、字幕身份和文本版本全部匹配时，才能更新字幕记录。

## 十、故障隔离规则

以下情况均不得导致已经获得的有效英文文本被删除：

- token 时间戳缺失。
- token 时间戳无效。
- token 时间戳起点尚未验证。
- 时间轴映射不可用。
- 音频发生不连续。
- ASR 识别流重新建立。
- 中文翻译失败。
- 中文翻译超时。
- 中文翻译取消。

时间轴映射错误不能被当作英文识别错误。

中文翻译错误不能使英文字幕记录失效。

## 十一、识别引擎职责

所有 SpeechEngine 实现必须：

1. 正确保留 sessionId 和 generation。
2. 维护识别片段身份。
3. 按照第四节维护 revision。
4. 只在语义成立时输出 PARTIAL、STABLE 和 FINAL。
5. 识别片段结束时正确封存。
6. 音频发生不连续或识别片段完成后建立新的识别片段。
7. 不得把不同连续时间段的音频合并识别。
8. 不得伪造时间信息。
9. 隔离监听器回调异常，避免影响识别工作线程。

底层引擎无法提供某个字段时，必须明确表示不可用。

不得为了满足接口字段而伪造数据。

带 timelineSegmentId 的会话启动和不连续通知接口必须由具体识别引擎显式实现，不得静默退回不携带时间段身份的旧接口。

## 十二、字幕管理器职责

字幕管理器必须：

1. 校验 sessionId 和 generation。
2. 根据识别片段找到已经存在的 subtitleId。
3. 后续文本修订更新已有字幕记录。
4. 拒绝过期或乱序的 revision。
5. 独立保存英文文本和中文翻译状态。
6. 收到 FINAL 后封存对应字幕记录。
7. 保持字幕记录与显示调度分离。
8. 支持从字幕记录重新建立显示调度队列。

字幕管理器不得依赖某一种特定 ASR 引擎。

## 十三、当前代码状态与兼容性要求

本节记录当前仓库代码与统一结果契约之间的实际状态。

### 13.1 SpeechResult 当前实现

当前仓库的 SpeechResult 已经包含完整的原始 token 数据字段。

当前代码已经包含：

- sessionId
- generation
- timelineSegmentId
- segmentId
- revision
- text
- stability
- isFinal
- captureArrivalTimeUs
- tokens
- tokenTimestampsSeconds
- tokenTimestampOrigin
- tokenTimestampValidity

此外，为兼容旧代码，当前仍保留：

- timestampUs

timestampUs 是 captureArrivalTimeUs 的兼容别名，已标记为废弃。

它不能被解释为媒体播放时间。

tokenTimestampsSeconds 保存原始 ASR 秒级时间戳，不代表媒体时间或 elapsedRealtime。

当前代码支持：

- token 和时间戳数组的防御性复制。
- token 与时间戳数量校验。
- 时间戳非负和有限数值校验。
- 时间戳非递减顺序校验。
- 原始时间戳来源和有效性状态记录。

当前 SpeechResult 构造器已经执行身份、文本、版本、状态、时间和 token 数据校验，具体约束以第五节为准。

以上是当前源码实现状态，不代表 Sherpa token 时间戳的绝对时间锚点已经完成验证。

### 13.2 识别引擎当前实现

当前仓库的 SherpaOnnxStreamingEngine 已经实现时间段身份和识别片段身份的传递与管理。

当前代码已经包含：

- 带 timelineSegmentId 的会话启动入口。
- 带新时间段身份的不连续通知入口。
- 识别片段身份管理。
- 识别文本 revision 管理。
- PARTIAL 和 FINAL 结果输出。
- 识别结果携带时间段身份。
- 音频不连续时结束旧识别流并建立新识别流。

以上属于当前源码具备的实现能力，不代表所有边界情况已经通过自动化测试或目标设备验证。

STABLE 是否能够输出，必须以底层识别引擎确实提供可靠稳定性依据为前提，不得仅凭文本暂时不变而输出。

### 13.3 尚未完成的时间轴能力

当前仓库尚未完成独立的 SpeechTimelineResult 时间轴映射实现。

以下内容仍然需要后续实现或验证：

- SpeechTimelineResult 数据结构。
- sourceId 与时间轴结果的关联。
- startTimeUs 和 endTimeUs 的生成。
- timeQuality 状态管理。
- token 时间戳来源与有效性管理。
- 采集时间到媒体时间的可靠映射。
- 时间映射与字幕记录的完整连接。

在这些能力实现之前，不能把 captureArrivalTimeUs 当成媒体时间，也不能把时间轴映射标记为已完成。

### 13.4 兼容性原则

后续修改必须遵循以下原则：

1. 保留 sessionId 和 generation 隔离能力。
2. timestampUs 继续保持采集到达时间的含义。
3. 新代码优先使用 captureArrivalTimeUs。
4. 保留 segmentId 和 revision 的识别生命周期语义。
5. 不得让旧接口静默丢失 timelineSegmentId。
6. 时间轴元数据必须沿音频输入和预处理链路正确传递。
7. 不得破坏已经正常工作的音频采集能力。
8. 不得破坏已经核实的 Sherpa API 兼容性。
9. 不得把尚未实现的时间映射功能写成已完成。

任何迁移步骤都不得悄悄改变现有时间戳字段的含义。

## 十四、后续实施顺序与状态

必须按照实际依赖关系推进，并以仓库当前代码为准，不能重复实现已经存在的能力。

| 顺序 | 工作内容 | 当前状态 |
|---|---|---|
| 1 | 核实现有 AudioFrame 和预处理器的时间轴元数据 | 已完成源码核对 |
| 2 | 建立时间段身份和 ASR 识别片段身份 | 已有代码实现，待完整测试 |
| 3 | 完善 SpeechResult 数据结构 | 已有代码实现 |
| 4 | 在识别引擎中实现片段生命周期和 revision 管理 | 已有代码实现，待完整测试 |
| 5 | 将时间轴信息传递到语音识别结果处理层 | 已有部分实现，继续核对完整链路 |
| 6 | 实现 SpeechTimelineResult 时间映射 | 待实现 |
| 7 | 实现字幕记录身份和版本关联 | 待实现 |
| 8 | 将字幕记录连接到 ASR 结果生命周期 | 待实现 |
| 9 | 增加 revision、FINAL、音频缺口和旧会话隔离自动化测试 | 待实现 |
| 10 | 在目标 Android TV 设备上进行实际验证 | 待验证 |

每一步都必须先检查仓库现有代码。

不得重复实现已经存在的能力。

不得把无关修改合并到同一次提交中。

源码中已经存在的实现不能直接等同于自动化测试通过或设备验证通过。

## 十五、验收标准

只有完成实际代码实现和必要验证后，才能将对应项目标记为完成。

- [ ] 不同播放会话之间的识别结果完全隔离。
- [ ] 每个连续识别片段都有稳定的 segmentId。
- [ ] 文本 revision 按顺序递增。
- [ ] 只有状态变化时不增加文本 revision。
- [ ] PARTIAL 更新已有识别片段。
- [ ] 只有具备可靠依据时才使用 STABLE。
- [ ] FINAL 正确封存已有识别片段。
- [ ] FINAL 文本相同也不会重复创建字幕。
- [ ] 音频发生不连续时建立新的识别片段。
- [ ] 时间戳缺失时仍然保留有效英文文本。
- [ ] 采集到达时间不会被误认为媒体播放时间。
- [ ] 字幕记录独立于显示调度。
- [ ] 旧翻译结果不能覆盖新字幕版本。
- [ ] 已验证 Android 9 / ARM32 兼容性。

本文件的存在不代表相关代码已经实现。

所有尚未完成代码实现或必要验证的项目仍属于待实现或待验证事项。
