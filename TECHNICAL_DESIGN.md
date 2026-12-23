LiveSub AI — 技术设计规范

项目名称： LiveSub AI
中文名称： 实时智能字幕
GitHub： "womomo8/LiveSub-AI"
文档名称： TECHNICAL_DESIGN.md
文档性质： 工程技术设计规范
适用范围： LiveSub AI 全部开发阶段

---

一、文档目的

本文档用于规定 LiveSub AI 的工程组织、模块职责、技术选型、数据结构、模块接口、通信协议和实现约束。

本文档与以下项目文档共同构成正式开发依据：

- README.md：项目介绍和产品定位。
- ROADMAP.md：开发规划和进度。
- ARCHITECTURE.md：最终产品架构和不可改变的原则。
- TECHNICAL_DESIGN.md：具体工程技术设计。

如果实现方案与 ARCHITECTURE.md 的核心原则冲突，必须优先遵守 ARCHITECTURE.md，并修正实现方案。

本文件不是临时测试方案，也不是普通字幕演示程序的设计。

所有工程设计均以最终产品为目标。

二、目标运行环境

2.1 当前主要目标设备

项目| 当前目标
设备| CM311-1SA
SoC| Amlogic S905L3A-B
系统| Android TV 9
API| 28
CPU 架构| ARM32
ABI| armeabi-v7a
内存| 2GB RAM
操作方式| 电视遥控器
系统状态| Root 已确认

2.2 兼容原则

工程必须考虑：

- Android 9 API 兼容。
- ARM32 原生库兼容。
- 2GB 内存运行限制。
- Android TV 前台和后台服务生命周期。
- 系统音频权限限制。
- 不同 ROM 的权限差异。
- 长时间运行的资源管理。

不得默认使用只支持 ARM64 的原生库。

不得默认依赖 Android 10 或更高版本才提供的系统接口。

如果某项功能在 Android 9 上需要特殊权限，必须明确记录权限要求和实际部署方式。

三、工程总体组织

3.1 工程组织原则

采用：

一个 GitHub 仓库、一个 Android 工程、多个内部功能模块。

不把 ASR、翻译、字幕管理和音频输入拆成互相依赖的独立产品。

各模块通过明确接口通信。

模块内部实现可以替换，但公共接口必须保持稳定。

第一版优先采用便于 Android 9 和 ARM32 构建的工程组织方式，不为了追求复杂的模块化而增加不必要的构建负担。

3.2 推荐工程目录

LiveSub-AI/
│
├── README.md
├── ROADMAP.md
├── ARCHITECTURE.md
├── TECHNICAL_DESIGN.md
│
├── settings.gradle
├── build.gradle
├── gradle.properties
│
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/womomo8/livesubai/
│       │   ├── MainActivity.java
│       │   ├── service/
│       │   ├── settings/
│       │   └── controller/
│       └── res/
│
├── core/
│   ├── session/
│   ├── coordinator/
│   ├── lifecycle/
│   └── event/
│
├── audio/
│   ├── api/
│   ├── model/
│   ├── processing/
│   ├── system/
│   └── player/
│
├── speech/
│   ├── api/
│   ├── model/
│   ├── engine/
│   └── processing/
│
├── translation/
│   ├── api/
│   ├── model/
│   ├── engine/
│   └── cache/
│
├── subtitle/
│   ├── model/
│   ├── repository/
│   ├── state/
│   └── mode/
│
├── scheduler/
│   ├── clock/
│   ├── queue/
│   └── synchronization/
│
├── presentation/
│   ├── service/
│   ├── window/
│   ├── renderer/
│   └── style/
│
├── integration/
│   ├── system/
│   ├── player/
│   └── protocol/
│
├── storage/
│   ├── database/
│   ├── configuration/
│   └── cache/
│
└── docs/
    ├── protocols/
    ├── models/
    └── testing/

说明：

1. 上述目录表示逻辑模块和推荐源码组织。
2. 不要求每个目录都必须独立成为 Gradle 子工程。
3. 只有在确实需要独立构建、依赖隔离或复用时，才建立独立 Gradle module。
4. 对外接口和内部实现必须分离。
5. 最终目录可以根据实际构建要求调整，但不得破坏模块职责。

四、技术选型

4.1 Android 开发

主要采用 Android 原生开发方式。

推荐：

- Java：Android 主体逻辑。
- Android SDK：系统接口。
- Gradle：工程构建。
- Android Service：后台处理和生命周期管理。
- Binder/AIDL：跨进程通信候选方案。
- SQLite：结构化字幕记录和必要的持久化。
- SharedPreferences：轻量配置。

Kotlin、C/C++ 或其他技术可以在确有必要时用于特定模块，但不得无理由增加多套技术栈。

4.2 原生计算引擎

ASR 或翻译引擎如果需要原生计算，可以使用 JNI 和 C/C++。

必须确认：

- 支持 armeabi-v7a。
- 能在 Android 9 上运行。
- 依赖库完整。
- 内存占用适合 2GB RAM。
- 模型文件格式与推理引擎兼容。

不能只因为某个模型在电脑上运行成功，就认为它适合电视盒。

4.3 构建配置

正式工程应统一管理：

- compileSdk。
- minSdk。
- targetSdk。
- Java 版本。
- Gradle 插件版本。
- 第三方依赖版本。
- ABI 配置。
- 原生库版本。

具体版本必须根据构建环境、Android 9 兼容性和依赖实际要求确定。

不得使用未经验证的最新依赖版本。

五、模块职责与依赖关系

5.1 app

负责：

- 主界面。
- 用户设置。
- 字幕服务启动和停止。
- 字幕显示模式控制。
- 状态展示。
- 用户操作入口。

app 不直接实现语音识别和翻译算法。

5.2 core

负责：

- 系统生命周期协调。
- 播放会话管理。
- 模块之间的事件协调。
- 任务状态管理。
- 异常隔离。
- 会话代次检查。

core 不依赖某个具体 ASR 或翻译模型。

5.3 audio

负责：

- 音频输入。
- 音频格式转换。
- 音频帧缓存。
- 音频分段。
- 输入状态管理。
- 时间戳传递。

音频输入来源可以是：

1. Android 系统音频。
2. 兼容播放器直接提供的音频。
3. 未来经过验证的其他音频来源。

所有来源必须转换为统一音频数据结构。

5.4 speech

负责：

- 英文语音识别。
- 识别任务管理。
- 识别结果处理。
- 英文文本输出。
- 字幕时间信息关联。

语音识别模块不得依赖中文翻译成功。

5.5 translation

负责：

- 英文到中文翻译。
- 翻译任务队列。
- 翻译状态管理。
- 翻译结果缓存。
- 超时和失败处理。
- 翻译引擎替换。

VoxNexus 的成熟离线翻译能力可以作为本模块的复用来源，但 LiveSub AI 必须具有独立运行能力。

5.6 subtitle

负责：

- 字幕数据模型。
- 英文字幕记录。
- 中文字幕记录。
- 字幕状态。
- 字幕查询。
- 字幕保存和更新。

字幕记录必须独立于显示调度队列。

5.7 scheduler

负责：

- 播放时间管理。
- 字幕时间同步。
- 字幕显示队列。
- 队列重建。
- 播放跳转处理。
- 暂停和恢复处理。

不能把音频时钟作为字幕数据的唯一依据。

5.8 presentation

负责：

- 系统级字幕显示。
- 字幕窗口管理。
- 字体和位置。
- 字幕布局。
- 四种显示模式。
- 字幕显示总开关。

显示模块不得负责识别和翻译。

5.9 integration

负责：

- Android 系统音频适配。
- 系统服务接入。
- 播放器音频适配。
- 播放器状态通信。
- 外部接口协议。

所有适配器必须通过统一接口进入音频层。

5.10 storage

负责：

- 字幕数据持久化。
- 配置保存。
- 翻译缓存。
- 必要的模型和运行状态信息。

不能将临时显示队列当作唯一字幕存储。

六、模块依赖规则

模块依赖必须遵守以下原则：

app
 │
 ▼
core
 │
 ├── audio
 ├── speech
 ├── translation
 ├── subtitle
 ├── scheduler
 ├── presentation
 └── storage

integration
 │
 └── audio 的统一输入接口

具体要求：

1. app 负责用户操作和服务管理。
2. core 负责协调模块，不实现具体算法。
3. audio 只负责音频输入和处理。
4. speech 只负责识别。
5. translation 只负责翻译。
6. subtitle 负责字幕数据。
7. scheduler 负责时间调度。
8. presentation 负责显示。
9. integration 负责外部接入。
10. storage 负责持久化。

禁止以下依赖：

- translation 决定英文字幕是否存在。
- presentation 直接修改 ASR 内部状态。
- scheduler 负责永久保存字幕。
- 某个播放器直接调用某个翻译模型。
- 某个音频来源决定字幕数据结构。
- 某个具体模型成为 core 的强制依赖。

七、统一音频数据协议

7.1 AudioFrame

所有音频输入必须转换成统一数据结构。

逻辑字段：

字段| 类型| 说明
sessionId| String| 播放会话标识
generation| long| 会话代次
sourceId| String| 音频来源
sequence| long| 音频帧序号
timestampUs| long| 音频时间戳
sampleRate| int| 采样率
channels| int| 声道数
encoding| enum| 音频格式
data| byte[]| 音频数据

音频帧必须能够追踪来源、顺序和时间。

7.2 内部标准音频格式

建议统一采用：

- PCM。
- 16-bit。
- 16 kHz。
- 单声道。

此格式作为 ASR 输入标准候选方案。

如果实际识别引擎要求其他格式，由音频处理层转换，不允许让不同音频来源分别改变 ASR 内部接口。

7.3 音频时间戳

必须区分：

- 音频帧时间戳。
- 播放器播放时间。
- 系统单调时钟。
- 字幕显示时间。

这些时间不能直接混用。

时间转换和校准必须由统一时钟管理模块负责。

八、统一播放器接入协议

8.1 设计目的

从第一版开始支持未来播放器接入。

未来 TVBox、蜂蜜影视等兼容播放器只需要提供音频和必要的播放时间信息。

字幕核心系统不因播放器变化而重写。

8.2 PlayerAudioBridge

逻辑接口：

public interface PlayerAudioBridge {

    void onSessionStart(PlaybackSession session);

    void onAudioFrame(AudioFrame frame);

    void onPlaybackEvent(PlaybackEvent event);

    void onClockUpdate(PlaybackClockInfo clock);

    void onSessionEnd(String sessionId);
}

此接口定义为逻辑协议。

实际跨进程通信可以采用 Binder/AIDL、其他 Android IPC 方式，或者由同进程适配器实现。

8.3 播放事件

统一事件：

SESSION_START
AUDIO_DATA
PLAY
PAUSE
RESUME
SEEK
STOP
SESSION_END
CLOCK_UPDATE

每个事件必须关联正确的播放会话。

8.4 播放器适配器

每个播放器适配器负责：

- 获取播放器音频。
- 转换音频格式。
- 提供时间信息。
- 传递播放状态。
- 管理播放器会话。

播放器适配器不负责：

- 英文语音识别。
- 中文翻译。
- 字幕永久存储。
- 字幕显示调度。
- 字幕引擎生命周期。

未来新增播放器时，只扩展适配器。

8.5 通信技术

Binder/AIDL 是跨进程接入的优先候选方案。

正式协议需要考虑：

- 音频数据传输效率。
- 大数据块的传递成本。
- 缓冲区管理。
- 客户端断开。
- 服务重启。
- 会话隔离。
- 版本兼容。

如果直接通过 Binder 传输音频数据造成开销，应采用共享内存或其他适当的数据通道。

协议本身不得绑定某一种传输实现。

九、语音识别接口

统一接口：

public interface SpeechRecognizer {

    void initialize(SpeechConfig config);

    void startSession(PlaybackSession session);

    void processAudio(AudioFrame frame);

    void stopSession(String sessionId);

    void release();

}

识别结果：

RecognitionResult
    resultId
    sessionId
    generation
    text
    startTimeUs
    endTimeUs
    confidence
    isFinal

要求：

1. 英文识别结果优先输出。
2. 中间识别结果与最终识别结果需要区分。
3. 识别结果必须有会话标识。
4. 识别结果必须有时间信息。
5. 识别异常不能删除之前已经保存的字幕。
6. ASR 引擎必须能够替换。

具体模型和推理框架以目标设备实测结果为准。

十、翻译接口

统一接口：

public interface TranslationEngine {

    void initialize(TranslationConfig config);

    void translate(TranslationRequest request,
                   TranslationCallback callback);

    void cancel(String requestId);

    void release();

}

翻译请求至少包含：

TranslationRequest
    requestId
    sessionId
    generation
    subtitleId
    sourceLanguage
    targetLanguage
    sourceText

翻译结果至少包含：

TranslationResult
    requestId
    subtitleId
    translatedText
    status

状态：

PENDING
RUNNING
SUCCESS
FAILED
TIMEOUT
CANCELLED

翻译必须独立异步运行。

英文字幕不能等待翻译返回。

翻译失败时保留英文字幕。

十一、字幕数据模型

11.1 SubtitleRecord

每条字幕记录至少包括：

SubtitleRecord
    subtitleId
    sessionId
    generation

    startTimeUs
    endTimeUs

    englishText
    chineseText

    recognitionStatus
    translationStatus

    createdAt
    updatedAt

英文和中文文本必须独立管理。

11.2 字幕状态

英文识别状态：

RECOGNIZING
PARTIAL
FINAL
FAILED

中文翻译状态：

NOT_REQUESTED
PENDING
TRANSLATING
SUCCESS
FAILED
TIMEOUT
CANCELLED

中文翻译状态不得控制英文字幕有效性。

11.3 字幕显示模式

统一定义：

ENGLISH_ONLY
CHINESE_ONLY
BILINGUAL
OFF

模式切换只改变显示行为，不得删除字幕记录。

十二、字幕记录与调度队列

必须使用两个独立的数据层。

12.1 SubtitleRepository

负责保存字幕记录。

提供：

- insert。
- update。
- query。
- delete。
- queryBySession。
- queryByTimeRange。

具体存储实现可以采用 SQLite。

12.2 SubtitleScheduler

负责根据播放时间管理显示队列。

提供：

- enqueue。
- dequeue。
- rebuild。
- clear。
- seek。
- pause。
- resume。
- synchronize。

队列可以随时重建。

队列清空不能删除 SubtitleRepository 中的记录。

12.3 时钟恢复

当播放时间基准不可用：

1. 保留字幕记录。
2. 保留有效英文文本。
3. 保留已经完成的中文文本。
4. 暂停或调整调度。
5. 等待新的时间基准。
6. 根据字幕记录重建队列。

不得将音频时钟错误直接处理成字幕丢弃。

十三、会话管理

统一会话对象：

PlaybackSession
    sessionId
    generation
    sourceId
    startTime
    playbackState

每次新播放会话必须创建新的会话标识。

所有异步任务必须携带：

- sessionId。
- generation。

任务返回时必须验证会话是否仍然有效。

旧会话的识别或翻译结果不得污染新会话。

播放跳转时更新时间基准和调度队列，但不能无理由清除全部字幕记录。

十四、系统音频接入设计

14.1 主路径

系统音频接入是 LiveSub AI 的首选运行方式。

目标是独立于播放器获取系统播放音频。

14.2 实现要求

必须检查：

- Android 9 音频采集接口。
- ROM 实际权限。
- 系统音频策略。
- 音频路由。
- 系统服务部署条件。
- Root 环境下可行的安全实现方式。

必须区分 Root 权限和 Android signature 权限。

不得将普通录音能力等同于系统混音采集能力。

14.3 失败处理

如果系统音频接入在目标 ROM 上不可行或不稳定：

- 不修改字幕核心引擎。
- 不修改翻译接口。
- 不修改字幕记录模型。
- 使用统一播放器音频输入接口作为替代路径。

系统音频实现必须经过实际播放验证，不能仅凭接口存在就认定成功。

十五、系统级字幕显示

15.1 显示目标

字幕显示必须独立于具体播放器。

目标是在电视盒其他应用播放内容时，也能显示 LiveSub AI 生成的字幕。

15.2 实现候选

根据 Android 9 和目标 ROM 的实际权限选择：

- 独立系统服务。
- 合法授权的系统级窗口。
- 符合系统条件的悬浮窗口。
- 其他可行的系统显示机制。

不能把普通 Activity 的显示能力误认为系统级覆盖能力。

15.3 显示控制

必须支持：

- 仅英文。
- 仅中文。
- 中英双语。
- 关闭全部字幕。

显示模块与识别模块相互独立。

十六、模型和内存管理

目标设备只有 2GB RAM。

必须采用资源管理策略：

1. 模型按需加载。
2. 避免重复加载同一个模型。
3. 模型释放后及时释放相关资源。
4. ASR 与翻译任务合理调度。
5. 限制音频缓冲区。
6. 限制翻译任务积压。
7. 对异常任务设置超时和取消机制。
8. 避免长时间播放产生内存泄漏。

ASR 模型和翻译模型不能只根据参数量决定是否采用。

必须实际测量：

- 模型加载内存。
- 推理峰值内存。
- CPU 占用。
- 单句处理耗时。
- 连续运行稳定性。

十七、配置与持久化

配置和字幕记录分开管理。

配置包括：

- 字幕总开关。
- 字幕显示模式。
- 字体大小。
- 字幕位置。
- 字幕样式。
- 识别引擎配置。
- 翻译引擎配置。
- 音频输入来源。
- 性能相关设置。

字幕数据包括：

- 英文字幕记录。
- 中文翻译记录。
- 会话信息。
- 必要的时间信息。

缓存可以清理，但不能错误地把唯一字幕记录当作临时缓存删除。

十八、异常隔离要求

以下行为必须作为工程测试条件：

异常| 必须保证
翻译失败| 英文字幕正常
翻译超时| 英文字幕正常
翻译模型崩溃| 不影响字幕记录
ASR 临时失败| 保留已有字幕
音频输入中断| 保留已有字幕
时钟不可用| 字幕可重新调度
显示队列异常| 原始记录不丢失
播放器断开| 正确结束或隔离会话
新会话启动| 旧任务不能污染新会话
显示服务异常| 不破坏识别和翻译数据

十九、接口兼容与版本管理

未来播放器可能来自不同开发者，不能假设所有播放器使用相同的内部实现。

因此必须：

- 对外协议具有版本号。
- 音频数据格式明确。
- 时间单位明确。
- 会话规则明确。
- 事件定义明确。
- 兼容性检查明确。
- 错误状态明确。

新增字段时尽量保持向后兼容。

破坏性修改必须升级协议版本，并保留必要的适配策略。

播放器接口不得暴露 ASR 或翻译内部实现细节。

二十、测试与验收

正式工程必须建立以下测试类别。

20.1 单元测试

- 音频数据结构。
- 会话代次。
- 字幕数据模型。
- 翻译状态。
- 字幕模式。
- 调度队列。
- 时间转换。

20.2 模块集成测试

- 音频输入到 ASR。
- ASR 到英文字幕记录。
- 英文字幕到翻译模块。
- 翻译结果回写。
- 字幕记录到显示调度。
- 显示调度到显示层。

20.3 故障测试

重点验证：

- 翻译失败时英文字幕仍然存在。
- 音频时钟中断后能够恢复调度。
- 播放跳转不会出现旧字幕。
- 旧异步任务不会污染新会话。
- 显示关闭不会删除字幕数据。

20.4 目标设备测试

在 CM311-1SA 上验证：

- APK 安装和运行。
- ARM32 原生库加载。
- 实际内存占用。
- 音频输入。
- 英文识别。
- 中文翻译。
- 系统字幕显示。
- 长时间运行。
- 遥控器操作。

不能用电脑模拟成功代替目标电视盒的实测结果。

二十一、实现与变更管理

所有代码实现必须遵守：

1. 先实现公共数据模型和稳定接口。
2. 再实现各模块内部功能。
3. 每个模块通过统一接口通信。
4. 不允许为某个播放器复制字幕引擎。
5. 不允许为短期演示删除未来扩展能力。
6. 不允许将未经验证的功能标记为完成。
7. 不允许让翻译模块影响英文字幕。
8. 不允许让显示队列成为唯一字幕存储。
9. 不允许让音频时钟决定字幕数据是否存在。
10. 不允许把 VoxNexus 与 LiveSub AI 合并成一个项目。

如果后续确实需要调整接口或架构：

- 先说明调整原因。
- 分析对现有模块的影响。
- 检查是否违反 ARCHITECTURE.md。
- 更新相关技术文档。
- 再实施代码修改。

二十二、最终技术目标

LiveSub AI 最终应当具备：

- 独立系统音频输入能力。
- 统一播放器音频输入协议。
- 可替换英文语音识别引擎。
- 可替换中文翻译引擎。
- 独立英文字幕记录。
- 独立中文翻译记录。
- 独立字幕时间调度。
- 独立系统字幕显示。
- 完整会话管理。
- 适合 Android 9 ARM32 电视盒的资源管理。
- 面向未来播放器的兼容能力。

最终原则：核心系统只建设一套。系统音频和播放器音频只是不同输入来源。未来接入 TVBox、蜂蜜影视等播放器时，只增加必要适配，不重写字幕核心系统。

---

本文档为 LiveSub AI 正式技术设计规范。所有工程代码和接口实现必须与 ARCHITECTURE.md 保持一致。
