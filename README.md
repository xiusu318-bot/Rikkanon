<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Rikkanon Icon" width="110" />
  <h1>Rikkanon</h1>
  <p><b>基于 <a href="https://github.com/re-ovo/rikkahub">RikkaHub</a> 二次开发的个人向 Android AI Agent 客户端</b></p>
  <p>
    <a href="https://github.com/xiusu318-bot/Rikkanon/releases/latest"><img src="https://img.shields.io/github/v/release/xiusu318-bot/Rikkanon?label=Release&color=ff7eb6" alt="Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL--3.0-blue.svg" alt="License: AGPL-3.0" /></a>
    <a href="MOD_DOCS.md"><img src="https://img.shields.io/badge/Docs-MOD__DOCS.md-success" alt="MOD_DOCS" /></a>
    <a href="CUSTOM_UI_DOCS.md"><img src="https://img.shields.io/badge/UI-CUSTOM__UI__DOCS.md-00b4d8" alt="CUSTOM_UI_DOCS" /></a>
    <a href="ADVANCED_PROMPT_DOCS.md"><img src="https://img.shields.io/badge/Prompt-ADVANCED__PROMPT__DOCS.md-orange" alt="ADVANCED_PROMPT_DOCS" /></a>
    <a href="PLUGIN_API_DOC.md"><img src="https://img.shields.io/badge/Plugin-PLUGIN__API__DOC.md-purple" alt="PLUGIN_API_DOC" /></a>
  </p>
</div>

---

> [!WARNING]
> ### ⚠️ 更新预警与项目声明（使用前必读）
> 1. **📢 `v1.3.3` 更新说明（子代理嵌套主代理/子代理/嵌套子代理三层架构、状态判据统一与面板分区折叠）**：
>    - 本次 `v1.3.3` 新增子代理嵌套（最多主代理、子代理与嵌套子代理（三层级））、回退了上一轮过于激进的 LaTeX 渲染防线，并统一了子代理状态判据、给顶栏面板与抽屉加了分区折叠。**本版本更新仍然未经充分测试（个人日常自用向），请谨慎更新，升级前建议先备份聊天记录与配置**。
>    - `v1.3.2` 主要优化了子代理调度、读取与多子代理界面性能，并修复了工作区终端等工具调用阻塞点及非阻塞停止链路。
>    - `v1.3.1` 集中修复了 `v1.3.0` 中的多个重大 Bug（长文本渲染卡顿与 OOM、多助手切换后后台唤醒导致主代理消失错位、子代理并发槽位泄漏、编辑器获焦回顶与 Release 状态恢复崩溃等），稳定性相比 `v1.3.0` 明显提升。
>    - **关于新增「主题美化（界面自定义）」功能的说明**：这个模块**目前不太稳定，也不太好用**（默认关闭）。因为个人爱好原因，宿主侧**只做了偏底层的底座能力**，没有提供省事的一键换皮模板或现成封装；如果只是简单改色还好，**想把界面彻底改成另一种风格基本需要手写代码覆盖很多插槽和页面，并不灵活方便**，唯一相对好一点的地方大概是限制少、相对自由一些。
> 2. **🚨 插件系统无限制与源码自审声明（重要）**：
>    - **请务必了解所安装插件的全部源代码及具体作用**：在导入和启用任何插件前，请确保它是你自己编写的代码，或你已完整审阅并明确知晓其全部源码与行为逻辑。
>    - **App 层面没有任何针对插件的限制**：出于个人需求（不喜欢繁琐的安全限制与沙盒阉割），**Rikkanon 在应用层面对插件完全开放底层控制能力**。插件在声明权限后即可读写对话、修改全局设置与提示词预设、拦截改写底层 HTTP 请求与 SSE 响应流、发起网络请求以及操控本地工作区终端与子代理；声明 `native` / `hook` 权限后还可通过 `rikka.java` / `rikka.host` / `rikka.hook` 调用宿主与系统的任意代码、Hook 任意方法，请使用者自行对所加载的插件代码负责。
> 3. **个人自用向二次开发 & 经典交互保留**：
>    - 本项目基于上游开源项目 [RikkaHub](https://github.com/re-ovo/rikkahub) 进行个人向改造，与上游官方无关；提示词预设编排、`@D` 深度注入、世界书与正则深度过滤等设计理念源自 [SillyTavern（酒馆）](https://github.com/SillyTavern/SillyTavern)，特此感谢原作者与社区。
>    - 因个人习惯保留了较多 2.5.6 版本的紧凑卡片与弹窗交互（如一体式卡片、提供商与 MCP 弹窗配置、聊天页单层 `+` 面板、会话配置实时跟随助手设定等）。若更喜欢现代化的 Material 3 Expressive 设计与稳定完整的官方体验，推荐前往下载 [**上游官方原版 RikkaHub**](https://github.com/re-ovo/rikkahub)。
>    - 支持与原版 RikkaHub 共存安装（独立包名 `me.rerere.rikkahub.rikkanon`）。记忆库模块中新增的「后台自动整理记忆」等开关平时较少自用，可能存在细节问题。

---

## 📚 文档导航

| 文档 | 说明 |
|---|---|
| [**`MOD_DOCS.md`**](MOD_DOCS.md) | 二开功能模块说明与版本更新记录 |
| [**`CUSTOM_UI_DOCS.md`**](CUSTOM_UI_DOCS.md) | 主题美化（`.ui.js`）接口说明与宿主字段速查字典 |
| [**`ADVANCED_PROMPT_DOCS.md`**](ADVANCED_PROMPT_DOCS.md) | 高级提示词组装、JSON 显式缓存编排、世界书与深度正则说明 |
| [**`PLUGIN_API_DOC.md`**](PLUGIN_API_DOC.md) | JS 插件开发与注册接口文档（含 `rikka.java` / `rikka.host` / `rikka.hook`） |
| [**`PLUGIN_DESIGN.md`**](PLUGIN_DESIGN.md) | JS 插件系统运行时与架构设计说明 |

---

## 📌 v1.3.3 更新内容（子代理嵌套主代理/子代理/嵌套子代理三层架构、状态判据统一与面板分区折叠）

> **⚠️ 说明**：本次更新新增子代理嵌套（最多主代理、子代理与嵌套子代理（三层级））、回退了上一轮过于激进的 LaTeX 渲染防线，并统一了子代理状态判据、给顶栏面板与抽屉加了分区折叠。**仍然未经充分测试，请谨慎更新（升级前建议先备份数据）**；完整记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

1. **子代理嵌套（最多主代理、子代理与嵌套子代理（三层级））**：主代理助手新增 `subAgentNestingIds` —— 勾选已绑定的某个助手，允许它作为子代理运行时再派发一层自己的子代理；未授权的子代理拿不到任何子代理控制工具，嵌套子代理（父会话本身是子代理）永远拿不到。层级编号为 `sub_1` / `sub_1.1`，`conversation_read` / `conversation_read_json` 新增 `include_nested_sub_agents`（默认只看直接子代理，且该参数与说明仅在授权过再派发时才暴露）。
2. **LaTeX 渲染防线回退**：只保留单条公式长度上限（行内 500 / 块级 2000）、零风险缓存与去重复解析；移除解析预算、`LatexOutcome` 三态与 Deferred 重试、行内公式「按消息计数 + 换 `MarkdownComponents` 实例强制整段重排」，以及会误伤正常公式的 `looksLikeLatex` 过滤。
3. **子代理状态判据统一**：新增 `ChatService.subAgentState()` / `subAgentTreeState()` 三值判据（`Active` / `Failed` / `Done`，含一层后代 rollup），顶栏面板、抽屉与 `conversation_read` 总览共用同一套；补齐 `interrupted_by_agent`（主代理主动停止）与 `incomplete`（单轮工具调用步数用尽）两个此前完全没有状态的情况 —— 步数耗尽此前落进 `idle`，主代理会误以为干完了。完成通知、`conversation_send` 同步返回与 `conversation_wait` 分类器同步认识新状态。
4. **面板与抽屉分区折叠**：顶栏面板默认只列 Active + Failed，已正常结束的折进底部 `空闲 / 已结束 (N)`；嵌套子代理按父分组、默认折叠（`▸ N`），展开后**紧跟父卡片**（此前全部堆在列表末尾）；胶囊只数需要关注的数量（此前把嵌套与已结束的全算进去）；抽屉的子代理行同样给嵌套折叠，折叠时不再订阅嵌套子代理的实时流、也不拉摘要。折叠状态持久化在 `Settings` 中。
5. **主代理总览**：`active_sub_conversations` 只列 Active + Failed，新增 `inactive_count` 与 `include_inactive` 参数（默认不列已结束的）；每条新增 `state` 字段；`running` / `sub_agents_running` 改用统一判据。「标记已消费」仍对全部子代理执行，只过滤输出。
6. **状态点配色与卡片交互**：运行中 `green6` 呼吸、待你审批琥珀色、失败 / 未完成红色、空闲 / 已结束**空心环**（固定语义色，不随主题与动态取色变化）；面板卡片的「删除」改为**长按菜单**（与抽屉一致），卡片上只留「停止」「全屏」，按钮触摸目标 18dp → 32dp；窥屏半窗头部按钮下移独立一行，标题不再被截断。
7. **插件监听可注销**：新增 `rikka.off(id)`，此前只有 `rikka.ui.unmount` 能注销，Hook 类监听一旦注册就挂到插件卸载为止，插件无法做「只在某个条件下监听」；现在所有 `register*` / `on` / `onStream` / `intercept` 返回的 id 都能注销（详见 [`PLUGIN_API_DOC.md`](PLUGIN_API_DOC.md) 第四章第 10 节）。同时把 42 处 `printStackTrace()` 换成带 TAG 的 `Log.w`（便于按模块筛日志；**给模型看的工具错误输出未改动**）。

---

6. **防崩溃逃生出口与 adb 诊断模式**：
   - 新增启动健康度判定（`LaunchGuard`）：监测连续异常退出或 ANR，达到阈值自动启动逃生出口（进入最小安全模式，跳过插件与自定义 UI 编译，并隔离故障会话不再自启）。
   - 设置读取失败容灾：移除异常强退逻辑，增加降级载入与自动备份恢复机制，杜绝配置解析异常导致应用变砖。
   - 新增独立 adb 诊断模式（`DiagnosticActivity`）：零框架依赖，可通过 adb 命令配合 PIN 码唤起，支持一键脱敏导出日志、恢复设置备份及清理异常数据。
   - 入口：`设置 → 数据设置 → 防崩溃设置`（详见 [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md)）。
7. **工作区终端 Pty 工具重构（解耦「写-等-读」一体化阻塞，支持异步打断与互斥保护）**：
   - **拆解「写-等-读」强绑定，解耦调用链路**：彻底改变过去“输入指令后必须死等终端、等完才返回输出”的单次阻塞设计。
     - **异步发完即走**：新增 `wait_ms=0` 支持，输入命令后立即返回会话，不占用当前工具轮次；
     - **按需分步读屏**：不传 `input` 即为纯净读屏与增量获取，由模型根据需要自主决定轮询时机，无需为了看输出而反复发送空指令或盲等；
     - **弹性长等待与随时打断**：`wait_ms` 取消上限（默认 15000ms），并在生成停止或插话时支持即时打断等待循环，最多缓冲 300ms 捕获当前时刻的屏幕快照（返回 `status: "wait_cancelled"`）落库，终端进程后台保持运行。
   - **会话并发保护与防踩踏围栏**：同一终端会话在同一时刻限制并发交互，防止多个操作并发读写破坏增量输出游标与尾部锚点；`list_only`（列表查看）与 `kill`（终止会话）走无阻塞专用通道。
   - **参数冲突防御与创建锁保护**：显式拦截 `id` 与 `new_session=true` 冲突传参；界面侧创建锁增加 5 秒超时保护，彻底消除初始化卡死导致终端长期假死报忙的问题。
   - **涉及代码**：`app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`、`data/ai/tools/WorkspaceTools.kt`、`service/ChatService.kt`。

8. **压缩上下文模式与自动压缩系统重构**：
   - **三种压缩模式可选（模型设置 → 压缩设置）**：
     - **常规模式（Legacy）**：保留原有对话压缩链路，行为兼容；
     - **文档式压缩（Document-based）**：通过引导模型调用 `write_compression_document` 工具，将长上下文提炼为若干结构化文档，支持设定文档数量建议与单份 Token 上下限约束；
     - **段落式压缩（Segment-based）**：根据设定的消息步长分段，将历史上下文完整转为无损 XML（含正文、思考过程、工具入参与调用结果，杜绝静默截断）分别摘要后合并。
   - **多层级自动压缩触发**：在助手基础配置、子代理工具管理面板与嵌套子代理设置中提供自动化压缩卡片。支持按消息条数上限或 Token 上限双阈值触发，仅在轮次间隙调度，保障对话连续性。
   - **子代理压缩授权（`conversation_compress` 工具）**：主代理可按需向子代理下发压缩指令，新增独立权限开关（`subAgentAllowCompress` / `subAgentApproveCompress`），与常规打断停止权限隔离。
   - **涉及代码**：`app/src/main/java/me/rerere/rikkahub/data/datastore/CompressMode.kt`、`data/ai/ConversationXml.kt`、`data/ai/TokenEstimate.kt`、`data/ai/tools/ConversationTools.kt`、`service/ChatService.kt`、`ui/pages/setting/CompressSettingsCard.kt`、`ui/components/ai/AutoCompressSettingsCard.kt`。

9. **默认模型与提示词拼装架构更新（任务提示词预设系统）**：
   - **提示词组装模式规范化**：解耦原有单一硬编码提示词逻辑，为标题生成、建议词推荐、全文翻译、OCR 识别及三种压缩模式等 7 类特定子任务提供独立的提示词拼装预设。
   - **预设积木式编排**：复用 `PromptBlock` 底座，提供固定的 `📌 任务内容` 锚点块，支持灵活拖拽调整指令与注入位置，兼容角色定制、空白角色继承以及原生 JSON 块直通。
   - **平滑迁移保障**：旧版单一字符串提示词在初次载入时自动迁移为标准预设块，高级提示词模式关闭时仍可独立正常运作。
   - **涉及代码**：`app/src/main/java/me/rerere/rikkahub/data/model/TaskPrompt.kt`、`data/datastore/SettingsNormalization.kt`、`ui/pages/setting/TaskPromptEditor.kt`、`ui/pages/setting/SettingModelPromptPage.kt`、`SettingModelPage.kt`。
---

## 📌 v1.3.2 更新内容（优化子代理相关逻辑与界面性能、修复工具阻塞点）

> **⚠️ 说明**：本次更新主要优化子代理相关逻辑与多子代理界面性能，并修复工作区终端等工具调用阻塞点。**本版本暂时未经充分测试，请谨慎更新（升级前建议先备份数据）**；完整记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

1. **工作区终端非阻塞化与锁超时保护**（`terminal/src/main/java/com/termux/terminal/ByteQueue.java`、`TerminalSession.java`、`app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`、`data/ai/tools/WorkspaceTools.kt`）：PTY 输入改为非阻塞写入并移至 IO 线程，缓冲满或无响应时直接返回 `status: "input_not_accepted"`；关标签、模拟器初始化、创建会话等主线程操作加 3 秒超时，终端创建锁加 5 秒超时；`kill` / `kill_all` 先在 IO 线程杀进程再移除界面标签。
2. **非阻塞停止链路与子代理有界删除**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`data/ai/tools/ConversationTools.kt`）：`stopGeneration`、`conversation_stop` 与 `conversation_send(interrupt=true)` 发出取消信号后立即返回，收尾移至后台（`stopCleanupJobs`），新增 `stopGenerationAndWait`；`conversation_delete` 最多等 5 秒确认子代理停止，超时返回 `status: "not_deleted"` 且不删库。
3. **子代理调度、并发限流、等待与通知优化**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`service/SubAgentConcurrencyPool.kt`、`data/ai/tools/ConversationTools.kt`、`ui/components/message/tools/BuiltinToolUIs.kt`、`ToolUI.kt`）：`conversation_send` / `conversation_approve` 在 `wait=true` 时要求显式传入 `timeout_sec`；向运行中子代理插话立即返回（`delivery: "queued"`），待审批阻塞返回 `delivery: "blocked_by_approval"`，超出并发上限直接拒绝（`status: "rejected"`）；新增 `conversation_wait`（支持按时长、步数或 `return_on_first` 等待）与 `conversation_report` 重点标记工具；精简后台完成通知与同步返回（汇总工具调用总数、最后 3 段正文、重点标记与修改文件清单）。
4. **子代理按「步」分页读取与免截断**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`data/ai/tools/ConversationTools.kt`、`data/ai/tools/SubConversationJsonView.kt`、`data/ai/GenerationLoop.kt`）：`conversation_read` 读取子代理改为按固定「步」编号分页（默认最后 5 步，支持负数 `offset` 与 `prev_offset`/`next_offset`）；`conversation_read`、`conversation_read_json`、`conversation_wait` 立即返回且免除 32KB 工具输出截断。
5. **新增「复制自己为子代理」（`fork_context`）与提示词隔离**（`app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt`、`ui/pages/assistant/detail/AssistantSubAgentPage.kt`、`data/ai/tools/ChatToolFactory.kt`、`data/ai/tools/ConversationTools.kt`、`service/ChatService.kt`、`data/ai/transformers/WorkspaceReminderTransformer.kt`）：助手子代理操作权限新增「允许把自己作为子代理派发」开关（默认关），支持在 `conversation_send` 中传入 `fork_context: "task" | "full"` 克隆当前会话上下文为 `[Fork]` 分身；子代理会话不再注入子代理控制工具说明。
6. **多子代理界面性能、轻量摘要查询与流式缓存优化**（`app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`、`ChatVM.kt`、`ConversationList.kt`、`data/db/dao/ConversationDAO.kt`、`data/repository/ConversationRepository.kt`、`ui/src/main/java/me/rerere/ui/markdown/Markdown.kt`、`ui/components/message/ChatMessage.kt`）：`SubAgentPeekSheet` 改为 `LazyColumn` 懒加载、超长消息截断可展开并补齐空闲回收引用计数；数据库子代理查询跳过 `nodes` 大字段，顶栏与侧边栏仅对运行中子代理保持实时流订阅、空闲子代理读取轻量摘要；流式输出期间跳过向全局 `MarkdownDocumentCache` 写入中间前缀。
7. **`perf-fix` 修订包：流式主链路减负、Markdown 增量分片、多步输入缓存与子代理等待/读取性能优化**（详见 [`RELEASE_NOTES_v1.3.2.md`](RELEASE_NOTES_v1.3.2.md)）：生成任务与收尾切至 `Dispatchers.Default`，`updateCurrentMessages` 按引用跳过历史节点复制，流式帧剥离 `checkFilesDelete`，`StreamChunkHandler` 改用 `StringBuilder` 节流物化，Provider 请求体/SSE 日志纳入 `BuildConfig.DEBUG` 门控；新增 `StreamingMarkdownParser` 闭合前缀分片缓存、思考块补齐 `useCache = !loading`、`UIMessagePart.Tool` 挂载 `@Transient` JSON 单次解析缓存；为 `Placeholder` / `Template` / `DocumentAsPrompt` / `WorkspaceReminder` / `SkillManager` / `SecretKeySanitizer` 增加快路径与基于文件 `(size, mtime)` 的实时校验缓存，手动改标题改为单列更新；子代理等待改为 `subAgentStateSignal` 即时唤醒 + 1s 兜底、`conversation_read` 按分页窗口按需展开步骤、`conversation_read_json` 增加快照缓存，并补齐终端 UI 非阻塞写入/关页与聊天页 Compose 重组隔离。

---

## 📌 v1.3.1 更新内容（修复多个重大 Bug，虽仍未充分测试但建议更新）

> **说明**：本次更新集中修复了多个较严重的重大 Bug，**虽然作者依然未做全场景充分测试，但整体稳定性相比 `v1.3.0` 明显改善，建议更新**（升级前仍建议先备份数据）。完整历史更新记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

1. **密钥代名词双模式与脱敏熔断加固（`SecretKeySanitizer` / `WorkspaceSecretFileGuard`）**：
   - 单条密钥支持切换 **「仅执行时替换」**（默认，写/改文件不展开真值，仅替换命令入参本身并将刚变动文件中的真值洗回代名词，拉取文件含未传参代名词时在原输出后追加提示）与 **「全局替换」**；排除内部子代理通信（`conversation_*`）、记忆库（`memory_*`）、提问（`ask_*`）与剪贴板工具入参展开；
   - 工具返回前逐字段解包 JSON 脱敏（覆盖 `stdout`、`stderr`、插件 `onProgress` 与 `workspace_edit_file` 编辑 Diff），静默还原常规回显，统一私有域名与去前缀核心的编码指纹，新增四相位容错 `base64`（防截断残段）、双相位 `hex`、`gzip`/zlib 解压、百分号/转义与 `rev` 反转的双层递归解码归一化扫描，结合 `od`、`xxd`、`hexdump`、字符拼接与滑窗检测，命中探测时直接将整块输出（含同载荷附属通道）置空熔断并附零泄密格式诊断。
2. **单块超长文本、思考块与密集换行渲染性能修复（防卡顿与防 OOM）**：
   - 移除正文气泡、代码块与思考链卡片内外嵌套的 `animateContentSize` 弹簧动画（消除每次换行触发 120Hz 全量段落重排风暴），并为流式输出改为按当前消息长度自适应的 UI 刷新节流（`< 8K` 字原生 60/120Hz 零人为节流、`>= 8K` / `>= 24K` 字逐步 60/30fps 防重排）与无正则回溯的 `<think>` 扫描；
   - 思考块 `Preview` 预览窗改为仅渲染末尾窗口（展开时渲染全文）、重写 `extractThinkingTitle` 消除全文切行与循环内编译正则、下沉计时器状态读取；将 `MarkdownDocument` 提升至 `SelectionContainer` 分支外并加入字符权重受控的 LRU 缓存与超长首帧异步解析；
   - 超长 Markdown（`> 20K` 字符）按安全顶层空行切分为 ~16KB 分片解析以大幅降低 Jsoup DOM 内存峰值，单块多段落/多列表项自动合并为分组 `AnnotatedString`（减少 90%+ `LayoutNode`），并对超长单块、代码块（行号合并为单 `Text` + 修复换行行号绕过 4K 高亮上限）、表格与 Diff 增加分段展开保护。
3. **子代理并发限流、精准读取/JSON 兜底、多助手隔离与侧边栏交互修复**：
   - 重构并发限流池（`SubAgentConcurrencyPool`），修复排队任务被取消时未在 `NonCancellable` 中清理导致的并发槽位永久泄漏与 `"排队等待"` 状态残留；调高子代理并发上限后实时按 FIFO 唤醒等待队列；
   - 新增会话级 `saveMutex` 与单事务原子 `upsertConversation`，解决子代理并发落库失败；将自动标题/建议改为单列更新（子代理跳过自动建议），结合原子状态更新与 `mergeSubAgentRegistrationConfig` 防止主对话 `subAgentIdMap`/`childConversationIds` 被旧快照覆写，并补齐数据库按 `parentConversationId` 反查自愈，彻底避免“后台已跑但主代理检索不到”的幽灵子代理；
   - **子代理精准读取与虚拟 JSON 文件兜底**：`conversation_read` 读取子代理时未传 `offset` 改为默认返回末尾最近 5 条（时间正序并附 `omitted_earlier_messages`/`has_more_after` 提示），新增 `roles`（角色过滤）、`include`（按需开关 `text`/`reasoning`/`tool_summary`/`tool_input`/`tool_output`/`attachments`/`usage`）、`tool_call_ids`（点查单步工具完整入参/输出）与 `max_chars`；新增兜底工具 `conversation_read_json`，仅基于子代理对话区底层存储（不含预设/工具定义，剥离不透明签名与 Base64 二进制、展开 JSON 入参），支持按行范围（含负行号倒数）、`json_path` 子树切片与 `query` 关键字检索阅读；
   - **后台唤醒会话归属隔离修复**：修复切换至其他助手或长时间查看子代理超过 5 秒导致主代理内存会话空闲回收后，后台自动唤醒误拿带 UI 当前助手 ID 的占位空壳覆写数据库，导致原主代理消失并异常迁移至其他助手的问题；所有后台唤醒/发送/重生成/审批/父子注册入口强制先加载数据库真身，`saveConversation` 新增占位壳拦截防线，侧边栏进入子代理时静默补载父会话；
   - 修复进入子代理助手或子代理会话时左侧抽屉隐藏记录导致无法点击的问题：子代理仅在主代理助手的可见主对话树下折叠挂载，在子代理自身助手左侧列表中直接展示可点击条目（含 `🤖` 标识与运行状态点），并补充静默按需加载避免冷启动标题退化。
4. **消息/工具编辑器防获焦回顶与 Release 包 `BadParcelableException` 修复**：
   - 重构消息部件/JSON 编辑器（`MessagePartsEditorSheet`）与单工具编辑器（`ToolCallEditorContent`）：多行输入框全面升级为新版 `TextFieldState` + 独立 `scrollState` + 稳定 `key(draft.id)`（不走 `rememberTextFieldState` 防大消息 `TransactionTooLargeException`），拆分为固定顶底栏 + 独立滚动内容区 + `imePadding()` 并关闭编辑态弹窗拖拽手势冲突，修复滚到底部内容点击编辑时因初始光标归零被强行拉回顶部的问题；
   - 在 `proguard-rules.pro` 强保留 `kotlin.uuid.UuidSerialized` 及 `Serializable`/`Externalizable` 反射序列化契约成员（`readResolve` / 无参构造等），并将 `ChatList` 列表 `key` 改为字符串，解决 Activity 重建恢复 Compose `SaveableStateHolder` 时 R8 裁剪导致的反序列化崩溃。

---

## 🚀 安装包下载

前往 [**GitHub Releases 页面**](https://github.com/xiusu318-bot/Rikkanon/releases/latest) 获取安装包（独立包名，可与原版 RikkaHub 共存；**升级前建议先备份数据**）：

- 📱 **ARM64 正式发布包（推荐）**：[](https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.3/Rikkanon_v1.3.3_Release_arm64-v8a_noxmlcap.apk)
  - ，约 ，签名证书与此前版本一致，可直接覆盖安装
  - **SHA-256**：
- 📦 上一版：[](https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.2/Rikkanon_v1.3.2_Release_arm64-v8a_perf-fix.apk)

---

## ✨ 二开功能概览

> 详细说明请参阅 👉 [**`MOD_DOCS.md`**](MOD_DOCS.md)。

1. **🎨 主题美化 / 界面自定义（实验性底座）**：默认关闭；通过内置 QuickJS 脚本覆盖配色、字体、切角形状、组件样式、聊天骨架插槽或重写二级页面。仅提供底层底座能力，深度定制需覆盖大量界面，不够便捷且可能存在较多问题。
2. **🔌 JS 插件系统（`:plugin`）**：基于 QuickJS（ES2020 ES Module），支持自定义工具（含流式气泡渲染与 `ctx.askUser`）、分层请求/SSE 拦截改写、底层服务流式同步、配置表单与 WebView 面板，以及 `rikka.java` / `rikka.host` / `rikka.hook` 原生层访问（使用前请务必自审插件源码）。
3. **🧩 高级提示词模式、世界书与深度正则**：提供 6 个平权内置模块与对齐酒馆标准的 `@D` 深度注入、预设导入和双保存防误触；支持常规正文/思维链回传与原生 JSON 数组元素直通（如自定义 `cache_control` 缓存断点）；内置蓝绿灯递归世界书与三阶段深度过滤正则。
4. **🌐 多代理分模块出站 & 本地沙盒透明出网**：支持多 `HTTP`/`HTTPS`/`SOCKS5` 代理节点管理与测速，可为 LLM、工作区沙盒、MCP 分别指定代理；本地沙盒通过 libc 层预加载实现无代理环境变量痕迹的远端 DoH 解析与 TCP 转发。
5. **🖥️ 工作区持久化交互式多终端（`workspace_terminal`）**：跨主对话、子代理与终端界面共享伪终端池（支持本地沙盒与远程 SSH），提供进程树状态检测、增量输出 + 屏幕快照、工作区工具「启用/审批」分离及沙箱常见兼容补丁。
6. **🤖 子代理（Sub-Agent）多助手绑定与主从跟随 UI**：支持绑定多个助手作为子代理、标签职责说明注入、`sub_N` 局部路由与主对话分支（Fork）克隆隔离、5 级控制权限、逐工具「用户/主代理」双轨审批、中断唤醒，以及顶栏窥屏小窗与抽屉树状缩进。
7. **⚡ 生成控制与消息编辑扩展**：支持同轮多工具并发、连续工具期间免暂停插话（Steer）、单步增量落库、单工具参数/结果编辑重跑与双层 Roll、整条消息可视化/JSON 双模式编辑器、密钥代名词双模式（默认仅执行时替换 + 全局替换归一化熔断脱敏）、`ask_key` 工具、提供商重写继承及模型多选批量删除。

---

## 🔄 同步上游 RikkaHub (`3.1.0` / `3.1.1`) 更新说明

本项目在保留个人交互习惯的基础上，同步合并了上游 [re-ovo/rikkahub](https://github.com/re-ovo/rikkahub) 的多项更新（感谢上游原作者）：
- **SSH 远程工作区 & `:terminal` 模块升级**：已与持久化多终端和顶栏窥屏小窗适配；
- **后台生成悬浮窗**：接入中途插话并过滤后台子代理会话；
- **APK 体积缩减与 PRoot 升级**：纯 Kotlin PDF 提取、CameraX + zxing 扫码、Compose 图片裁剪、`libsimple.so` 全文搜索与 Release R8 压缩；
- **其他功能**：工具调用耗时显示、内置 `models.dev` 模型目录、独立记忆整理模型、聊天 Markdown 工作区图片渲染与图片涂鸦画板等。

---

## 🛠️ 构建说明

```bash
./gradlew assembleDebug    # 构建 Debug 包
./gradlew assembleRelease  # 构建 Release 包
```

---

## 🙏 致谢与开源协议

- **感谢 [re-ovo/rikkahub](https://github.com/re-ovo/rikkahub)**：本项目基于 RikkaHub 二次开发，诚挚感谢原作者 [re-ovo](https://github.com/re-ovo) 及所有上游贡献者的开源分享。
- **感谢 [SillyTavern（酒馆）](https://github.com/SillyTavern/SillyTavern)**：提示词预设编排、`@D` 对话深度注入、世界书与正则深度过滤等设计理念源自 SillyTavern。
- **开源协议**：本项目遵循与上游一致的 [**GNU Affero General Public License v3.0 (AGPL-3.0)**](LICENSE) 开源协议。
