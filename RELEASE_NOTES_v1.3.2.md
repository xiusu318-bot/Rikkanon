# Rikkanon v1.3.2

> **⚠️ 更新说明（请谨慎更新）**：本次 `v1.3.2` 主要**优化了子代理相关逻辑与多子代理界面性能**，并**修复了工作区终端等工具调用阻塞点与非阻塞停止链路**。**本版本暂时未经充分测试（个人日常自用向），请谨慎更新，升级前建议先备份聊天记录与配置数据。**  
> 应用包名 `me.rerere.rikkahub.rikkanon`（与原版 RikkaHub 独立共存）；完整架构与历史更新记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

---

## 本次更新内容与相关文件

### 1. 工作区终端非阻塞化与锁超时保护（修复工具阻塞点）
- **相关文件**：
  - `terminal/src/main/java/com/termux/terminal/ByteQueue.java`
  - `terminal/src/main/java/com/termux/terminal/TerminalSession.java`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/WorkspaceTools.kt`
- **更新内容**：
  - PTY 输入改为非阻塞写入并移至 IO 线程（`ByteQueue.tryWrite` / `TerminalSession.writeNonBlocking`），缓冲区满或进程未读取 stdin 时直接返回 `status: "input_not_accepted"`，不再阻塞主线程或挂死工具调用；
  - 关标签、初始化模拟器、创建会话等主线程操作加 3 秒超时（`onMainBounded`），终端创建锁加 5 秒超时；
  - `kill` / `kill_all` 改为先在 IO 线程终止进程（`finishIfRunning`），再带超时同步移除界面标签。

### 2. 非阻塞停止链路与子代理有界删除
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`
- **更新内容**：
  - `stopGeneration`、`conversation_stop` 与 `conversation_send(interrupt=true)` 发出取消信号后立即返回，任务退出与中断工具状态补写移至后台收尾（`stopCleanupJobs`），并新增需确认停止时使用的 `stopGenerationAndWait`；
  - `conversation_delete` 最多等待 5 秒确认子代理停止，超时返回 `status: "not_deleted"` 且不删库，避免旧任务收尾写回幽灵会话。

### 3. 子代理调度、并发限流、等待与后台通知逻辑优化
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/SubAgentConcurrencyPool.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/tools/BuiltinToolUIs.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/tools/ToolUI.kt`
- **更新内容**：
  - `conversation_send` / `conversation_approve` 在 `wait=true` 时要求显式传入 `timeout_sec`，到点自动转后台并由后台通知主代理；
  - 向运行中子代理插话排入队列后立即返回（`delivery: "queued"`），停在待审批时返回 `delivery: "blocked_by_approval"`；超出并发上限时直接拒绝返回 `status: "rejected"`；
  - 新增 `conversation_wait` 工具（支持按时长、步数或 `return_on_first` 等待一个或一批子代理）与 `conversation_report` 重点标记工具；
  - 精简后台完成通知与同步返回（汇总工具调用总数、本轮最后 3 段正文、重点标记及经 `workspace_write_file` / `workspace_edit_file` 修改的文件清单），并修正内存空闲回收后的子代理运行状态判定。

### 4. 子代理按「步」分页读取与输出免截断
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/SubConversationJsonView.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`
- **更新内容**：
  - `conversation_read` 读取子代理改为按固定「步」编号分页（用户消息、助手正文、工具调用各算一步，默认返回最后 5 步，支持负数 `offset` 与 `prev_offset` / `next_offset` 翻页）；
  - `conversation_read`、`conversation_read_json`、`conversation_wait` 调用立即返回且免除 32KB 工具输出截断；`conversation_read_json` 支持长字符串按换行与折行编号翻页读取。

### 5. 新增「复制自己为子代理」（`fork_context`）与提示词隔离
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantSubAgentPage.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ChatToolFactory.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/transformers/WorkspaceReminderTransformer.kt`
- **更新内容**：
  - 助手「子代理管理 → 操作权限」新增「允许把自己作为子代理派发」开关（`subAgentAllowSelfFork`，默认关闭）；
  - `conversation_send` 新增 `fork_context: "task" | "full"`，支持克隆当前对话上下文创建 `[Fork]` 分身（深拷贝当前分支与附件，跳过重复记忆整理）；
  - 子代理会话（含分身）不再注入子代理控制工具提示。

### 6. 多子代理界面性能、轻量摘要查询与流式缓存优化
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ConversationList.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/db/dao/ConversationDAO.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `ui/src/main/java/me/rerere/ui/markdown/Markdown.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessage.kt`
- **更新内容**：
  - 子代理预览面板（`SubAgentPeekSheet`）改为 `LazyColumn` 懒加载，单条长消息默认截断预览（可点击展开/收起），并补齐会话引用计数以释放关闭后的空闲副本内存；
  - 数据库子代理查询跳过 `nodes` 大字段，顶栏与侧边栏改为仅对运行中子代理保持实时流订阅、空闲子代理读取轻量摘要，降低多子代理 / `[Fork]` 副本场景的内存占用与切回前台延迟；
  - 流式输出期间跳过向全局 `MarkdownDocumentCache` 写入中间前缀，待流式结束后再缓存。

---

## 安装包与校验

- **ARM64 正式包**：`Rikkanon_v1.3.2_Release_arm64-v8a.apk`（`versionCode = 195`，`20,827,061` 字节）
- **SHA-256**：`d7caf93b9ce930b5658de8bd9d7e813cac2a38f85a7c61e14d42c83951570b92`
- **签名**：证书 SHA-256 `5f0c7a18cad3188c259c7ee95125d7e205dae3027658519d41c2f4a8c7dacff8`（`CN=Rikkanon, OU=AnonTokyo`），与 `v1.3.1` 一致，可直接覆盖安装

---

## 修订包 `perf-fix`（流式主链路后台化、Markdown 增量分片缓存、多步输入缓存与子代理等待/读取性能优化）

> 版本号未变（`1.3.2`，`versionCode = 195`），签名一致，可直接覆盖安装。本次改动消除「高频事件 × 整份会话复制/全量重解析/高频轮询」的性能开销，不改变数据库结构、存储格式与对外交互行为。

### 1. 流式主链路移出主线程、增量节点更新与文件清理剥离
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/model/Conversation.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ConversationSession.kt`
  - `ai/src/main/java/me/rerere/ai/ui/Message.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/datastore/PreferencesStore.kt`
- **更新内容**：
  - `Conversation.updateCurrentMessages` 增加历史节点引用相等（`===`）短路，流式期间仅复制发生变化的尾部 `MessageNode`，未变化时原样返回 `this`；
  - 流式 `GenerationChunk.Messages` 更新跳过 `checkFilesDelete`（保留在 `saveConversation` 等持久化入口执行），同时为 `checkFilesDelete` 增加 `messageNodes ===` 快路径、空列表提前返回与 `HashSet` 差集匹配（`O(F)`）；
  - `launchGenerationJob` 与 `ConversationSession.finishGeneration` 移至 `Dispatchers.Default`；`finalizeInterruptedParts` 增加无待处理部件快路径；`checkpointConversationStep` 中的 `fillModelSnapshots` 与 `sanitizeBase64Images` 仅扫描 `>= dirtyFromNodeIndex` 的尾部脏节点；
  - `PreferencesStore.selectAssistant` 与 `update` 增加未变更短路，避免每次进入会话重复写盘。

### 2. `StreamChunkHandler` 缓冲拼接、输出转换按步切片与 Release 日志门控
- **相关文件**：
  - `ai/src/main/java/me/rerere/ai/ui/StreamChunkHandler.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`
  - `ai/build.gradle.kts`、`ai/src/main/java/me/rerere/ai/util/ProviderDebugLog.kt`
  - `ai/src/main/java/me/rerere/ai/provider/providers/`（`ChatCompletionsAPI.kt`、`ResponseAPI.kt`、`ClaudeProvider.kt`、`GoogleProvider.kt`、`InteractionsAPI.kt`）
- **更新内容**：
  - `StreamChunkHandler` 内部改用 `StringBuilder` 缓冲区累积正文、思考、工具参数与 Base64 图片增量（新增 `ingest(..., flush)` / `flush` / `estimateStreamingChars`），在节流窗口内避免逐 token 的 `O(n²)` 字符串重分配，仅在节流触发点、事件边界与流结束时统一物化；
  - `GenerationLoop` 中内置 `OutputMessageTransformer`（`transforms` / `visualTransforms` / `onGenerationFinish`）仅作用于当前步新增消息切片（`transformSliceFrom`）；未注册 `response.visual` 插件 Hook 时直接短路跳过，同时保留启用插件时的完整消息列表入参；预构建 `toolDisplays` 映射表；
  - 5 个 Provider 实现合并重复的 `json.encodeToString(requestBody)`，并将完整请求体与逐帧 SSE `onEvent` 日志纳入内联 `BuildConfig.DEBUG` 门控（Release 正式包零额外序列化开销、不在系统 `logcat` 留存明文对话）。

### 3. Markdown 流式增量分片解析与工具 JSON 单次记忆化
- **相关文件**：
  - `ui/src/main/java/me/rerere/ui/markdown/MarkdownParser.kt`
  - `ui/src/main/java/me/rerere/ui/markdown/Markdown.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessageReasoning.kt`
  - `ai/src/main/java/me/rerere/ai/ui/UIMessagePart.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessageCot.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessageTools.kt`
- **更新内容**：
  - 新增 `StreamingMarkdownParser`：流式期间（`useCache = false`）按安全顶层空行切分点（避开代码围栏、`$$` 公式、`<div style>` 等 HTML 容器与缩进续行）缓存前面已闭合分片的 `List<MarkdownBlock>`，每次刷新仅重解析末尾活跃分片；流结束切回 `useCache = true` 时自动同步标准完整解析结果至 `MarkdownDocumentCache`；
  - `ChatMessageReasoning` 补齐 `useCache = !loading`，避免流式思考前缀冲掉全局 512KB 正文缓存；
  - `UIMessagePart.Tool` 新增 `@Transient` 的 `inputAsJson()` 与 `outputAsJsonOrNull()` 记忆化缓存（不污染序列化 JSON、不改主构造参数），并对流式未闭合 JSON 直接快路径返回空对象，消除 `ChatMessageCot` / `EditedFilesList` / `ChatMessageTools` 反复解析开销。

### 4. 多步工具链输入转换快路径、文件元数据校验缓存与单列标题更新
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/ai/transformers/PlaceholderTransformer.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/transformers/TemplateTransformer.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/transformers/DocumentAsPromptTransformer.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/transformers/WorkspaceReminderTransformer.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/repository/WorkspaceRepository.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/skills/SkillManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/secret/SecretKeySanitizer.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt`
- **更新内容**：
  - `PlaceholderTransformer` 对不含 `{` 的文本及未命中的占位符键直接跳过（避免无占位符消息执行 22 次替换与 `BatteryManager` IPC），`TemplateTransformer` 对默认 `{{ message }}` 模板直接零拷贝返回；
  - `DocumentAsPromptTransformer` 在无文档附件时直接返回，并按 `(路径, 大小, lastModified, mime)` 内存 LRU 缓存 PDF/DOCX/PPTX/EPUB 提取结果；
  - `WorkspaceReminderTransformer` 复用已加载 `WorkspaceEntity` 计算 `layoutOf`、缓存本地工作区 `(shell, distro)`，并对本地 `AGENTS.md` / `os-release` 与 `SkillManager.parseSkillDir`（`SKILL.md`）按 `(exists, length, lastModified)` 做实时校验缓存（文件变动立即失效重读）；
  - `SecretKeySanitizer` 按密钥列表缓存预构建的编码指纹表，消除 `redactMessagePart` 内部重复构造；
  - `ChatVM.updateTitle` 改走 `ChatService.renameConversation`（已落库会话执行单列 `UPDATE title`）。

### 5. 子代理混合信号唤醒、按需步骤切片、`conversation_read_json` 快照缓存与终端/界面减负
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `ai/src/main/java/me/rerere/ai/ui/Message.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/SubConversationJsonView.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalPage.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/`（`ChatPage.kt`、`ChatList.kt`、`ChatSizeChecker.kt`、`ConversationList.kt`）
- **更新内容**：
  - `UIMessage` 新增 `@Transient` 缓存的 `finishedToolCountCached()`、`pendingToolsCached()` 与免拼全文的 `startsWithTextPrefix()`；`ChatService` 新增 `subAgentStateSignal` 状态变更信号流，`waitForSubConversations`、`waitForSubConversationProgress` 与后台完成通知改为「信号即时唤醒 + 1 秒兜底复核」，消除 100–250ms 高频全会话扫描轮询；
  - 新增零字符串拼接的 `countSubConversationStepsInMessage`，`sliceSubConversationSteps` 先轻量计算步号索引、仅对分页窗口命中的消息展开完整正文与工具输出；`waitForSubConversationProgress` 仅展开本轮消息；`SubConversationJsonView` 新增 4 槽位快照与折行缓存（按 `messageNodes ===` 引用匹配），翻页连读零重复序列化；
  - 终端页面底栏按键与 `writeToTab` 补齐 `Dispatchers.IO` + `writeNonBlocking`，`closeTab` 将 `finishIfRunning()` 移至 IO 线程；
  - `ChatInput` 发送回调与 `ChatList` 的 `onShare` 改用 `rememberUpdatedState(conversation)`，`ChatSizeChecker`、顶栏 `childIds` 与侧边栏 `currentChildIds` 改用轻量标量 `remember` key，在不改动任何 Custom UI 插槽契约的前提下阻断流式期间每帧深比较与无关重组。

### 修订包安装包与校验

- **ARM64 正式包**：`Rikkanon_v1.3.2_Release_arm64-v8a_perf-fix.apk`（`versionCode = 195`，`20,845,401` 字节）
- **SHA-256**：`58470bc5fe0f53e48537a53b9e8ba202707b17358dd150a3e186f99e3b838342`
- **签名**：证书 SHA-256 `5f0c7a18cad3188c259c7ee95125d7e205dae3027658519d41c2f4a8c7dacff8`（`CN=Rikkanon, OU=AnonTokyo`），可直接覆盖安装
