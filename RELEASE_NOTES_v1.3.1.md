# Rikkanon v1.3.1

> **📢 升级建议**：本次 `v1.3.1` 集中修复了 `v1.3.0` 中的多个重大 Bug（包括单块长文本渲染卡顿与 OOM、多助手切换或久看子代理后后台唤醒导致主代理消失错位、子代理并发槽位泄漏与并发落库冲突、消息/工具编辑器点击下方内容跳回顶部、极速模型流式跳拍，以及 Release 包状态恢复崩溃等）。**虽然作者依然未做全场景充分测试，但相比 `v1.3.0` 稳定性提升明显，建议更新**（升级前仍建议先备份聊天记录与配置）。  
> 应用包名 `me.rerere.rikkahub.rikkanon`（与原版 RikkaHub 独立共存）；完整架构与历史更新记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

---

## 本次更新内容与改动模块

### 1. 超长文本渲染性能优化与自适应流式刷新（防卡顿、防 OOM、消除打字机跳拍）
- **改动位置**：`app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`、`ThinkTagTransformer.kt`、`ChatMessage.kt`、`ChatMessageReasoning.kt`、`ChainOfThought.kt`、`HighlightCodeBlock.kt`、`ui/src/main/java/me/rerere/ui/markdown/`
- **更新内容**：
  - 移除正文气泡、代码块与思考链卡片内外嵌套的 `animateContentSize` 弹簧动画，消除密集换行导致的 120Hz 全量段落重排风暴；
  - 流式 UI 刷新改为按当前单条消息长度自适应调节：`< 8K` 字保持屏幕原生 60/120Hz 零人为节流（消除极速模型蹦字跳拍感），`>= 8K` / `>= 24K` 字逐步降至 60fps / 30fps，结束边界立即刷新；`ThinkTagTransformer` 改为无回溯索引扫描；
  - 思考框预览态仅渲染末尾窗口、倒序无分配提取加粗小标题并将计时读取下沉至叶子节点；
  - 将 `MarkdownDocument` 提升至 `SelectionContainer` 切换分支之外，新增按字符权重受控的 LRU 缓存与超长首帧异步解析，根治流式结束瞬间双树撞车触发的 OOM；
  - 超 20K Markdown 按安全顶层空行分片解析降低 Jsoup DOM 内存峰值，连续纯文本块/列表项合并为分组 `AnnotatedString`（大幅削减 `LayoutNode`），并对超长正文、代码块（行号合并为单 `Text`）、表格与 Diff 补充分段展开保护。

### 2. 子代理并发池、精准读取/JSON 兜底、多助手隔离与侧边栏修复
- **改动位置**：`service/SubAgentConcurrencyPool.kt`、`service/ChatService.kt`、`service/ConversationSession.kt`、`data/ai/tools/ConversationTools.kt`、`data/ai/tools/SubConversationJsonView.kt`、`ui/pages/chat/ConversationList.kt`、`ui/components/message/tools/BuiltinToolUIs.kt`
- **更新内容**：
  - **并发限流与落库自愈**：重构 `SubAgentConcurrencyPool`，根治排队取消导致的并发槽位永久泄漏与 `"排队等待"` 状态残留，调高并发上限后立即按 FIFO 唤醒等待队列；新增会话级 `saveMutex`、单事务原子 `upsertConversation`、`mergeSubAgentRegistrationConfig` 与数据库按 `parentConversationId` 反查补录，消除并发落库冲突与幽灵子代理；
  - **子代理精准读取（`conversation_read`）**：读取子代理时未传 `offset` 改为默认拉取末尾最近 5 条（时间正序并附 `omitted_earlier_messages`/`has_more_after` 提示），显式传 `offset` 仍正向分页；新增 `roles`、`include`（`text`/`reasoning`/`tool_summary`/`tool_input`/`tool_output`/`attachments`/`usage` 按需开关）、`tool_call_ids`（点查单步工具完整入参/输出）与 `max_chars`；
  - **底层对话区虚拟 JSON 文件兜底（`conversation_read_json`）**：新增只读对话区底层存储的兜底工具（不含预设/世界书/工具定义，剥离不透明思考签名与 Base64 二进制、展开合法 JSON 入参），支持按行范围（含负行号从尾倒数）、`json_path` 子树切片与 `query` 关键字检索；
  - **多助手切换与后台唤醒归属隔离**：修复切换至其他助手或长时间查看子代理超过 5 秒导致主代理会话空闲回收后，后台子代理完成自动唤醒误拿带 UI 当前助手 ID 的占位空壳覆写数据库（造成原主代理消失、历史清空并异常迁移至其他助手）的严重缺陷；全后台唤醒/发送/重生成/审批/父子注册入口强制先加载数据库真身，并在 `saveConversation` 增加占位壳拦截防线；
  - **侧边栏展示修复**：子代理仅在主代理助手的可见主对话树下折叠挂载，进入子代理自身助手列表时直接展示可点击条目（含 `🤖` 标识与运行状态点），并补充父会话与树状子项静默按需加载。

### 3. 密钥代名词双模式与多形态脱敏熔断加固
- **改动位置**：`data/secret/SecretKeySanitizer.kt`、`data/secret/WorkspaceSecretFileGuard.kt`、`ui/components/ai/SecretKeyManagerUI.kt`、`data/ai/tools/WorkspaceTools.kt`
- **更新内容**：
  - 单条密钥支持切换 **「仅执行时替换」**（默认，写/改文件保持代名词不落真值，仅替换命令入参本身并将刚变动文件中的真值洗回代名词，拉取文件含未传参代名词时在原输出后追加提示）与 **「全局替换」**；排除内部子代理、记忆、提问与剪贴板工具入参展开；
  - 出站逐字段解包 JSON 脱敏（覆盖 `stdout`/`stderr`/插件进度/编辑 Diff），静默还原常规回显，新增四相位容错 `base64`、双相位 `hex`、`gzip`/zlib 解压、转义与 `rev` 反转的双层递归解码归一化扫描，结合 `od`/`xxd`/`hexdump`/拆字符与滑窗检测，命中探测时直接整块置空熔断并附零泄密格式诊断。

### 4. 消息/工具编辑器防获焦回顶与 Release 包状态恢复修复
- **改动位置**：`ui/components/message/ChatMessage.kt`、`ui/components/message/ChatMessageTools.kt`、`ui/pages/chat/ChatList.kt`、`app/proguard-rules.pro`
- **更新内容**：
  - 重构消息部件/JSON 编辑器（`MessagePartsEditorSheet`）与单工具编辑器（`ToolCallEditorContent`）：多行输入框升级为新版 `TextFieldState` + 独立 `scrollState` + 稳定 `key(draft.id)`（不走 `rememberTextFieldState` 防大消息切后台 `TransactionTooLargeException`），拆分为固定顶底栏 + 独立滚动内容区 + `imePadding()` 并关闭编辑态弹窗拖拽冲突，修复滚动到下方内容点击编辑时因初始光标归零被拉回顶部的问题；
  - 在 `proguard-rules.pro` 强保留 `kotlin.uuid.UuidSerialized` 及 `Serializable`/`Externalizable` 反射序列化契约成员并将 `ChatList` 列表 `key` 改为字符串，修复 Release（R8）包 Activity 重建恢复状态时的 `BadParcelableException` 偶发崩溃。

---

## 安装包与校验

- **ARM64 正式包**：`Rikkanon_v1.3.1_Release_arm64-v8a.apk`（`versionCode = 194`，约 `20M`）
- **SHA-256**：`2a9ea0a34115e9358a21cc910ff3c6fafa361c1420282aafdad538a4dda2784c`

---

## 修订包（子代理插话 / 停止 / 读取修复、并发上限超限拒绝、`conversation_wait` 与后台通知精简）

> 版本号未变（`1.3.1`，`versionCode = 194`），可直接覆盖安装。改动已通过编译与相关单元测试，**尚未做真机全场景验证**。

### 1. 插话不再陪等
- **改动位置**：`service/ChatService.kt`、`data/ai/tools/ConversationTools.kt`
- **更新内容**：
  - 给正在运行的子代理发消息时，消息在其下一个步骤边界并入；此前 `conversation_send` 会挂到子代理整轮跑完，且不受 `timeout_sec` 约束。现在消息排上队就立即返回（`delivery: "queued"`），不管 `wait` 传什么，子代理跑完后照常自动通知主代理；
  - 子代理停在待审批时发来的消息无法送达，此前会永久空转，现在直接返回 `delivery: "blocked_by_approval"` 与待审批工具列表；
  - `conversation_send` 内的等待已全部纳入 `timeout_sec`（含打断后等待新一轮开始），不再有不受超时约束的等待。

### 2. 停止与打断立即返回
- **改动位置**：`service/ChatService.kt`、`data/ai/tools/ConversationTools.kt`
- **更新内容**：
  - `conversation_stop` 与 `conversation_send(interrupt=true)` 改用 `stopGenerationNow`，发出取消信号后立即返回；「等任务退出 + 补写被打断工具状态」留在后台完成，子代理下一轮开始前会先等该收尾结束；
  - 被打断的那一轮不再取走排队消息，避免打断后新发的消息被正在退出的旧一轮吞掉；
  - `conversation_delete`、界面停止按钮、插件与 Web 接口仍使用会等待任务退出的 `stopGeneration`。

### 3. 子代理运行状态判断修正
- **改动位置**：`service/ChatService.kt`（`getConversationRuntimeStatus` / `isSubConversationBusy`）
- **更新内容**：
  - 排队消息只有真的能被发出时才算 `running`；队列已暂停或停在待审批时如实返回对应状态，不再因误判而压住其他子代理的完成通知；
  - 子代理停止生成约 5 秒被移出内存后，改用数据库读出的会话判断状态，不再一律报 `idle`；修复读取一个等用户审批的子代理后其完成通知丢失的问题。

### 4. `conversation_read` 改为按「步」读取
- **改动位置**：`service/ChatService.kt`（`buildSubConversationSteps` / `sliceSubConversationSteps` / `readSubConversationSteps`）、`data/ai/tools/ConversationTools.kt`
- **更新内容**：
  - 子代理一整轮（含全部工具调用）是同一条助手消息，此前的「默认最近 5 条消息」实际等于返回全部步骤，`offset` 翻页对它无效。现在把对话摊成一条时间线：一条用户消息、一段助手正文、一次工具调用各算一步；
  - 步骤编号从对话开头数起固定不变，不受 `roles` 筛选与 `include` 影响；思考不单独占号，挂在其后一步上；
  - 默认返回最后 5 步，工具步骤直接带完整入参与返回；返回中附 `total_steps` / `first_step` / `last_step` 与可直接照抄的 `prev_offset` / `next_offset`，`offset` 传负数表示从末尾数；
  - `roles` 与 `tool_call_ids` 保留（后者返回指定工具调用所在的步骤，不受 `limit` 限制），`include` 改为只控制默认不带的 `reasoning` / `attachments` / `usage`；
  - 读取历史对话（非子代理）仍按消息读取；插件接口 `rikka.subAgents.read` / `rikka.subAgents.wait` 行为不变。

### 5. 读取不再截断、不再等待
- **改动位置**：`service/ChatService.kt`、`data/ai/tools/ConversationTools.kt`、`data/ai/tools/SubConversationJsonView.kt`、`data/ai/GenerationLoop.kt`
- **更新内容**：
  - `conversation_read` 移除 `max_chars` 与 `wait_sec`，`conversation_read_json` 移除 `wait_sec`，两个读取工具都立即返回当前状态；`conversation_send` 返回的提示不再引导带等待参数读取；
  - `conversation_read_json` 移除单行 3000 字符与单次 24000 字符上限；`json_path` 指到字符串时按真实换行展开为文本行（`value_type: "text"`），超过 500 字符的行折成多个带行号的行（续行标 `N+`），关键字搜索在原始行上匹配；
  - 两个读取工具加入工具输出 32KB 截断的免截断名单；返回量完全由 `limit` / `line_count` 决定，不再有兜底上限；
  - 总览（不传 `conversation_id`）不再附带每个子代理助手的可用工具列表。

### 6. 并发上限改为超限拒绝
- **改动位置**：`service/SubAgentConcurrencyPool.kt`（`tryAdmit` / `releaseReservation`）、`service/ChatService.kt`（`SubAgentConcurrencyLimitException`）、`data/ai/tools/ConversationTools.kt`、`ui/pages/assistant/detail/AssistantSubAgentPage.kt`
- **更新内容**：
  - 主代理用 `conversation_send` 派发新子代理或追问空闲子代理时，若名下占着名额的子代理（运行中 / 排队中 / 已预占）已达上限，直接返回 `status: "rejected"`、`error: "concurrency_limit_reached"` 与正在运行的子代理编号，消息不发送也不排队；此前是无限期排队，且排队时间不计入超时；
  - 给运行中的子代理插话、打断改派不占新名额；同一步并发派发时原子预占名额，超出的被拒绝并收回预留的 `sub_N`；
  - 限流池的排队只为不经过 `conversation_send` 的入口兜底：用户在界面上直接给子代理发消息、待审批的子代理被批准后恢复执行；插件接口 `rikka.subAgents.send` 行为不变（仍排队）；
  - 设置页并发上限的说明同步更新。

### 7. 新增补充工具 `conversation_wait`
- **改动位置**：`service/ChatService.kt`（`waitForSubConversationProgress` / `subConversationWaitReturnReason` / `lastSubConversationStep`）、`data/ai/tools/ConversationTools.kt`、`data/ai/GenerationLoop.kt`、`ui/components/message/tools/BuiltinToolUIs.kt`
- **更新内容**：
  - 等待一个或一批子代理（`conversation_ids`，不传为当前全部运行中的；等一个与等一批是同一套规则）；`timeout_sec` 必填，`0` 表示只看当前状态、不等待，不设上限；可选 `steps`；
  - 满足以下任一条件即返回：等待的子代理全部不在运行；其中一个需要主代理处理（等主代理审批 / 失败 / 被用户中断）；到时间；任意一个子代理从开始等待起新完成的工具调用数达到 `steps`（并行工具调用逐个计数）；
  - 返回 `reason` 以及每个子代理那一刻的状态与最后一步：运行中的通常是正在执行的工具调用，已结束的是最终正文；步骤编号与 `conversation_read` 一致，内容不截断；
  - 未开启「查看状态」或查看需用户审批时最后一步只给正文；已停下的子代理视为结果已送达，不再重复发送完成通知；
  - 平时仍以自动通知为主，该工具用于中途查看进度或必须拿到结果才能继续的场景；新增对应的工具卡片。

### 8. 后台完成通知与 `conversation_send` 同步返回精简
- **改动位置**：`service/ChatService.kt`（`buildSubConversationTurnDigest` / `formatSubAgentNotification`）、`data/ai/tools/ConversationTools.kt`、`ui/components/message/tools/BuiltinToolUIs.kt`
- **更新内容**：
  - 此前通知里的 `Tool Steps` 会把子代理这一轮的每次工具调用名逐个列出，`conversation_send` 同步返回的 `tool_steps` 逐条带入参预览；现在都只报总数（通知的 `- Status: completed · 48 tool calls`、返回的 `tool_calls`），过程用 `conversation_read` 按步查看；
  - 正文由「整轮全部正文段落拼接」改为只带本轮最后 3 段（被工具调用或思考隔开的正文各算一段）；有省略时通知标注 `last 3 of N text segments`，返回附 `reply_note`；
  - 新增本轮经 `workspace_write_file` / `workspace_edit_file` 成功写入或编辑过的文件清单：按路径去重，通知列在正文之后，返回为 `files_changed`，最多列 30 个，其余给出数量。命令行里改的文件没有记录，不在清单中；不区分新增与覆盖；
  - 「本轮」指子代理收到最近一条消息之后。工具调用总数与文件清单属于「查看状态」权限，未开启时不带；
  - 通知开头的固定标题、`### Sub-Agent` 标题、`- Status:` 行与待审批工具列表保持不变；`conversation_send` 返回后台运行 / 排队状态时不再带上一轮的工具调用；工具卡片的「N 步工具调用」改读 `tool_calls`；
  - 插件接口 `rikka.subAgents.send` 的 `reply` 不变。

### 9. `conversation_wait` 新增 `return_on_first`
- **改动位置**：`service/ChatService.kt`（`subConversationWaitReturnReason` / `waitForSubConversationProgress`）、`data/ai/tools/ConversationTools.kt`、`ui/components/message/tools/BuiltinToolUIs.kt`
- **更新内容**：
  - 默认仍是等的子代理全部停下才返回；设为 `true` 时，开始等待时还在运行的子代理里有任意一个停下就返回，`reason` 为 `any_settled`，其余的可再次调用继续等；
  - 开始等待时就已经停下的子代理不触发该条件；
  - 后台完成通知仍是等同一主对话的其他后台子代理都停下后合并发送。

### 修订包安装包与校验

- **ARM64 正式包**：`Rikkanon_v1.3.1_Release_arm64-v8a_subagent-fix.apk`（`versionCode = 194`，约 `20M`）
- **SHA-256**：`84a15e894ee300295c718250f9d9e1a1be9090cb79411afbb3f050c861275ac8`
