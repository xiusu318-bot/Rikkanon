# 子代理通知与留言工具改动说明（独立文档）

> 本文只做记录，**没有修改任何现有文档或代码**。
> 记录的是本次会话里对子代理结果回传做的两批改动：批次一（后台通知与 `conversation_send` 返回精简）、批次二（子代理留言工具 `conversation_report` 与无正文兜底）。
> 文中行号以当前工作区为准，代码变动后可能漂移；找代码建议按函数名 / 常量名搜索。

---

## 一、总览

| 批次 | 解决的问题 | 状态 |
|---|---|---|
| 批次一 | 后台通知前面堆了一大串工具名，正文是整轮全部正文拼接 | 已改完，编译通过，单元测试通过 |
| 批次二 | 子代理想告诉主代理的事容易被“只取最后几段正文”漏掉；子代理全程不说话时主代理什么都拿不到 | 已改完，编译通过，单元测试未跑 |

两批改动的代码都已打进 `Rikkanon_v1.3.1_Release_arm64-v8a_subagent-fix.apk`。

---

## 二、批次一：通知与返回精简

### 2.1 后台通知的正文与工具信息

- **`ChatService.kt`**
  - `SUB_AGENT_DIGEST_TEXT_SEGMENTS = 3`、`SUB_AGENT_DIGEST_MAX_FILES = 30`（约 913–914 行）：正文段数与文件清单条数的上限。
  - `SubConversationTurnDigest` / `buildSubConversationTurnDigest()`（约 959–1036 行）：“本轮”概要的唯一来源，产出最后 3 段正文、正文总段数、工具调用总数、改过的文件。
  - `writtenFilePathOf()`（约 1039 行）：从文件工具返回的 JSON 里取 `path`，报错 / 拒绝 / 取消的调用不算。
  - `CompletedSubAgentReport`（约 1047 行）：从 `ChatService` 内部的私有类提升为文件级 `internal` 类，供通知格式化使用。
  - `formatSubAgentNotification()`（约 1082 行）：通知文本的唯一生成处。格式变化：
    - `- Status: completed · 48 tool calls`：工具调用只报总数，不再逐个列名字；
    - `- Output / Message (last 3 of 8 text segments from this turn):`：有省略时标注；
    - `- Files written/edited via file tools (N):`：放在正文之后，按路径去重，最多 30 条，其余给数量。
  - `drainCompletedSubAgentNotificationText()`：改为调用 `formatSubAgentNotification()`。
  - 删除 `extractRecentToolSteps()`：它是通知里长串工具名的来源，已无调用方。

### 2.2 `conversation_send` 的同步返回

- **`ChatService.kt`** `SubConversationSendResult`（约 366–390 行）新增字段：
  - `recentReply`（最后几段正文，给主代理用）、`totalTextSegments`、`includedTextSegments`、`toolCallCount`、`changedFiles`；
  - 原 `reply` 保留为整轮正文，插件接口 `rikka.subAgents.send` 行为不变。
  - 后台运行 / 排队返回（`backgroundResult()`）不再带上一轮的工具调用。
- **`ConversationTools.kt`** `conversation_send` 的返回 JSON：
  - `reply` 改取 `recentReply`，为空串时不再出现（修掉原来返回一串空行的问题）；
  - 省略时附 `reply_note`；
  - `tool_steps` 数组移除，改为 `tool_calls`（整数）与 `files_changed` / `files_changed_more`。

### 2.3 `conversation_wait` 的 `return_on_first`

- **`ChatService.kt`**：
  - `subConversationWaitReturnReason()` 新增 `returnOnAny` / `wasRunningAtStart` 两个参数和 `"any_settled"` 返回原因；
  - `waitForSubConversationProgress()` 新增 `returnOnAny` 参数，并在开始等待时记录各子代理是否在运行。
  - `isRunning` 判定：开始等待时就已经停下的子代理不触发该条件，避免反复调用时每次都立即返回。
- **`ConversationTools.kt`**：`conversation_wait` 新增可选参数 `return_on_first`（默认 `false`，保持原来的“全部停下才返回”）。
- **`BuiltinToolUIs.kt`**：等待卡片新增 `any_settled` → “有子代理停下”。

### 2.4 UI

- **`BuiltinToolUIs.kt`**：`conversation_send` 卡片上的“N 步工具调用”改读 `tool_calls`，旧消息仍按 `tool_steps` 数组长度显示。

---

## 三、批次二：子代理留言工具与无正文兜底

### 3.1 新工具 `conversation_report`

- **常量**：`ChatService.kt` `SUB_AGENT_REPORT_TOOL_NAME = "conversation_report"`（约 924 行）。
  - 名字以 `conversation_` 开头是有意的：`SecretKeySanitizer.shouldExpandToolInput()` 对该前缀直接返回 `false`，留言内容里的密钥代名词不会被展开成真值写进对话历史。
- **工具实现**：`ConversationTools.kt` `createSubAgentReportTool()`（约 1323 行）。
  - 只有一个参数 `message`；空内容由 `require` 报错，不静默忽略。
  - 返回 `{"recorded":true}`。
  - 描述里说明了“你在替另一个代理干活”“主代理一般只看到你最后写的一段”“调用后不会得到回复，请继续干活”。
- **挂载**：`ChatToolFactory.kt`（约 89–91 行）在 `isSubConversation` 为真且 `assistant.subAgentEnableReportTool` 为真时挂载。
- **免审批**：`ChatToolFactory.kt`（约 154 行）在子代理审批映射时对该工具直接跳过 `requiresSubApproval`，任何审批配置下都不会拦。
- **开关字段**：`Assistant.kt`（约 52 行）`subAgentEnableReportTool: Boolean = true`，默认开启。
- **开关界面**：`AssistantSubAgentPage.kt`（约 872–905 行）在“子代理工具管理”里新增“与主代理协作”卡片，`switchItem` 控制上面的字段。
- **工具卡片**：`BuiltinToolUIs.kt`（约 643 行）`ConversationReportToolUI`，标题“给主代理留言”，摘要显示留言原文；已在 `ToolUI.kt` 注册。

### 3.2 留言如何回到主代理

- **数据结构**：`ChatService.kt` `SubConversationNote(step, text)`（约 927 行）。
- **提取**：`subConversationNotesOf()`（约 933 行）从步骤里挑出成功记下的留言（只认输出里 `recorded == true` 的，被拒绝 / 报错 / 未执行的不算）；`currentTurnSubConversationNotes()`（约 950 行）只取最近一条用户消息之后的。
- **并入本轮概要**：`SubConversationTurnDigest` 新增 `notes`；留言不计入 `toolCallCount`，也不会被当成 `lastToolCall`。
- **四个出口**：
  1. 后台通知：`formatSubAgentNotification()` 在正文之后加 `- Notes the sub-agent left for you via `conversation_report` (N):`，每条前面标 `[step N]`；
  2. `conversation_send`：`ConversationTools.kt`（约 852 行）输出 `notes` 数组；
  3. `conversation_wait`：`SubConversationOutcome.notes`（`ChatService.kt` 约 1199 行）+ `ConversationTools.kt`（约 1027 行）输出；
  4. `conversation_read`：`SubConversationStepReadResult.notes`（`ChatService.kt` 约 702 行），只在默认读取（未指定 `offset` / `tool_call_ids`）时附带，`buildSubConversationReadPayload()`（`ConversationTools.kt` 约 1305 行）输出。
- **权限**：留言属于子代理主动写给主代理的话，未开启“查看状态”权限时也照常带。

### 3.3 本轮没有正文时的兜底

- **数据来源**：`SubConversationTurnDigest.lastToolCall`（`ChatService.kt` 约 974 行），本轮最后一次工具调用（排除留言工具），带完整入参与返回。
- **通知**：`formatSubAgentNotification()` 在 `includedTextSegments == 0` 且不是 `waiting_approval` 且 `allowToolDetails` 为真时，输出：
  - `- Last tool call (the sub-agent wrote no text this turn; step 12): `workspace_shell``
  - `Input:` 与 `Output:` 各用代码围栏包住原文；围栏长度按内容里最长的反引号串自动加长，避免提前闭合；没有返回时写 `(none, the call did not finish)`。
- **同步返回**：`ConversationTools.kt`（约 848 行）输出 `last_tool_call`（对象，字段同 `conversation_read` 的步骤）。
- **权限**：需要免审批的“查看状态”权限（`subAgentAllowInspect && !subAgentApproveInspect`）。
  - 为此 `registerBackgroundSubAgentWatch()` 新增 `allowToolDetails` 参数，5 处调用点同步传入；`CompletedSubAgentReport.allowToolDetails` 默认等于 `allowInspect`。

---

## 四、对外可见的行为差异（给主代理看到的）

| 位置 | 之前 | 现在 |
|---|---|---|
| 后台通知的工具信息 | 逐个列工具名 | `- Status: completed · 48 tool calls` |
| 后台通知的正文 | 整轮全部正文拼接 | 本轮最后 3 段，标注 `last 3 of N` |
| 后台通知的文件清单 | 没有 | 正文之后，最多 30 条 |
| 后台通知的留言 | 没有 | 正文之后，`[step N]` 标记，完整不截断 |
| 后台通知无正文时 | 一句占位文字 | 占位文字 + 最后一次工具调用的完整入参与返回 |
| `conversation_send` 返回 | `tool_steps` 数组（每条带 120 字入参） | `tool_calls` 数字 + `files_changed` + `notes` + 可选 `last_tool_call` |
| `conversation_wait` | 等到全部停下 | 默认不变，可传 `return_on_first=true` |
| 子代理可用工具 | 无 | 多一个 `conversation_report`，可在助手设置里关 |

---

## 五、没做 / 已知边界

- **“本轮”都指子代理收到最近一条用户消息之后**。中途插话后，之前的工具调用与留言不计入。
- **文件清单只含经 `workspace_write_file` / `workspace_edit_file` 成功写入或编辑的文件**。命令行（`workspace_shell` / `workspace_terminal`）里改的没有记录；也不区分新增与覆盖。
- **没有正文时兜底的是工具调用，不是留言**。留言始终完整带在正文之后。
- **留言不会唤醒主代理**，也不会让 `conversation_wait` 提前返回（这是明确的要求）。
- **所有内容都不截断**：留言、最后一次工具调用的入参与返回、`conversation_wait` 的最后一步，全部原样。
- **后台通知仍是攒齐再发**：同一主对话的其他后台子代理都停下后才合并成一条；有子代理需要主代理处理时不等。
- **通知里三处写法不能改**：开头的 `[System Notification: …]`、`### Sub-Agent `编号``、`- Status: 状态` 行——界面 `ChatMessageSubAgentNotification` 靠它们识别与着色。
- **插件接口未动**：`rikka.subAgents.send` 的 `reply` 仍是整轮正文；`rikka.subAgents.read` / `wait` 行为不变。
- **历史消息不变**：已存进数据库的旧通知、旧工具调用结果仍按旧格式显示。

---

## 六、验证与产物

- **编译**：`:app:assembleRelease` 成功（`BUILD SUCCESSFUL`）。
- **单元测试**：批次一的测试跑过并全部通过（`SubConversationReadAndStreamTest` 16 个、`ChatServiceTest` 17 个、`MessageQueueTest` 13 个、`SubAgentConcurrencyPoolTest` 6 个）。批次二新增的 5 个用例**没有跑成功**（执行时进程被系统杀掉，退出码 137），只是编译通过。
  - 批次二测试里推算的步骤编号（第 7、11 步，最后一次工具调用第 3 步）未经验证，可能需要按实际结果修正。
- **安装包**：`Rikkanon_v1.3.1_Release_arm64-v8a_subagent-fix.apk`（`versionCode = 194`，20,812,421 字节）
  - SHA-256：`65a0ad58a24dc1635f211c2d9af0a50f97dc8e7b9ce781258da059d06bfeb74f`
  - 签名证书与之前一致（`5f0c7a18…`），可覆盖安装。
- **上一版包备份**：`backup/Rikkanon_v1.3.1_Release_arm64-v8a_subagent-fix_prev-84a15e89.apk`
  - 更早一版：`backup/Rikkanon_v1.3.1_Release_arm64-v8a_subagent-fix_prev-4bc1c328.apk`

---

## 七、文档同步情况

- **已写进现有文档的**（批次一）：
  - `MOD_DOCS.md` 修订包部分第 8、9 条，模块 6 第 5 点，修订包标题；
  - `README.md` / `README_ZH_CN.md` 修订包部分第 8、9 条（两份内容保持一致）；
  - `RELEASE_NOTES_v1.3.1.md` 第 8、9 节与修订包标题；
  - `docs/references/chat-generation-pipeline.md` 新增“子代理结果回传”一节。
- **尚未写进现有文档的**（批次二）：`conversation_report` 工具、`subAgentEnableReportTool` 开关、`notes` / `last_tool_call` 字段、无正文兜底。都在本文里。
- **另一处待更新**：`RELEASE_NOTES_v1.3.1.md` 里修订包的 SHA-256 仍是上一版 `84a15e89…`，与当前包不一致。
