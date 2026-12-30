# Rikkanon v1.3.4

> **⚠️ 更新说明（请谨慎更新）**：本次 `v1.3.4` 以**修 bug、稳定性与性能优化**为主（修复左侧抽屉历史滚动回跳、终端与命令并发卡死、后台子代理通知丢失，增量落库与长对话减负），并包含压缩到请求边界冻结与文档式可选「编辑工具改写摘要」、中文精确搜索与分组、插件容错清理等调整及三个小功能。**本版本仍然未经充分测试（个人日常自用向），请谨慎更新，升级前建议先备份聊天记录与配置数据。**  
> 应用包名 `me.rerere.rikkahub.rikkanon`（与原版 RikkaHub 独立共存）；完整架构与历史更新记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。
> **相对 v1.3.3 的概览说明**：本文档收录 v1.3.4 全部改动的详细技术说明、相关代码文件与边界条件；面向普通用户的简洁版说明见 GitHub Release `v1.3.4` 页面。
>
> **提示**：不改动对话数据结构、不改动 Room schema；新增的设置字段带默认值，无需迁移。

---

## 本次更新概览（11 条）

1. **左侧抽屉历史会话滚动与显示修复**：修复往下翻历史时因后台写库触发分页刷新、列表反复跳回前面难以翻到底的问题（修正不开占位符时的刷新位置计算，保留关闭占位设置）。子代理是否单独显示改为按数据库真实父子归属判断：父会话真被删除才放出来当普通会话；父还在且同属当前列表助手就只挂在父会话 `▸ N` 树下（跨文件夹去父树下看）；在子代理自己助手 B 的列表里正常显示，不再随分页加载范围忽隐忽现。同时当前主对话的子代理树默认收起（点 `▸ N` 展开），清理空日期标题与空占位间距，补预加载保护防止末尾全是隐藏子代理时翻不动；手动拖动列表后不再被自动定位抢走滚动；同时间戳排序增加 `id DESC` 唯一兜底。
2. **修复终端 fork 与命令并发卡死**：新增全局子进程创建锁（`ProcessStartLock`），把终端 JNI 创建伪终端与普通 `ProcessBuilder.start()` 串行化，修掉并行新建终端和运行 shell / 写文件工具时偶发相互卡死、stdin 写不进去的问题。
3. **修复后台子代理完成通知丢失**：主对话不在前台或未驻留内存时，改为先把主对话加载回内存、再取走待发完成报告并发送（取走与发送之间不再被慢速读库插入挂起点）。避免新完成的子代理取消旧通知任务时把已取出的通知文本一起丢掉（之前多只收到最后一条）。
4. **长对话落库、fork 与内存性能优化**：会话保存改为增量落库（只重写脏尾部节点、32 个一批序列化，全文索引只重算脏节点）；打开会话时的冷启动恢复与实体构造移出主线程，检查点写回加「节点已变就不覆盖」保险。普通「创建分支」移到 IO 线程、克隆子代理直接搬数据库行不解析正文、fork 产物不再建常驻 session，修复抽屉查看子代理页造成的引用计数泄漏，历史预览搜索加 250ms 防抖。
5. **子代理设置页清理与 OCR 预设修复**：嵌套子代理设置页去掉重复的自动压缩卡片、隐藏对子代理实际不生效的「操作审批」开关组，面板标题改为「对嵌套子代理的控制权限」。修复任务提示词默认预设第一次创建时漏补 `📌 任务内容` 标记块，导致全新安装首次改设置把整份设置重建一遍的问题。
6. **插件容错与注销残留清理**：生成链路上的插件 Hook（消息/预设/参数/流式/工具前后/审批/正则/宏/HTTP 拦截等）出错时只跳过该插件、不打断整轮对话，错误记入插件错误列表并在聊天页提示（同插件同 Hook 10 秒内只记一次；用户主动选择的插件工具、渠道、面板、`rikka.expose` 仍明确报错）。插件运行时崩溃立即从所有 Hook 链摘除并释放 QuickJS，不自动重启。注销注册后及时停止进行中的 `onStream` / `intercept` 会话回调、先按 tag 全清再重排定时任务、删除非活跃插件的 Skill 目录。
7. **上下文压缩机制调整（基于 v1.3.3）**：压缩改为「到请求边界冻结」：生成中的会话也可排队压缩，当前工具步跑完、发下一请求前冻结执行（压缩期间不发上游请求），压完换最新列表继续；正常结束/异常有收尾兜底，被手动停止时排队请求返回失败。自动压缩检查挪到每个请求边界（工具把上下文撑大不用等下一轮），压缩时状态栏显示「正在压缩…」。文档式新增可选开关「允许用编辑工具改写摘要」（`compressAllowEditSummary`，默认关）：在上一份摘要基础上用 `write` / `edit` / `delete_compression_document` 增删改文档，开启编辑且已有旧摘要时数量与字数约束留空（仅保留工具调用次数上限），未改部分原样保留。默认文档式措辞「压缩」改为「总结」（已安装预设不自动改写）；token 上限输入框下方实时显示 K / M 换算提示。
8. **中文精确搜索与结果按会话汇总**：中文片段改为顺序紧挨的短语精确匹配（修复夹字/乱序误命中、句子带标点零结果的问题），标点与空白切段后段间 `AND`；英文数字继续走拼音与前缀，索引与分词器未动不用重建。搜索结果第一层按会话汇总命中数（最多 30 个会话），点进会话看具体命中（最多 50 条）并支持在该会话内继续搜索。
9. **HTTP 拦截新增 `match` 注册级预过滤（宿主先判断要不要进 JS）**：`rikka.intercept(fn, { match: { method, url, task } })` 支持在注册时声明匹配条件——宿主在构造 payload、读取请求体、序列化或进入 QuickJS **之前**先在原生层判断：不匹配的请求这个插件完全不参与；所有 intercept 都不匹配时直接放行，连拦截会话都不创建。`method`（字符串或数组，不区分大小写）、`url`（支持 `*` 通配任意字符，整体不区分大小写）、`task`（对应 `ctx.task`，字符串或数组）三个键都可省略，写了就都要满足（AND）；按「轮到该插件时的请求」判断（前面插件改过 URL / method 也按改后的算）；未知键或类型不对在注册时直接报错；不写 `match` 保持旧行为。
10. **插件管理列表上下分区布局**：已安装列表改为上方展示名称（最多 2 行）、版本与运行状态、单行插件 ID，下方独立控制栏放带文字的上移/下移按钮（首末项禁用与原 `swapPriority` 逻辑不变）和开关，不再把长名称和长 ID 挤成窄条；按钮圆角跟随 `ui.style("button")` 与 `ui.shapes`，保留整行点进详情与 `card_group.item` 插槽。
11. **顺带新增的三个小功能**：① **从摘要创建分支（最小 fork）**：长按消息菜单新增，只保留「最后一份压缩摘要 .. 目标消息」的当前分支（不留历史分支版本、不克隆子代理、不带旧子代理映射），成本只跟尾部长度有关，原「创建分支」完全不变；② **工具尾部一键继续**：工具跑完停在最后一个 part 且无待审批、非生成中且输入为空时，发送键变成播放图标，直接把当前上下文交给生成循环续跑，不追加 USER 消息、不改已有 parts（键盘回车、`onSendClick` 和 Custom UI `"send"` 语义不变）；③ **Markdown 工作区文件/图片多格式直开**：支持 `sandbox:` 变体、`file:`、Rootfs 绝对路径、相对 `workspaceCwd` 路径与反斜杠/百分号中文空格编码；图片本地直读或 SSH 按内容哈希缓存显示，点链接在应用内直接看图片、预览 HTML（自动内联本地图片/CSS/经典 JS 并可切源码）或看代码文本，其余走系统打开（失败回退分享），打不开时静默回退不弹 Toast，不改任何提示词。

## 本次更新内容与相关文件

### 文档式压缩：允许用编辑工具改写摘要（新增开关，默认关闭）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/ai/CompressionDocuments.kt`（新增：摘要拆分、收集器、三个工具）
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`（`compressDocument`）
  - `app/src/main/java/me/rerere/rikkahub/data/datastore/Settings.kt`、`PreferencesStore.kt`、`SettingsFields.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/setting/CompressSettingsCard.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/model/TaskPrompt.kt`
  - `app/src/main/res/values*/strings.xml`
  - 测试：`app/src/test/java/me/rerere/rikkahub/data/ai/CompressionDocumentsTest.kt`
- **更新内容**：
  - 模型设置 → 压缩设置 → 文档式，新增 **「允许用编辑工具改写摘要」** 开关（`compressAllowEditSummary`，默认关闭）；
  - **开启且已有上一份摘要时**：把上下文里实际在用的那份摘要按 Markdown 标题拆成文档（以全文最浅的标题层级为边界，更深的标题留在段内，代码围栏里的 `#` 不算标题；识别未成功则将整段摘要视为一份文档），交给模型用编辑工具进行编辑，且此时仍可以写入新文档；
  - 压缩请求里把检查点那条消息换成带编号的 `<existing_summary><doc id="Dn">…</doc>…</existing_summary>`（只在内存里，不落盘；XML 模式照旧走 `toCompressionXml()`，标签被转义成文本，模型照样读得到）；
  - 工具从 1 个变 3 个：`write_compression_document`（只写新主题）、`edit_compression_document`（`old_text` 省略即追加到末尾，否则替换，复用 `TextReplacers` 的 exact → line_trimmed → block_anchor 三级匹配；结果里回带改后的文档，匹配失败时把当前内容带在报错里）、`delete_compression_document`。规则写在工具描述里，提示词预设和声明模板的结构没有改；
  - **数量与字数约束整体留空**：文档数量与单份 token 上下限不再注入、不再校验，只有工具调用次数上限仍然生效；
  - 没被改动的部分原样保留，落盘按 Markdown 标题拼接（模型新写的文档是 `# 名称`）；编号在一轮内稳定，删掉 D2 之后 D3 仍然叫 D3；
  - 一次工具都没调、或文档被删光 → 压缩失败、对话不变；
  - 开关关闭或没有上一份摘要：行为与之前完全一致；
  - 收集器加了 `Mutex`（同一轮里的多个工具调用是并发执行的）；
  - 默认声明措辞：「压缩」→「总结」（`[总结声明] 请把上面这段对话总结为若干份文档…`），「写文档的工具调用最多 N 次」→「工具调用最多 N 次」，写文档工具描述里的 compression 改成 summary。**已经安装的预设不会被自动改写**，需要的话在提示词预设里手动改或新建预设。

### 压缩改为「到请求边界冻结」，自动压缩挪到每个请求边界
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`（压缩请求队列、`compressConversation()` / `executeCompression()` / `insertCompressionSummary()` / `runCompressionGate()` / `flushPendingCompressions()` / `autoCompressHit()` / `isCompressedRangeIntact()`；`handleMessageComplete` 的 `beforeRequest` 闸门与收尾兜底）
  - `app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`（`generateText` 新增 `beforeRequest` 参数）
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`（`conversation_compress` 的工具描述）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt`
  - `app/src/main/res/values*/strings.xml`（`chat_page_compress_cancelled`、自动压缩说明文案）
  - 测试：`app/src/test/java/me/rerere/rikkahub/service/CompressedRangeTest.kt`（新增：范围指纹）
- **更新内容**：
  - **压缩请求排队，循环在下一个请求边界取走**：手动压缩、上级代理的 `conversation_compress` 对正在生成的会话不再直接失败。循环等这一步的工具都跑完、还没发下一个请求时停下来做压缩，**压缩期间不往上游发包**，压完再继续；
  - **压完换列表**：循环把自己的消息列表换成状态里的最新一份（带检查点）再发下一个请求，增量落库的脏区起点同步修正；
  - **收尾兜底**：这一轮没再经过边界就结束时补做（正常结束、报错、生成没跑起来都有兜底）；生成被停掉时，排队中的请求直接返回失败，不重新生成摘要；
  - **只有被压缩的那段历史变了才失败**：按「节点 id + 当前选中的消息 id」记下被压缩范围的指纹，插入前核对；保留区怎么改、后面新增什么都不影响。摘要期间如果开始了新一轮生成，摘要先留着等下一个边界再插，不会去动正在流式写入的会话；
  - **空闲时照旧当场压**；目标正停在待审批的工具上时仍然立刻失败（否则上级代理自己卡在压缩里没法审批）；
  - **自动压缩的检查点从「每轮开始前」挪到「每个请求边界」**（每步工具调用跑完、发下一个请求之前），工具把上下文撑大后不用再等下一轮；
  - 压缩期间状态栏显示「正在压缩…」。

### 自动压缩的 token 上限显示 K / M 单位
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/ui/components/ui/IntSettingItem.kt`（新增可选的 `hint` 行）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/ai/AutoCompressSettingsCard.kt`（`tokenLimitHint()`）
- **更新内容**：「上下文 token 上限」输入框下面实时显示换算结果（`500000` → `= 500K`，`5000000` → `= 5M`），免得 50 万和 500 万看岔。

### 子代理页面清理
- **相关文件**：`app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantSubAgentPage.kt`
- **更新内容**：
  - 「嵌套子代理设置」页顶部那张自动压缩卡片去掉：它写的是子代理自己的自动压缩，和上一级「子代理工具管理」面板、助手自己的基础设定是同一份设置；
  - 子代理自己的「主代理控制权限与审批」面板里不再显示「操作审批」那一组：子代理作为子代理运行时，工具审批只认上一级「子代理工具管理」里按工具名勾的名单，这组开关不生效。面板标题与副标题相应改成「对嵌套子代理的控制权限」；
  - 权限开关与审批开关仍然分层：能不能发在权限面板，要不要批在上一级的工具管理面板。

### 修复：OCR 任务提示词默认预设缺少「任务内容」标记块
- **相关文件**：`app/src/main/java/me/rerere/rikkahub/data/model/TaskPrompt.kt`（`TaskPromptDefaults.defaultSet`）
- **更新内容**：默认预设集在创建时也补一遍「任务内容」标记块。此前第一次规整（直接建默认预设）不补、后续规整才补，全新安装后第一次改设置时会把整份设置重建一遍。

### 修复：终端 fork 与 ProcessBuilder 并发导致 shell/write 工具卡死
- **相关文件**：
  - `workspace/src/main/java/me/rerere/workspace/ProcessStartLock.kt`（新增：全局子进程创建锁）
  - `workspace/src/main/java/me/rerere/workspace/ProotShellRunner.kt`（`execute()` 的 `ProcessBuilder.start()` 加锁）
  - `workspace/src/main/java/me/rerere/workspace/WorkspaceShellRunner.kt`（`HostShellRunner.execute()` 加锁）
  - `terminal/src/main/java/com/termux/terminal/LocalPtyTransport.java`（`JNI.createSubprocess()` 加锁）
  - `terminal/build.gradle.kts`（新增 `project(":workspace")` 依赖）
- **更新内容**：
  - **现象**：`workspace_terminal new_session` 与 `workspace_write_file` / `workspace_shell` 同一批并行时，终端很快返回 `prompt_ready`，但写文件那条一直没有结果（`executed:false`、目标文件 0 字节、`cat` 等 stdin 不退出），且 30 秒超时也不报；
  - **原因**：`ProcessBuilder.start()` 内部会临时建管道（含 fail 管道）。同一时刻 terminal 的 JNI forkpty（`termux_pty.cpp` `create_subprocess()`）fork 出的子进程把这根管道 fd 一起复制走并一直留着，`start()` 卡在等管道 EOF，`readResult()` 没机会执行 → `StreamWriter` 没启动 → stdin 没写也没关 → `cat` 干等；
  - **修复**：新增 `ProcessStartLock`，把 `JNI.createSubprocess()`（`LocalPtyTransport.start`）与 `ProcessBuilder.start()`（`ProotShellRunner.execute` / `HostShellRunner.execute`）互斥，两者不再同时 fork；
  - `termux_pty.cpp` 未改（只做加锁）。

### 会话落库改为增量写（只写脏尾部 + 分批序列化 + FTS 只重算脏节点）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/db/dao/MessageNodeDAO.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/db/fts/MessageFtsManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/model/Conversation.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ConversationSession.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
- **更新内容**：
  - 原来每次保存都是「删掉该会话全部节点 → 全量重新序列化 → 全量重插」，再把该会话全部 FTS 行读出来逐条比对，长会话每轮都要付一次整段代价；
  - 现在会话记住上一次落库的那份节点引用（`ConversationSession.persistedNodes`），保存时按引用比对出脏区起点（`commonUnchangedNodePrefix`），只重写这段尾部；
  - 写之前在事务内用一条只读主键 / 位置 / 分支下标的轻量查询（`MessageNodeDAO.getNodeKeysOfConversation`，不碰 `messages` 大字段）核对准备跳过的前缀，对不上或尾部结构变了就退回整段重写 / 先删尾部再写；
  - 节点分批（32 个一批）序列化 + 插入，瞬时字符串内存不再翻倍；
  - FTS 只读 / 重算脏节点的索引行（脏节点 ≤ 400 个时直接在 SQL 里按 `node_id` 过滤），尾部结构变化时仍整段重算以清理残留；
  - 打开会话时的冷启动恢复回写也只写被恢复改过的节点；
  - 不改动 Room schema（仍是 `version = 31`，新增的只是一条只读查询），不改动对外行为与对话数据结构。

### 打开会话的 CPU 密集段移出主线程；检查点写回加「状态变了就不覆盖」保险
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`
- **更新内容**：
  - 冷启动恢复（遍历所有节点）、转存残留 base64、构造会话实体时的全量扫描都是纯 CPU，原本跟着调用方线程跑，而 `ChatVM` 用的是 `viewModelScope`（主线程），打开会话时这些都落在主线程上；
  - 现在只在**不会写会话状态**的地方挪到后台：`loadConversation` 的冷启动恢复与转存残留 base64、`upsertConversation` 构造会话实体；
  - `ChatPage` 四处「滚动到底」改用 `messageNodes.size`，不再为拿一个长度去分配整份 `currentMessages`；
  - **刻意不挪**：`checkpointConversationStep` / `saveConversation` / `checkInvalidMessages` 里「读会话快照 → 转换 → 写回会话状态」的 CPU 段保持在调用方线程 —— 在那里切线程会打开「用旧快照覆盖并发写入的工具结果」的窗口，曾因此让 fork 出来的子代理在抽屉里反复出现 / 隐藏；
  - **加固**：`checkpointConversationStep` 写回前自检，若期间会话节点列表已变，这一轮不覆盖、不落库，交给下一轮检查点；正常情况行为不变。

### 修复：后台子代理完成通知被取消导致丢失（主对话不在前台时往往只收到一条）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`（`scheduleParentSubAgentNotification`）
- **更新内容**：
  - **现象**：主对话不在前台 / 不在内存时，后台多个子代理先后完成，往往只收到最后一条通知；
  - **原因**：通知任务原来是「先从待发表把报告取走（drain）→ 再把主对话整段读进内存 → 再发送」，而每来一个子代理完成都会 `cancel` 上一个通知任务。主对话不在内存时第二步是整段读库、很慢，这期间被取消，已取走的通知文本就随任务一起丢了（待发表已空，新任务也补不回来）；
  - **修复**：把「加载主对话」挪到「取走待发报告」之前，取走与发送之间不再有挂起点；任务被取消时报告仍留在待发表里，由新任务接手。合并（压着等、凑齐一起发）与紧急状态立即唤醒的行为不变，顺带省掉一次整段读库。

### 最小 fork：从摘要创建分支（新功能）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`（新增 `forkMinimalFromCheckpoint()`）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessageActions.kt`、`ChatMessage.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatList.kt`、`ChatPage.kt`、`ChatVM.kt`
  - `app/src/main/res/values*/strings.xml`
- **更新内容**：
  - 长按消息菜单新增「从摘要创建分支」，紧跟在「创建分支」下面；这条消息之前没有压缩摘要时置灰，点下去提示「这条消息之前还没有压缩摘要」；
  - 只保留「目标消息之前的最后一份压缩摘要 .. 目标消息」这一段的**当前分支**：不留历史版本、不克隆子代理、不保留子代理编号映射；摘要节点保留检查点标记，新对话以后还能继续压；
  - 成本只跟尾部长度有关，不再跟整段对话长度有关（请求本来就只发「最后一份摘要 + 之后的消息」，摘要之前是死重量）；克隆子代理那一大坨也一并消失；
  - 长按摘要气泡本身用这个，等于「只带这份摘要的新对话」；
  - **已知边界**：摘要之后如果还派过子代理，那些 `conversation_send` 工具调用会留在新对话里，但对应子代理已不存在；
  - 现有「创建分支」的语义一个字没改（全量复制、保留所有历史版本、克隆子代理）。

### fork 与长对话性能修复
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`、`data/db/dao/ConversationDAO.kt`、`data/model/Conversation.kt`
  - `ai/src/main/java/me/rerere/ai/ui/Message.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ConversationList.kt`、`ChatList.kt`
- **更新内容**：
  - **fork 挪出主线程**：整个 `forkConversationAtMessage` 改到 IO 线程。原先节点深拷贝、附件物理复制、克隆子代理全在主线程，长会话点下去直接冻界面；
  - **克隆子代理不再解析 JSON**：源子代理不在内存里时直接搬数据库行（边读边写，一次 64 行），正文一个字节都不解析；只有源子代理还在内存里（有未落库改动）才走内存克隆。语义不变；
  - **fork 产物不建常驻 session**：原来 fork 出来的主对话与每个克隆子代理都会建一个没人引用的 session（永不触发空闲回收），fork 一次就是 1+N 份完整节点树永久驻留内存；现在只落库；
  - **标题去重只查标题列**：不再把该助手所有会话整行拉出来；
  - **子代理扫描提速**：去掉每条消息两次 List 分配，正则前加 `conversation_id` 子串预检，返回结果完全一致；
  - **进页面的自愈扫描挪到后台**：`discoverAllChildConversationIds` 不再占主线程，行为不变；
  - **抽屉第二层子代理条目不再扫**：它的数量恒为 0、也不会展开；
  - **历史预览搜索加 250ms 防抖**：原来每敲一个字就把整段对话扫一遍，准确度不变；
  - **修复：抽屉里只取流不登记引用的泄漏**：看一次子代理页面会把父对话整棵树永久留在内存里，已补上引用计数；
  - **压缩 / token 估算的摘要文本改为有界拼接**：不再「先把整条消息拼完再砍到 2000 字」，输出逐字节一致；段落式 / 文档式压缩未动；
  - 不改动 Room schema、对话数据结构与现有 fork / 压缩的对外行为。

### 中文搜索改为整句精确匹配
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/db/fts/MessageFtsManager.kt`
  - 测试：`app/src/test/java/me/rerere/rikkahub/data/db/fts/FtsMatchQueryTest.kt`
- **更新内容**：
  - 原来中文片段拆成单字用 `NEAR` 连起来：NEAR 不看顺序、允许中间夹字，搜一句句子等于「这些字在附近一起出现」；句子里带标点时整句直接零结果；
  - 现在中文片段拼成一个短语（每个字单独加引号用 `+` 连起来），要求按顺序紧挨着出现 = 精确子串；英文数字继续走 `simple_query`；
  - 标点、符号、空白当分隔符，先切段、每段一个短语、段间 `AND`；emoji 之类符号会被丢掉；
  - 不再容忍中间夹「的」之类的字；索引与分词器没动，不用重建索引。

### 搜索结果先按会话汇总，点进去再看命中
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/db/fts/MessageFtsManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/search/SearchVM.kt`、`SearchPage.kt`
  - `app/src/main/res/values*/strings.xml`
- **更新内容**：
  - 高频词在一个长会话里能命中几十条，原来平铺出来会把别的会话整个挤掉（`LIMIT 50`）；
  - 第一层按会话汇总（标题 · N 条命中 · 时间，最多 30 个会话），相关度排序取该会话里最好的一条；
  - 点一个会话进去只看这个会话里的命中（最多 50 条），点命中照旧跳到消息；
  - 选中后顶部有范围条「正在「标题」内搜索 · 全部会话」，改关键词只在这个会话里搜；
  - 插件的 `search.results` 钩子作用在第二层；两层都还没有分页。

### 插件出错不再打爆对话
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/plugin/PluginBridge.kt`
  - `plugin/src/main/java/me/rerere/plugin/host/PluginHost.kt`
  - `plugin/src/main/java/me/rerere/plugin/runtime/PluginRuntime.kt`
  - `plugin/src/main/java/me/rerere/plugin/http/PluginInterceptor.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`
  - 测试：`plugin/src/test/java/me/rerere/plugin/PluginInterceptTest.kt`
- **更新内容**：
  - 原来生成链路上的 hook 是裸调用，插件抛错 / 超时 / 返回格式不合法会一路抛到生成循环，整轮生成失败；运行时崩了之后这个插件还留在每条 hook 链上，之后每次调用都抛；
  - 现在生成链路上的 hook（消息 / 预设 / 世界书 / 参数改写、流式、工具前后、审批、工具列表、正则、宏、输入、附件、落库、搜索结果、后台任务）失败时只跳过这个插件，主路继续；错误记入插件错误列表，聊天页给一条提示；
  - 用户显式选的东西仍然报错：插件工具执行（变成工具错误结果）、插件渠道 / 搜索 / TTS / ASR / 媒体生成、插件面板、`rikka.expose`；
  - 运行时崩了（JS 异常 / QuickJS 内存超限）：立刻从所有 hook 链摘掉、记错误、释放 QuickJS；**不自动重启**，排查后手动停用再启用或重载；
  - `intercept` 的 handler 失败：没调过 `next` 就替它继续，调过且没动过响应体就原样返回上游响应，已经读过响应体才让请求失败。

### 插件注销后的残留清理
- **相关文件**：
  - `plugin/src/main/java/me/rerere/plugin/runtime/PluginRuntime.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/plugin/PluginScheduleManager.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/skills/SkillManager.kt`
- **更新内容**：
  - 进行中的 `onStream` / `intercept` 会话：注册被注销（或运行时挂掉）后立刻停止调用这个 handler，流照常走完并通知 JS 释放实例；
  - 定时任务：原来只在「一个 schedule 都不剩」时才清，现在先按 tag 全清再按当前注册重排，失效的 periodic work 不再每 15 分钟白唤醒一次；
  - 插件 skill 目录：不在活跃名单里的目录从磁盘删掉；
  - `rikka.ws` 连接、流式 `fetch` 没读完的响应体、`rikka.java` 句柄不归注册表管，仍是停用插件时（或自己 close / release）才释放。

### `rikka.intercept` 注册级匹配 `match`
- **相关文件**：
  - `plugin/src/main/java/me/rerere/plugin/runtime/Bootstrap.kt`
  - `plugin/src/main/java/me/rerere/plugin/http/PluginInterceptor.kt`
  - `PLUGIN_API_DOC.md`（第四章第 4 节）、`PLUGIN_DESIGN.md`
- **更新内容**：
  - `rikka.intercept(fn, { match: { method, url, task } })`：宿主在构造 payload 之前判断，不匹配的请求不读 body、不序列化、不进 QuickJS；所有 intercept 都不匹配时直接放行；
  - `url` 里 `*` 匹配任意字符；按「轮到该插件时的请求」判断；未知键、类型不对在注册时直接报错；没写 `match` 就是旧行为；
  - 匹配上的请求仍然要把 body 送进 JS（要省掉得把 `req.body` 改成句柄 / 流式读取，是另一个 API 改动）。

### 工具尾部空输入一键继续（发送键「继续」模式）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/service/ContinueGeneration.kt`（新增：`canContinueGenerationFromToolTail` 纯尾部判据）
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`（`continueGeneration(conversationId)`）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt`、`ChatPage.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/ai/ChatInput.kt`（实体 `SendButton` 的继续模式与点击/长按分支）
  - `app/src/main/res/values/strings.xml`、`values-zh/strings.xml`（`continue_generation` 无障碍说明）
  - 测试：`app/src/test/java/me/rerere/rikkahub/service/ContinueGenerationTest.kt`
- **背景**：连续多步工具调用合并存储在同一条助手 `UIMessage.parts` 中。工具已跑完、准备请求下一棒时若生成链因网络 / 上游 / 流解码等原因中断，普通发送「继续」会额外追加一条 USER 消息并走 `sendQueuedMessage()` 的预处理；此前的变通办法是在末尾加一个假正文或假思考，再对它点「从此步 Roll」，操作绕且可能把假部件带进后续请求。
- **更新内容**：
  - **点亮条件（同时满足）**：当前未生成（`loading == false`）、输入为空（沿用 `ChatInputState.isEmpty()`，即文字 `isBlank()` 且无附件）、非编辑消息模式（`!state.isEditing()`），并且最后一个 `MessageNode` 当前选中的消息是 `ASSISTANT`、其 `parts.lastOrNull()` 是 `isExecuted == true`（`output` 非空）的 `Tool`，且该消息内没有任何 `isPending` 工具。
  - **为什么看 `lastOrNull()` 而不是 `getTools().isNotEmpty()`**：模型在工具之后给出的最终答复（如「天气晴朗」）也会作为 `Text` 追加到同一条 `UIMessage.parts`，此时 `getTools()` 仍非空。只有最后一个 part 仍是已执行 Tool 才算停在工具尾部；一旦后续接出正文/思考，按钮自动恢复灰键。
  - **点击直接续跑原上下文**：`ChatService.continueGeneration()` 在会话锁内拒绝与活跃生成 Job 并发；启动后台生成 Job 后先等 `stopCleanupJobs` 收尾与 `ensureInitialized()`，按最新状态复核尾部条件，然后直接调用现有 `handleMessageComplete(conversationId)`。不追加 USER 消息、不预先改写 `parts`、不新建分支、不塞假部件，也不调用普通发新消息前的 `finishInterruptedPendingTools()`。
  - **生成循环行为**：当末尾没有 `canResumeExecution` 工具时，`GenerationLoop` 直接进入 `generateInternal()` 把现有上下文发给 Provider；若同一条助手消息里还留有 `Approved` 等可恢复工具，则先走原有 `pendingTools` 分支执行它们，再进入下一次模型请求。Provider 序列化层照常把已执行 Tool 展开为工具调用与结果，后续新 part 接在原助手消息后并继续连续工具循环。现有 `checkInvalidMessages`、压缩闸门、`beforeRequest`、输入转换与增量落库照常执行。
  - **发送键状态优先级不变的部分**：`loading && 输入为空` 仍是中断；输入非空（文字或附件，包括输入「继续」二字）仍走原 `onSendClick`（发送 / 插话排队 / 编辑保存）；其余空输入场景保持灰色禁用。继续态长按忽略，不会触发「无回答发送空输入」。
  - **语义与 Custom UI 边界**：只改实体 `SendButton` 的显示和点击分支；`ChatInput` 的 `sendMessage()`（键盘 IME 回车）、`onSendClick` 以及 Custom UI `"send"` / `"send_without_answer"` 动作均保持原语义。原生输入栏与 `chat.input` 的 `Host("send_button")` 共用该按钮而自动生效；完全自绘且只绑定 `"send"` 的主题按钮保持纯发送，不被暗改。
  - **兼容与边界**：不改 `finishGeneration()` / `finalizeInterruptedParts()` 的失败收尾规则，不改 `ConversationConfig`、`UIMessage` 或 Room schema（仍为 version 31），无新增设置字段。只开放当前末尾工具尾部的严格规则；工具后已有半截正文、或断点后又发了新消息的场景不由此按钮处理。

### 插件管理列表改为「文字在上、控制栏在下」
- **相关文件**：`app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/plugin/PluginsPage.kt`（`PluginsPage` 的已安装列表 `item` 布局）
- **背景**：原来 `ListItem` 右侧 `trailingContent` 横排放两个默认约 48dp 的 `IconButton`（上移/下移）和一个轨道宽 52dp 的 `UISwitch`，仅尾部控件就约 148dp，加上前置图标、间距和页面留白后，留给名称与 ID 的宽度只剩约 90～100dp，长名称和包名 ID 被挤成多行碎段，且箭头颜色偏淡不易辨认。
- **更新内容**：
  - 不再向 `trailingContent` 塞控制组；上方文字区完整利用图标右侧宽度：标题独立显示（`titleMedium`，最多 2 行省略），下一行 `版本 · 运行状态`（未启用 / 运行中 / 已终止或启用失败提示，异常用 `error` 色），再下一行插件 ID（单行省略，完整 ID 仍可在详情页查看）。
  - 下方独立控制栏：左侧为带图标与文字的 `TextButton`「上移」「下移」（首项/末项分别禁用，保留原触控区域与 `swapPriority` 逻辑），右侧弹性留白后放原 `UISwitch`（开关持久化与失败错误处理不变）；按钮形状接 `uiButtonShape()`，可跟随 `ui.style("button", { corner })` 与 `ui.shapes`。
  - 保留 `CardGroup` 的普通 `item(onClick = ...)`、整行点击进入插件详情、分割线与 `UISlot("card_group.item")` 包装；子按钮和开关各自消费点击，不触发整行跳转。未改动 `CardGroup`、插件运行时或插件包。

### Markdown 工作区文件/图片多格式直开（宿主侧解析，不加提示词）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/WorkspaceLinkPaths.kt`（新增：纯字符串多格式路径解析）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/WorkspaceHtmlInliner.kt`（新增：HTML 本地图片/CSS/经典 JS 内联）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/WorkspaceLinkSupport.kt`（新增：图片解析、链接点击分发、应用内预览弹窗、内容哈希缓存导出）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/Markdown.kt`（`MarkdownBlock` 增加可选参数 `onLinkClick`，默认接入工作区链接处理与图片解析）
  - `app/src/main/java/me/rerere/rikkahub/ui/context/LocalWorkspace.kt`（新增 `LocalWorkspaceCwd`）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatList.kt`（向列表提供会话 `workspaceCwd`）
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessage.kt`（压缩摘要与子代理通知卡片补齐 `LocalWorkspaceId`）
  - `app/build.gradle.kts`（显式声明 `libs.jsoup`，该依赖原本已由 `:ui` 打入 APK）
  - 测试：`app/src/test/java/me/rerere/rikkahub/ui/components/richtext/WorkspaceLinkPathsTest.kt`、`WorkspaceHtmlInlinerTest.kt`
- **背景**：模型常按其他平台习惯输出 `[...](sandbox:/workspace/...)`、`file:///workspace/...` 或相对路径链接/图片，而原实现既不识别 `sandbox:`（普通链接直接交系统 `ACTION_VIEW`，悬浮窗里静默无反应、主界面抛异常），图片也只认 `/` 开头的本地路径且不支持 SSH 工作区；仅靠提示词约束又不够稳。
- **支持格式（链接与图片共用解析）**：
  - `sandbox:`（`sandbox:/...`、`sandbox:///...`、`sandbox://...`）、`file:`、Rootfs 裸绝对路径（`/workspace/...` 等）；
  - 相对当前会话 `workspaceCwd`（缺省取工作区 `layout.workspaceDir`）的相对路径，兼容反斜杠 `\` 与 `.` / `..` 归一；
  - 百分号编码（UTF-8 中文/空格、`%23` 等），保留字面 `+`、去掉 `?query` / `#fragment`；`<...>` 包裹的目标自动解包；
  - `http(s)`、`data:`、`content:`、`mailto:` 等非本地文件协议一律不当作工作区路径；不在工作区内的真实宿主 `file:` 原样回退。
- **Markdown 图片**：
  - `![...](...)` 命中上述格式时解析成宿主可读文件路径交给 Coil；本地直接读文件，SSH 工作区等无本地落点时导出到缓存（按内容 SHA-256 分目录存放，同名覆盖不命中旧缓存；单文件 40MB 上限、7 天过期与 256MB 总量清理）；
  - 解析不到时回退原 URL，保持原有网络图片 / 宿主本地文件加载不变。
- **点击链接按类型直接打开（不离开当前页面）**：
  - 图片：弹应用内可缩放查看器 `ImagePreviewDialog`（支持保存）；
  - `.html` / `.htm`：弹全屏内置 WebView 渲染预览，支持「源码 / 预览」切换与「其他应用」外开；预览前把本地相对图片（转 `data:` URI 并移除 `srcset`）、本地 `<link rel="stylesheet">` 和经典 `<script src>` 内联进 HTML（`script/style` 用 `DataNode` 写入，避免 `<`、`>`、`&` 被转义；总内联资源预算 40MB），在 `allowFileAccess=false` 的 WebView 里也能显示本地配图；
  - 常见文本/代码扩展名：应用内可选中源码视图（超长有显示截断提示）+「其他应用」按钮；若内容含 NUL 字节按二进制处理转外部打开；
  - 其余文件：经 `FileProvider` 发起系统 `ACTION_VIEW` 选择器，无处理器时回退 `ACTION_SEND` 分享。
- **静默容错（不弹 Toast）**：
  - 只显示不点击时不触发任何弹窗；文件不在当前工作区（纯引用/历史路径/其它环境路径）、未绑工作区或工作区服务不可用时，静默回退原链接处理；
  - 系统 `UriHandler` 也打不开时只忽略异常并记 `Log.w`（不弹 Toast、不让 `ActivityNotFoundException` 转成 `IllegalArgumentException` 冒到主界面）；读取失败/超限/外开失败同样只记日志不弹 Toast。
- **边界与不变项**：
  - **未改动任何工作区/助手/工具提示词**，未改 Room schema、对话数据结构与 ProGuard 规则；Custom UI 插槽契约不变（`MarkdownBlock` 仅新增带默认值的可选参数 `onLinkClick`），非工作区链接仍走原 `LocalUriHandler`；
  - HTML 预览内多文件 ES Module 的相对 `import`（`type="module"` 脚本不内联）以及 HTML 内部点 `<a href>` 跨文件跳本地页不在本次处理范围内。
- **验证**：`WorkspaceLinkPathsTest`（11 个）与 `WorkspaceHtmlInlinerTest`（6 个）共 17 个单元测试全部通过；`:app:assembleRelease` 完整构建（含 R8 与 `lintVitalRelease`）通过；APK ZIP 完整性与签名验证通过。**未做真机安装验证。**

### 左侧抽屉历史会话列表滚动回跳修复（刷新绝对锚点 + 子代理挂载解耦分页窗口 + 拖动优先）
- **相关文件**：
  - `app/src/main/java/me/rerere/rikkahub/data/repository/AbsoluteOffsetRefreshPagingSource.kt`（新增：抽屉专用 PagingSource 刷新绝对偏移包装层）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ConversationListVisibility.kt`（新增：子代理独立行隐藏判据与绘制前过滤纯逻辑）
  - `app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`（抽屉两个分页接入包装层；`observeExistingParentAssistants`）
  - `app/src/main/java/me/rerere/rikkahub/data/db/dao/ConversationDAO.kt`（抽屉两个查询排序追加 `id DESC`；新增只读 `observeIdAssistantRefsByIds`）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ConversationList.kt`（子代理显示规则、绘制前过滤、预取信号桥接、手动拖动取消自动定位）
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawer.kt`（原生抽屉与 `Host("conversation_list")` 两处调用传入 `assistantId`）
  - 测试：`app/src/test/java/me/rerere/rikkahub/data/repository/AbsoluteOffsetRefreshPagingSourceTest.kt`、`app/src/test/java/me/rerere/rikkahub/ui/pages/chat/ConversationListVisibilityTest.kt`
- **根因**：
  - **刷新锚点用局部位置当绝对 OFFSET**：抽屉未归类与文件夹分页均为 `enablePlaceholders = false`。Paging 3.5.1 在关闭占位符时 `PagingState.leadingPlaceholderCount` 为 0，`PagingState.anchorPosition` 是相对当前已加载第一页的窗口内局部下标；而 Room 2.8.5 `LimitOffsetPagingSource`（`RoomPagingUtil.getClippedRefreshKey`）直接按 `maxOf(0, anchorPosition - initialLoadSize / 2)` 计算刷新 key，随后 `queryDatabase` 把它当作 Refresh 的 SQL `OFFSET` 起点。当已加载窗口不从第 0 条开始时（例如 `60～99`、局部锚点 `20`），Room 默认算出 `refreshKey = 0` 并重新加载 `0～39`，原可见会话掉出加载窗口，`LazyColumn` 丢失条目锚点而回跳；连续刷新会反复向顶部漂。
  - **触发源是频繁表写入**：`onToolCheckpoint` / `chunk.checkpoint` 经 `checkpointConversation` → `updateTimestamp`（以及保存、标题/配置更新、子代理并发写入）持续修改 `conversationentity` 表，Room 表级 `InvalidationTracker` 不断让分页源失效刷新，因此后台生成越多、子代理越多越容易复现。**逐工具落库与检查点机制保留不动。**
- **更新内容**：
  1. **方案 A：保留关闭占位符，修正抽屉刷新绝对偏移**
     - 仅包装 `getUnfiledConversationsOfAssistantPaging` 与 `getConversationsOfFolderPaging` 两个抽屉分页的 `PagingSource`，不动其他分页与手动分页接口，不修改 Room 生成的 DAO 实现。
     - `enablePlaceholders = false` 时用 `state.pages.firstOrNull()?.itemsBefore`（Room 在 `Page` 上写入的 SQL `offset` 原值）加上局部 `anchorPosition` 得到绝对锚点，再减 `initialLoadSize / 2` 并夹到 `[0, Int.MAX_VALUE]`；`anchorPosition` 为空、`enablePlaceholders = true` 或 `itemsBefore` 为 `COUNT_UNDEFINED`（负数）时回退底层 `delegate.getRefreshKey(state)`。
     - `PagingSource.invalidate()` 为 `final` 不重写，改用双向 `registerInvalidatedCallback`：底层源失效 → 包装层 `invalidate()`（Pager 才会刷新）；包装层被替换/丢弃/失效 → `delegate.invalidate()` 释放 Room 底层源的失效监听协程（幂等，不会死循环）。每次 `pagingSourceFactory` 创建新的包装与底层实例；`load`、`jumpingSupported`、`keyReuseSupported` 原样转发。
  2. **子代理独立行显示规则与分页窗口彻底解耦**
     - 不再依赖已加载分页快照推断父子挂载关系，不再因刷新后加载范围变化（父会话不在新加载窗口里）而让子代理独立行忽隐忽现。
     - `ConversationRepository.observeExistingParentAssistants(parentIds)`：DAO 新增只读查询 `SELECT id, assistant_id FROM conversationentity WHERE id IN (...)`（不读 `nodes` / `config` 大字段，不改 schema），按 500 个 ID 一批分片合并 `Flow`，配合 `distinctUntilChanged`，无关会话写库不会触发重复发射。UI 侧用 `parentAssistantIds: Map<Uuid, Uuid?>` 记录「仍在库（值为父助手 ID）/ 已删除（值为 null）/ 尚未查回（无 key）」。
     - **显示规则（规则 A）**：
       - 普通主会话（无 `parentConversationId`）与当前 `activeMainId` 行始终显示；
       - **父会话在数据库中已删除**（对应值为 `null`）→ 释放出来当普通顶层会话显示，正常参与日期分组与排序；
       - **父会话仍存活且属于当前列表助手**（`parentAssistantId == listAssistantId`，主助手 A 的列表）→ 隐藏独立行，只挂在父会话 `▸ N` 树下。跨文件夹同样跟父走：父在文件夹 F、子在未归类时，未归类不单独冒头，去文件夹 F 展开父树即可见（树下子项由 `getSubConversationSummaries` 按 ID 加载，不受子会话 `folder_id` 限制）；
       - **父会话属于另一个助手**（`parentAssistantId != listAssistantId`，即当前在子代理自己助手 B 的列表里）→ 保留独立行可直接点开，避免助手 B 列表空白；
       - **父状态尚未查回**（map 中尚无该 key）→ 先按已挂载隐藏，避免首帧先冒出独立行再消失；查到父已删除后只一次性释放，后续刷新保持稳定。
     - **绘制前过滤与预取安全**：
       - `filterVisibleConversationItems` 在日期/置顶标题与绘制之前剔除隐藏子代理行，并移除底下没有任何可见会话的 `DateHeader` / `PinnedHeader`，不再留下「空日期标题」或「0 高度但仍占 8dp `spacedBy` 间距」的空槽；`LazyColumn` 改用 `visibleEntries` 的稳定 key（`conversation.id` / 日期 key / `pinned_header`）。
       - 条目绘制只读本帧不可变列表里的 `visibleEntries[index].second`，不在 `LazyColumn` 测量期按旧快照下标回查 `LazyPagingItems.get`。**（修订记录：首版中间包 `drawer-scroll-fix` 曾在条目 lambda 内用旧 `entry.first` 调 `conversations[entry.first]`，测量期快照缩小时 `LazyPagingItems.get` 越界直接抛 `IndexOutOfBoundsException`（如 `Index: 46, Size: 44`）而非返回 null 导致闪退，已在 `drawer-scroll-fix2` 移除该回查并修复。）**
       - 预加载信号统一放到主线程协程桥接里：因隐藏行移出了 `LazyColumn`，若末尾连续隐藏大量子代理，仅看可见行原始下标可能够不到 `prefetchDistance` 而不触发下一页加载。桥接在视口变化时读取一次当前 `itemSnapshotList.size`，所有传给 `conversations[...]` 的下标均以 `coerceIn(0, size - 1)` 卡死且检查与调用之间无挂起点；必要时访问一次已加载尾部（`size - 1`）促使 Append 继续拉取（Paging `HintHandler` 对 append/prepend 只接受更靠边的提示），最后访问当前首可见项原始下标把 `lastAccessHint` 还原到用户真实可见位置。
       - 新增保持：当前主对话的子代理树默认收起（`childrenExpanded` 初值为 `false`，点 `▸ N` 展开查看，嵌套子代理保持折叠）、非当前父会话本地展开态、嵌套子代理层级、`deletedChildConversationIds` 过滤、`conversation_item` / `conversation_empty` / `conversation_list` 自定义 UI 插槽及动作。
  3. **用户手动拖动优先于自动定位**
     - 监听 `listState.interactionSource.interactions` 中的 `DragInteraction.Start`（区分用户拖动与程序滚动），用户一旦拖动立即置 `hasUserDragged = true`（按 `current.id` 记忆，切换会话后重置）。
     - 自动定位 `LaunchedEffect` 以 `hasScrolledToCurrent || hasUserDragged` 为闸门，仅在未拖动且未定位过时按过滤后可见列表下标执行一次；`hasUserDragged` 变化会取消该协程，进行中的 `scrollToItem` 一并中止，不再抢用户滚动。
  4. **排序增加唯一兜底 `id DESC`**
     - `getUnfiledConversationsOfAssistantPaging` 与 `getConversationsOfFolderPaging` 的 `ORDER BY` 末尾追加 `id DESC`：同置顶状态且时间戳相同（并发子代理、导入记录等）时顺序确定，避免分页顺序不稳。属防御性优化，其他非抽屉查询未改。
- **不变项**：不改 Room schema（仍为 `version = 31`，新增/调整的均只是只读查询 SQL）、不改对话数据结构与 `ConversationConfig`、不削弱工具逐工具落库与 `updateTimestamp` 更新、不打开占位符、不调大 `PAGE_SIZE` / `INITIAL_LOAD_SIZE`、不删日期分组与 `animateItem()`、不改子代理权限与树状展示功能、不改 ProGuard 规则与自定义 UI 插槽接口、无新增设置字段。
- **验证**：`AbsoluteOffsetRefreshPagingSourceTest`（8 个）与 `ConversationListVisibilityTest`（8 个）共 16 个新增单元测试全部通过；同轮另跑 `ConversationSessionTest`（16 个）与 `ContinueGenerationTest`（6 个）共 38 个测试全部通过（`fix2` 修改后复跑新增 16 个测试通过）；`:app:assembleRelease` 完整构建（含 R8 与 `lintVitalRelease`）通过；APK ZIP 完整性与 `apksigner` 验签通过，证书指纹与历史包一致。**未做 `fix2` 的真机安装后的最终滑动验收，安装前建议备份重要聊天记录。**

## 安装包与校验

> 本安装包包含上文列出的 v1.3.4 全部改动，取代开发过程中的各个本地中间修订包（`tool-tail-continue`、`plugin-list-layout`、`workspace-link-preview`、`drawer-scroll-fix` 等中间包仅作本地留档，请勿用于正式发布；抽屉修复请认准包含 `drawer-scroll-fix2` 内容、已做越界修复的版本）。

- **版本**：`versionName = 1.3.4`，`versionCode = 197`，ABI `arm64-v8a`，包名 `me.rerere.rikkahub.rikkanon`
- **文件名**：`Rikkanon_v1.3.4_Release_arm64-v8a.apk`
- **GitHub 下载地址**：`https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.4/Rikkanon_v1.3.4_Release_arm64-v8a.apk`（同时附带同名 `.sha256` 文件）
- **大小**：`21,074,557` bytes（约 `21.07 MB`）
- **SHA-256**：`05542bee55beda1ed2feade8aefdf1a35e0a8f25f645476e791871c7b00f5d09`
- **签名**：与 v1.3.1～v1.3.3 一致的签名证书，可覆盖安装
- **验证状态**：抽屉修复新增 `AbsoluteOffsetRefreshPagingSourceTest`（8 个）与 `ConversationListVisibilityTest`（8 个）单元测试通过（另跑 `ConversationSessionTest` 16 个、`ContinueGenerationTest` 6 个通过）；`WorkspaceLinkPathsTest`（11 个）与 `WorkspaceHtmlInlinerTest`（6 个）等专项测试结论见对应条目；本包 `:app:assembleRelease` 完整构建（含 R8 与 `lintVitalRelease`）通过，APK ZIP 完整性与 `apksigner` 签名验证通过。该包在真机上已做初步使用验证暂无异常；其余大量新功能仍建议升级前备份重要聊天记录。
