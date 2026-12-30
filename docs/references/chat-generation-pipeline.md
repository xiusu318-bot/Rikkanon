# 消息生成链路文档

本文档描述从用户发送消息到 AI 回复与连续工具调用完成的完整数据流、核心类职责及扩展介入点。

## 核心类概览

| 类 | 职责 |
|---|---|
| `ChatService` | 编排入口，管理活跃会话、中途插话（Steer）、审批恢复、工具尾部原上下文直接续跑、子代理唤醒与增量落库 |
| `ConversationSession` | 单个会话的运行时状态容器（引用计数、生成 `Job`、待注入插话队列、中断收尾） |
| `GenerationLoop` | 核心多步生成引擎（`Flow<GenerationChunk>`），驱动请求组装、流式解码与并发工具执行 |
| `PromptInjectionTransformer` / `LorebookScanEngine` | 高级提示词预设轨道编排、JSON 块直通、`@D` 深度注入与世界书增量扫描 |
| `SecretKeySanitizer` / `WorkspaceSecretFileGuard` | 密钥代名词双模式（默认仅执行时替换 + 变动文件洗回与拉取文件提示 + 多形态解码归一化熔断脱敏） |
| `PluginBridge` / `PluginInterceptor` | JS 插件工具桥接（含 `ctx.progress` / `ctx.askUser` 与暂停计时）及分层请求/响应 Hook |

---

## 完整生成链路

```text
用户发送消息（或 Steer 免暂停插话）
    │
    ▼
ChatService.sendMessage()
    ├── [若当前正在执行工具且支持 Steer] 入队待注入插话，下一 Step 自动合入上下文
    ├── 否则取消上一个 Job（cancel + join）并收尾未完成部件（finalizeInterruptedParts）
    ├── 用户文本预处理：input.beforeSave 插件 Hook + 助手正则（scope=USER）
    ├── 追加 UIMessage(USER) 到 Conversation.messageNodes 并保存初始检查点
    └── 启动 GenerationLoop.generateText()  ← Flow<GenerationChunk>
            │
            ├─ Step 循环（支持单轮步数上限与连续工具链）
            │
            ├─ 1. 组装请求消息与参数
            │       ├── chat.history 插件 Hook（纯真实对话历史）
            │       ├── limitContext() 上下文窗口裁剪
            │       ├── 世界书扫描（LorebookScanEngine 链式哈希增量扫描 + lorebook.activated Hook）
            │       ├── 高级提示词预设轨道组装（preset.beforeAssemble Hook + @D 注入 + JSON 块直通）
            │       ├── prompt.assembled 插件 Hook
            │       ├── InputMessageTransformer 管道（宏展开、文档转文本、OCR、工作区提示、请求期正则）
            │       └── messages.beforeSend & params.beforeSend 插件 Hook
            │
            ├─ 2. 调用 Provider（经 PluginInterceptor 原始 HTTP/SSE 中间件）
            │       ├── 流式分片 → onStream 插件流处理器 → StreamChunkHandler 内部 StringBuilder 缓冲合并（节流点/边界统一 flush 物化）
            │       ├── 当前步切片 OutputTransformers.transforms() + 自适应帧率节流（<8K 原生无节流 / ≥8K 60fps / ≥24K 30fps，边界/结束立即刷新）→ response.visual Hook（未注册时短路）+ visualTransforms()
            │       └── 单步输出完毕 → onGenerationFinish() + response.finish Hook
            │
            ├─ 3. 检查待执行工具调用（ToolCall）
            │       ├── 无未执行工具且无 Steer 插话 → 结束本轮循环
            │       ├── 需人工或主代理审批（approval.decide Hook / 双轨审批策略）
            │       │       → 标记 Pending，发出 checkpoint = true 增量落库（若为子代理则通知主代理）并挂起等待审批
            │       └── 免审批或已批准 → 进入并发工具执行阶段
            │
            └─ 4. 并发工具执行与逐个落库
                    ├── Step 启动边界发出 GenerationChunk.Messages(checkpoint = true) 增量写入尾部节点
                    ├── 同批工具 async 并发执行（通过 Channel.CONFLATED liveUpdates 安全转发 ctx.progress / ctx.askUser）
                    │       ├── tool.before 插件 Hook
                    │       ├── SecretKeySanitizer 入站代名词展开（排除内部工具；写文件工具仅展开 GLOBAL，EXEC_ONLY 仅替换命令入参并在变动文件洗回/拉取未传参文件时追加提示）
                    │       ├── Tool.execute(args)
                    │       ├── SecretKeySanitizer 出站逐字段解包脱敏（含双层解码/反转归一化、探测整块置空熔断与零泄密格式诊断）
                    │       ├── 超 32KB 输出截断并转存 filesDir/tool_outputs/{toolCallId}.txt（search_web、conversation_read、conversation_read_json、conversation_wait 除外）
                    │       └── tool.after 插件 Hook
                    ├── 单个工具调用一完成就把结果并入消息并立刻落库（onToolCheckpoint，不再等整批）；被取消的调用同样写入明确结果（工具自己给的如终端「已取消 + 屏幕快照」，或通用 {"status":"cancelled"}），工具返回后的后处理在 NonCancellable 里跑完
                    ├── 整批完成后仍会统一写回一次并发出 checkpoint = true 单事务增量更新尾部节点
                    ├── 若工具均声明 endTurn = true 且无 Steer 插话 → 结束本轮循环
                    └── 合入期间收到的 Steer 用户插话 → 继续下一 Step

    ▼
onCompletion（正常完成 / 手动停止 / 异常中断）
    ├── 清理未决的 PluginToolLiveAskRegistry 提问与后台通知
    ├── finalizeInterruptedParts()：仅对末尾未执行完的工具补写 cancelled/interrupted 或剥离流式残片（绝不连坐删除整条已完成前置步骤的消息）
    ├── 兜底转存残留 data: Base64 图片部件（避免落库校验失败）并执行最终 saveConversation()
    └── 按设置触发异步标题生成（titleModel）、建议词生成（suggestionModel）与可选记忆整理
```

---

## 阶段一：InputMessage 变换与高级提示词组装

1. **高级提示词预设与世界书（`PromptInjectionTransformer` & `LorebookScanEngine`）**：
   - 开启高级提示词模式时，系统提示词、长期记忆、工作区/工具提示、世界书（前后置、`@D` 深度、`{{outlet::}}` 锚点）与对话历史作为平权模块按预设轨道排列；
   - 自定义 JSON 模式块保持 `rawJson` 与 `isSynthetic = true` 独立边界，Provider 层仅合并真实对话历史的相邻同角色消息，保护显式 `cache_control` 缓存断点。
2. **常规 InputTransformers**：
   - `TimeReminderTransformer`、`PlaceholderTransformer`（含插件 `registerMacro` / `registerPromptBlock` 展开）、`DocumentAsPromptTransformer`、`OcrTransformer`、`TemplateTransformer`、`WorkspaceReminderTransformer`，以及「仅修改发出」阶段的深度过滤正则。

---

## 阶段二：OutputMessage 变换管道

| 时机 | 方法 | 说明 |
|---|---|---|
| 流式分片到达时（存储态） | `transforms()` | 实时变换内部消息（如请求/输出正则处理） |
| 流式分片到达时（显示态） | `visualTransforms()` | 仅影响 UI 渲染、不改数据库原文（如 `<think>` 提取、「仅修改显示」正则、插件 `response.visual`） |
| 单步生成结束时 | `onGenerationFinish()` | 最终落盘处理（如 `Base64ImageToLocalFileTransformer`、「直接修改正文」单次落库正则、插件 `response.finish`） |

---

## 阶段三：工具系统与双轨审批

### 工具来源（`ChatToolFactory` & `PluginBridge`）
1. **联网搜索工具**（`SearchTools`：`search_web`、`scrape_web`）
2. **本地工具**（`LocalTools`：JS 计算、时间、剪贴板、TTS、`ask_user`、`ask_key` 密钥询问、屏幕时间等）
3. **对话与子代理工具**（`ConversationTools`：历史对话检索，以及子代理 0~4 级派发/查看/追问/打断/审批/销毁工具 `conversation_*`）
4. **工作区工具**（`WorkspaceTools`：`read_file`、`write_file`、`edit_file`、`shell`、持久化交互式多终端 `terminal`，支持「启用」与「审批」分离配置；终端等待可被取消，取消后返回 `status: "wait_cancelled"` + 取消那一刻的屏幕快照，终端本身继续运行）
5. **Agent Skills 工具**（`SkillsTools`，含内置、本地与插件声明的 Skills）
6. **MCP 工具**（`mcp__{serverName}__{toolName}`）
7. **插件注册工具**（`PluginBridge.createTools`，支持动态 `parameters(ctx)` / `systemPrompt(ctx)`、`display` 媒体/气泡渲染、`endTurn` 与中途挂起提问 `ctx.askUser`）
8. **长期记忆工具**（`MemoryTools`）

### 双轨审批与增量持久化
- 主对话工具支持免审批或人类用户 UI 审批；子代理工具支持逐工具配置 **`[用户]`** 与 **`[主代理]`** 双轨审批（主代理可通过 `conversation_approve` 审批子代理挂起工具）。
- **增量落库（`ConversationRepository.checkpointConversation`）**：每次工具启动、**每个工具调用完成**与整批完成时都在单事务内仅 `REPLACE` 尾部脏 `MessageNode` 并更新会话 `update_at`（逐个落库：一个卡住不再拖死同批其它已跑完的调用）；配合 `MessageNodeDAO` 针对超 2MB 节点的 256K `substr` 分片流式读取，确保超长多步工具链既不触发 `SQLiteBlobTooBigException`，也不会因进程被杀丢失已跑完的步骤。收尾的整段保存（`upsertConversation`）现在同样是增量写：调用方按节点引用给出脏区起点（`ConversationSession.persistedNodes` + `commonUnchangedNodePrefix`），事务内按主键 / 位置 / 分支下标校验准备跳过的前缀，对不上就退回整段重写；节点分批序列化写入，FTS 只重算脏节点。

### 工具尾部空输入「继续」模式（直接续跑当前上下文）

当生成链在工具执行完成后、下一次模型请求完成前中断（或手动停在该位置），可见历史末尾仍是带有真实工具输出的助手消息。此时如果通过普通输入框发送「继续」，会走 `sendQueuedMessage()` 并额外追加一条 `USER` 消息，改变原回合结构；继续模式提供不改动已有上下文的直接入口。

- **点亮条件（发送键 UI 与尾部判据）**：
  - 当前未生成：`loading == false`（因此 `loading && 空输入` 永远优先显示中断按钮）；
  - 输入为空：`ChatInputState.isEmpty()`（`text.isBlank() && messageContent.isEmpty()`，即只有空格也算空）；
  - 非编辑模式：`!state.isEditing()`；
  - 会话尾部满足 `canContinueGenerationFromToolTail(conversation)`（`service/ContinueGeneration.kt`）：最后一个 `MessageNode` 当前选中项为 `ASSISTANT`，其 `parts.lastOrNull()` 是 `UIMessagePart.Tool` 且 `isExecuted == true`（`output.isNotEmpty()`），且该消息内没有任何 `Tool.isPending`。
- **为什么必须看 `parts.lastOrNull()`**：连续模型与工具步骤会合并到同一条助手 `UIMessage.parts`。模型在工具后输出最终答复时只是追加一个 `Text` part，旧 `Tool` 仍然存在；因此检查 `getTools().isNotEmpty()` 会在最终答复后误亮，检查最后一个 part 才能区分「停在工具尾」与「已接出后续正文/思考」。

```text
发送键（满足上述空输入工具尾条件，播放图标替代原禁用态箭头）
    │  onPrimaryButtonClick() → onContinueClick()（仅实体按钮走此分支）
    ▼
ChatVM.continueGeneration()
    └── ChatService.continueGeneration(conversationId)
            ├── 会话锁内检查 session.getJob()?.isActive != true，防止双击并发启动两轮循环
            ├── launchGenerationJob（后台 Job，接入前台保活与 session.setJob）
            ├── 等 stopCleanupJobs[conversationId] 完成，确保旧停止收尾不会覆写新输出
            ├── ensureInitialized(session) 后按最新 state 再调 canContinueGenerationFromToolTail 复核
            └── handleMessageComplete(conversationId)   ← 直接以现有 currentMessages 进入原生成循环
                    ├── checkInvalidMessages：沿用现有清理/恢复规则（不改 sanitizeConversationInvalidMessages）
                    ├── beforeRequest：现有压缩请求闸门与自动压缩检查照常执行
                    ├── GenerationLoop.generateText(messages = 当前消息列表)
                    │       ├── 末尾为 ASSISTANT；若同条消息还留有 canResumeExecution（如 Approved）工具，先走原 pendingTools 分支执行
                    │       ├── 待执行本地工具清空后进入 generateInternal()，直接向 Provider 发起下一次模型请求
                    │       ├── Provider 序列化把 parts 中已执行 Tool 正常展开为 tool_use/tool_result（或 functionCall/functionResponse）
                    │       └── StreamChunkHandler 把新 Reasoning / Text / Tool 接回同一条末尾助手消息的 parts
                    └── 若返回新 Tool：照旧走工具审批、并发执行、逐个 onToolCheckpoint 落库与下一 Step
```

- **明确不做的步骤**：不经过 `sendQueuedMessage()`，不调用 `preprocessUserInputParts()` 处理假输入，不追加 `UIMessage(USER)`，不调用 `finishInterruptedPendingTools()`，不修改或截断已有 `parts`，不新建 `MessageNode` 分支。`finishGeneration()` / `finalizeInterruptedParts()` 的异常收尾规则完全不变。
- **其他发送键状态与长按**：
  - 输入非空（文字或附件，包括手动输入「继续」二字）始终调用原 `onSendClick`，由 `ChatPage` 原有逻辑决定普通发送、生成中插话/排队或保存编辑；
  - 其他不满足条件的空输入场景保持灰色不可点（`enabled = showStop || !empty || activeContinue` 为 false）；
  - 继续态下长按被 `onPrimaryButtonLongClick()` 忽略，避免触发原来的「无回答发送」处理空输入；
  - 启动继续后会像正常发送一样将列表滚动到底部附近，生成中发送键立即切回中断态。

### 子代理结果回传

子代理的结果有三条路回到主代理，都在 `ChatService` 里：

| 途径 | 何时发生 | 内容 |
|---|---|---|
| `conversation_send` 同步返回 | `wait=true` 且子代理在 `timeout_sec` 内跑完 | 状态 + 本轮概要（`reply` / `tool_calls` / `files_changed`） |
| 后台完成通知 | 同步等待超时、`wait=false`、给运行中的子代理插话之后，子代理跑完或需要处理时 | 作为一条 USER 消息发给主代理并唤醒它（`formatSubAgentNotification`），内容同上，另含待主代理审批的工具列表 |
| `conversation_wait` | 主代理主动调用 | 每个子代理当前的状态与最后一步（`lastSubConversationStep`） |

- **本轮概要（`buildSubConversationTurnDigest`）**：「本轮」指子代理收到最近一条用户消息之后。包含本轮最后 3 段正文（被工具调用或思考隔开的正文各算一段）、工具调用总数、经 `workspace_write_file` / `workspace_edit_file` 成功写入或编辑的文件（按路径去重，输出时最多列 30 个）。不逐个列出工具调用，过程由主代理用 `conversation_read` 按步查看；命令行里改的文件没有记录。工具调用总数与文件清单属于「查看状态」权限。
- **通知的发送时机（`scheduleParentSubAgentNotification`）**：主代理空闲、且同一主对话下没有其他后台子代理还在运行时，把已完成的子代理合并成一条通知；有子代理需要主代理处理（等主代理审批 / 失败 / 被用户中断）时不等其他的。已被 `conversation_read` / `conversation_wait` 读到的结果视为已送达，不再通知。
- **通知的固定写法**：界面（`ChatMessageSubAgentNotification`）靠开头的 `[System Notification: Background Sub-Agent …]`、每个子代理的 `### Sub-Agent` 加反引号编号、以及 `- Status: 状态` 行来识别与着色，改通知文本时这三处要保持不变。
- **`conversation_wait` 的返回条件（`subConversationWaitReturnReason`）**：等的子代理全部停下、其中一个需要主代理处理、到时间、任意一个新完成的工具调用数达到 `steps`；`return_on_first=true` 时，开始等待时还在运行的任意一个停下也返回（`any_settled`）。

---

## 关键文件路径

```text
app/src/main/java/me/rerere/rikkahub/
├── service/
│   ├── ChatService.kt                    # 会话编排、Steer 插话、原上下文直接续跑、子代理联动与保存入口
│   ├── ContinueGeneration.kt             # 空输入工具尾继续模式的纯尾部判据（canContinueGenerationFromToolTail）
│   └── ConversationSession.kt            # 会话状态容器与中断收尾
├── data/
│   ├── ai/
│   │   ├── GenerationLoop.kt             # 多步生成主循环与并发工具执行
│   │   ├── transformers/
│   │   │   ├── Transformer.kt
│   │   │   ├── PromptInjectionTransformer.kt
│   │   │   ├── LorebookScanEngine.kt
│   │   │   └── ...
│   │   └── tools/
│   │       ├── ChatToolFactory.kt
│   │       ├── ConversationTools.kt
│   │       ├── WorkspaceTools.kt
│   │       ├── SearchTools.kt
│   │       ├── SkillsTools.kt
│   │       ├── MemoryTools.kt
│   │       └── local/
│   ├── secret/
│   │   ├── SecretKeySanitizer.kt         # 密钥代名词出入站阀门与多形态解码归一化熔断脱敏
│   │   └── WorkspaceSecretFileGuard.kt   # 仅执行时替换模式的变动文件洗回与拉取文件提示守卫
│   ├── plugin/
│   │   └── PluginBridge.kt               # 插件工具、Hook 与流处理器桥接
│   └── repository/
│       └── ConversationRepository.kt     # 单步 checkpoint 落库、冷启动恢复与超 2MB 分片读取
```
