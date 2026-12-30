# Rikkanon 功能与架构说明文档（基于 RikkaHub 二开）

> **当前版本**：`v1.3.4`（在 v1.3.3 基础上升级上下文压缩与请求边界冻结、修复左侧抽屉历史滚动回跳、增强子代理协作与插件容错、升级中文搜索与工作区文件预览；**仍然未经充分测试，请谨慎更新**）  
> **应用包名**：`me.rerere.rikkahub.rikkanon`（与原版 `me.rerere.rikkahub` 独立共存，互不覆盖）

本文档介绍 **Rikkanon** 相对上游的主要二开模块设计与版本记录，包括 **界面自定义（主题美化）底座**、**高自由度 JS 插件系统**、**高级提示词模式与世界书**、**多代理分模块出站与沙盒透明出网**、**工作区持久化多终端**、**子代理（Sub-Agent）协作与主从跟随 UI**，以及 **生成控制、消息编辑器、密钥代名词脱敏与渠道继承**。

| 专项文档 | 内容定位 |
|---|---|
| [**`CUSTOM_UI_DOCS.md`**](CUSTOM_UI_DOCS.md) | 界面自定义（`.ui.js`）语法说明、R8 反射注意事项与宿主字段/控件速查字典 |
| [**`PLUGIN_API_DOC.md`**](PLUGIN_API_DOC.md) | JS 插件开发接口文档（工具、Hook、流处理、服务同步、UI 挂载、`rikka.java`/`host`/`hook`） |
| [**`PLUGIN_DESIGN.md`**](PLUGIN_DESIGN.md) | 插件系统运行时、权限模型与原生桥架构说明 |
| [**`ADVANCED_PROMPT_DOCS.md`**](ADVANCED_PROMPT_DOCS.md) | 高级提示词组装、JSON 显式缓存编排、世界书引擎与深度正则说明 |
| [**`CRASH_GUARD_DOCS.md`**](CRASH_GUARD_DOCS.md) | 防崩溃逃生出口、LaTeX 渲染防线与 adb 诊断模式的完整说明与代码索引 |

> [!WARNING]
> ### ⚠️ 稳定性与插件安全声明（必读）
> 1. **版本状态与主题美化模块局限**：
>    - 当前 `v1.3.4` 主要升级了上下文压缩与自动压缩（请求边界冻结、可选摘要编辑工具改写）、修复抽屉历史会话滚动回跳，并带来工具逐个落库、最小 fork、中文精确搜索、插件容错隔离与工作区 Markdown 预览等改进。**本版本更新暂时未经充分测试（个人日常自用向），请谨慎更新，升级前务必先备份聊天记录与配置数据**。
>    - `v1.3.1` 集中修复了 `v1.3.0` 中的多个重大 Bug（长文本渲染 OOM、多助手切换后后台唤醒导致主代理消失错位、子代理并发槽位泄漏、编辑器获焦回顶与 Release 状态恢复崩溃等），相比 `v1.3.0` 稳定性明显提升。
>    - 新增的「界面自定义（主题美化）」功能**目前不太稳定、也不太好用**（默认关闭）。出于个人偏好，宿主仅添加了偏底层的渲染、插槽与反射底座，未做傻瓜式模板封装；若想彻底改造界面外观，需要手写代码覆盖大量插槽与二级页面，并不灵活省事，仅在自由度上相对宽松一些。
> 2. **插件系统安全声明**：
>    - **请务必了解所安装插件的全部源代码及具体作用**：请仅导入和启用你自己编写、或已完整审阅全部源码并明确知晓其行为逻辑的插件。
>    - **App 层面无任何针对插件的额外限制**：出于个人需求，Rikkanon 在应用层面对插件完全开放底层控制权。插件声明对应权限后即可读写对话、修改全局设置与预设、拦截改写 HTTP 请求与流式响应、发起网络请求以及操控工作区终端与子代理；声明 `native` / `hook` 权限后还可通过 `rikka.java` / `rikka.host` / `rikka.hook` 调用宿主与系统任意代码、Hook 任意方法，请使用者自行对所加载的插件代码负责。

---

## 一、 核心功能模块

### 模块 1：界面自定义（UI 代码）底座（实验性，`ENGINE_VERSION = 14`）

> 详细接口与宿主字段字典请参阅 [**`CUSTOM_UI_DOCS.md`**](CUSTOM_UI_DOCS.md)。

**设计取向与局限**：
通过内置独立 QuickJS 运行 `.ui.js` 脚本拼装 Compose 节点。出于个人习惯，**宿主只负责提供底层底座能力，不内置高封装度的换肤开关**——关闭总开关时保持原版逻辑不变，开启后未覆盖的部分仍走原版；但这也意味着**如果想彻底改变客户端整体观感，必须自行编写较多代码逐一接管各处插槽乃至重写二级页面，操作繁琐、不够灵活方便，且复杂自定义下仍可能遇到兼容性或稳定性问题**（启动异常时可通过 `SafeModeActivity` 安全模式关闭）。

#### 主要底座能力：
1. **全局外观与共用组件样式（`ui.style`）**：
   - 支持 `ui.theme`（种子色与 48 个颜色槽位）、`color.*`（Oklab 颜色运算）、`ui.font`（自定义字体与 30 级文字样式）、`ui.shapes`（圆角与 `cut` 斜切角）、`ui.motion`、`ui.typography`（聊天正文排版与引号/斜体染色）、`ui.transition`、`ui.page`（单页背景/前景/配色/整页替换）及 `ui.overlay`（顶层前景层）；
   - `ui.style` 支持调整顶栏、返回键、设置卡片组（含 `spacing` 分段）、底部弹窗（`bottom_sheet`）、分页切换条（`pager_tab`）、连接式按钮组（`connected_button`）、开关（`switch`）、附件方块（`attachment_tile`）、思考框、代码块等共用组件属性。
2. **插槽替换与聊天页骨架重排**：
   - `ui.slot` 支持静态节点树与动态渲染函数 `(data, ctx) => Node | null`，覆盖聊天顶栏、输入栏、`+` 扩展面板（`chat.more`）、抽屉及消息部件（含前置思考 `reasoning_block`、正文与中途工具穿插 `markdown_body`、全量时间序部件 `message_parts`）；
   - `chat.layout` 允许调整聊天页顶栏、消息列表、输入栏与抽屉的位置关系。
3. **动态效果、手势与页面重写底座**：
   - 支持基础关键帧动画 `animate`、按压 `press`、震动 `haptic`、滑动 `swipe`+`onSwipe`、缩放 `zoom`、AGSL 着色器 `Shader` 与 `Video` 节点（针对切角与不对称圆角容器补充了 `uiSafeClip` 绘制裁剪，避免超长消息卡片触发路径交集精度问题导致底部按钮失灵）；
   - 提供懒加载列表 `LazyColumn` / `LazyRow`、反射调用宿主界面函数的 `Compose(...)` 与原生视图 `NativeView(...)`，配合 `host.get`、`ctx.watch` 与基于 `-java-parameters` 的 `java.copy(obj, patch)` 读写宿主数据；编辑页支持通过内置 `acorn` 反向修改源码中的简单字面量。

---

### 模块 2：高自由度 JS 插件系统（`:plugin`）

> 详细开发接口与设计说明请参阅 [**`PLUGIN_API_DOC.md`**](PLUGIN_API_DOC.md) 与 [**`PLUGIN_DESIGN.md`**](PLUGIN_DESIGN.md)。

1. **运行时与权限机制**：每个已启用插件运行在独立常驻 QuickJS（ES2020 ES Module）实例中；采用 `manifest.json` 显式权限校验、详情页单项能力开关、热重载以及显式报错机制（禁止插件经 `rikka.files` 修改自身 `manifest.json`，并将纯 UI 挂载刷新与后台服务同步分离）。
2. **工具注册与挂起提问**：`rikka.registerTool` 支持动态 `parameters(ctx)` / `systemPrompt(ctx)`、`display` 多媒体或正文气泡渲染、`endTurn`、`ctx.progress` 进度更新，以及执行中途提问 `await ctx.askUser`（等待用户回答期间暂停调用超时计时）。
3. **分层请求/响应改写与网络接口**：提供 `chat.history`、`preset.beforeAssemble`、`lorebook.activated`、`prompt.assembled`、`messages.beforeSend`、`params.beforeSend`、`onStream` 与 `intercept` 原始 HTTP/SSE 拦截（支持单次请求指定 `proxy`）；支持流式/二进制 `rikka.fetch` 与 `rikka.ws` WebSocket。
4. **资源与底层服务流式同步**：支持 `registerSkill` / `registerLorebook` / `registerQuickMessage` 及 `registerProvider` / `registerTTS` / `registerASR` / `registerSearch` / `registerMediaGen` 自动同步至可用列表，支持 `async function*` 流式输出与实时 PCM 语音流。
5. **UI 挂载与原生层接口**：支持宿主多处挂载点、双向绑定 `form` 表单、`rikka.ui.update` 局部更新与自适应高度主题色 WebView 面板；声明 `native` / `hook` 权限后可按需使用 `rikka.java`、`rikka.host` 与 `rikka.hook`（基于 Pine，受 Android 版本/ROM 兼容性限制）。
6. **插件管理列表上下分区**：宿主「插件」页每个已安装项改为上方完整展示名称、版本与运行状态、ID，下方独立控制栏左侧放带文字的「上移 / 下移」、右侧放开关，避免右侧两个箭头按钮加一个开关把中间文字挤成窄条；仍保留整行点击进详情和 `card_group.item` 界面自定义插槽。

---

### 模块 3：高级提示词模式（预设组装、JSON 显式缓存、世界书与深度正则）

> 详细说明请参阅 [**`ADVANCED_PROMPT_DOCS.md`**](ADVANCED_PROMPT_DOCS.md)。

1. **平权预设轨道与双保存防误触**：提供模块总开关、预设独立开关、双保存防误触与上次打开预设记忆；内置 6 个 `📌` 模块（`World Info (before)`、`Char Description`、`记忆`、`工作区提示词`、`World Info (after)`、`Chat History`），对齐酒馆 `相对` / `聊天中 @D` / `附着到已有消息 @D` 位置，支持导入酒馆预设 JSON 及单块「按预设发送工具调用」开关。
2. **常规思维链回传 ⇄ 原生 JSON 模式**：常规模式支持 `系统 / 用户 / AI / ？` 角色与正文/思维链编辑；JSON 模式双向互通并原样并入底层 API 消息数组（如配置 `cache_control` 缓存字段），同时隔离预设合成块与真实对话历史的合并及缓存断点统计边界。
3. **世界书引擎与深度正则**：支持常驻蓝灯、条件绿灯（正则、4 种次要逻辑、递归控制）、三档绿灯缓存策略（默认 `STICKY_LOCKED_POSITION` 固定首次 `@D` 注入位置）、6 种注入位置（含 `{{outlet::名称}}` 锚点）与链式哈希增量扫描；正则支持发出/显示/正文三阶段、`用户 / 助手 / 世界书` 范围与最小/最大深度过滤。

---

### 模块 4：多代理节点管理、分模块出站与本地沙盒透明出网

1. **代理管理与测速**：在「网络 -> 代理」中支持保存多个 `HTTP` / `HTTPS` / `SOCKS5` 代理节点，支持粘贴 URI 或四段式 `host:port:user:pass` 解析及连接延迟测试。
2. **分模块独立出站**：支持为 **LLM 本体与常规请求**、**工作区（本地沙盒）**、**MCP 服务** 分别指定不同代理或直连，同步覆盖 `McpManager`、`TTSManager`、WebDAV/S3 备份与 Rootfs 下载。
3. **本地沙盒 libc 层透明出网**：不向沙盒注入 `HTTP_PROXY` / `ALL_PROXY` 环境变量，通过预加载库在 libc 层接管域名解析与外网 TCP 连接，经宿主回环桥执行远端 DoH 解析（消除本机 TUN Fake-IP 干扰）并转发至工作区代理，支持已开终端热切换。

---

### 模块 5：工作区持久化交互式多终端（`workspace_terminal`）与沙箱兼容补丁

1. **共享持久化终端池**：支持本地沙盒与远程 SSH 工作区，主对话、子代理与终端 UI 共用同一终端池；支持多命名终端、`#id` 操控、`exit`/`Ctrl+D` 自动关页及 `kill`/`kill_all`。
2. **进程树状态检测与双视图输出**：检测顶层交互式 Shell 与前台活跃子进程，命令回到提示符后及时返回增量输出（`incrementalOutput`）与 40 行屏幕快照（`screenSnapshot`）。
3. **工具「启用/审批」分离与沙箱兼容补丁**：5 项工作区工具支持分别控制启用与审批；本地沙盒内置共享内存挂载、不可读系统状态节点兜底、Node.js 网卡枚举兼容、`apt`/`dpkg` 防锁死、轻量服务脚本及常用环境变量补丁。
4. **非阻塞写入与超时保护（`v1.3.2`）**：PTY 输入改用非阻塞写入并置于 IO 线程（`ByteQueue.tryWrite` / `TerminalSession.writeNonBlocking`），子进程停止读 stdin 时返回 `status: "input_not_accepted"`，不再阻塞主线程或挂死工具调用；关标签、初始化模拟器、创建会话统一设 3 秒超时，终端创建锁设 5 秒超时；`kill` / `kill_all` 先在 IO 线程杀掉进程再更新界面。

---

### 模块 6：子代理（Sub-Agent）多助手协作与主从跟随 UI

1. **多助手绑定与职责注入**：支持勾选绑定多个助手作为子代理（各自独立模型、提示词、思考强度、MCP 与 Skills），助手多行标签直接作为职责说明注入派发工具定义。
2. **独立工具开关与双轨审批**：支持配置子代理单轮步数上限与可用工具，并对每个已开启工具分别提供 **`[用户]`** 与 **`[主代理]`**（`conversation_approve`）审批开关。
3. **分级控制、按步读取/JSON 兜底、分支克隆隔离与主从 UI**：支持 0~4 级控制权限、并发上限（主代理派发或追问超限时直接返回 `status: "rejected"`；界面直接发送与审批恢复由限流池排队，动态调高并发即时 FIFO 唤醒）、全中断态通知唤醒、`sub_1` 局部编号路由、父子映射单调合并与数据库轻量反查；`conversation_read` 按固定「步」编号分页读取子代理（默认最后 5 步，支持负数 `offset` 与 `prev_offset`/`next_offset`），调用立即返回且免截断；`conversation_read_json` 支持按行/负行号/`json_path`/`query` 翻页读取底层存储；聊天页顶栏提供终端与子代理紧凑胶囊及 `LazyColumn` 懒加载实时窥屏面板（空闲子代理仅查轻量摘要、不常驻完整消息树），左侧抽屉支持树状缩进挂载。
4. **非阻塞停止、插话、等待与有界删除（`v1.3.2`）**：`conversation_send` / `conversation_approve` 在 `wait=true` 时需显式传入 `timeout_sec`，到点自动转后台通知；向运行中子代理插话立即返回（`delivery: "queued"`），待审批阻塞返回 `delivery: "blocked_by_approval"`；`stopGeneration`、`conversation_stop` 与 `interrupt=true` 发出取消信号后立即返回并移至后台收尾（提供 `stopGenerationAndWait`）；`conversation_delete` 最多等待 5 秒确认停止，超时返回 `status: "not_deleted"` 且不删库；补充工具 `conversation_wait` 支持按时长、步数或 `return_on_first` 等待子代理。
5. **后台完成通知精简与重点标记（`conversation_report`）**：后台完成通知与同步返回统一汇总状态、本轮工具调用总数、本轮最后 3 段正文、重点标记（`conversation_report`）及经 `workspace_write_file` / `workspace_edit_file` 修改的文件清单（最多列 30 个），待主代理审批工具完整列出。
6. **复制自己为子代理（`fork_context`，`v1.3.2`）**：助手「子代理管理 → 操作权限」提供 **「允许把自己作为子代理派发」** 开关（`subAgentAllowSelfFork`，默认关）；支持在 `conversation_send` 中传 `fork_context: "task" | "full"` 克隆当前会话上下文为 `[Fork]` 分身（深拷贝当前分支与附件，跳过重复记忆整理，且不向子代理会话注入子代理控制工具提示）。
7. **统一状态判据与面板分区折叠（`v1.3.3`）**：顶栏面板、抽屉与主代理总览共用 `ChatService.subAgentState()` / `subAgentTreeState()` 的三值判据（`Active` / `Failed` / `Done`，含一层后代 rollup），并补齐 `interrupted_by_agent`（主代理主动停止）与 `incomplete`（步数用尽）两个此前没有的状态。面板默认只列 Active + Failed，已正常结束的折进 `空闲 / 已结束 (N)`；嵌套子代理按父分组、默认折叠（`▸ N`），展开后紧跟父卡片；折叠状态持久化在 `Settings` 中。详细改动见第三章 `v1.3.3` 第 4 条。

---

### 模块 7：生成链路控制、消息编辑器、密钥脱敏与渠道继承

1. **多工具并发与免暂停插话（Steer）**：同轮多工具并发执行；连续工具调用期间可直接发送消息插话并在下一轮并入上下文。
2. **单步增量落库与异常中断收尾**：工具步骤边界通过 `checkpointConversation` 单事务增量更新尾部节点；中断或冷启动恢复时仅对末尾未完成工具补写状态或剥离残缺碎片（避免整条已完成前置步骤的消息被连带删除），并对超 2MB 消息节点提供 256K 分片读取兜底。
3. **双层 Roll 与双模式消息编辑器**：支持单工具参数/结果修改重跑与从此步 Roll；整条助手消息提供可视化部件模式与原始 JSON 源码模式编辑（全面基于新版 `TextFieldState` + 独立滚动区 + 稳定块 Key，避免点击下方文本编辑时跳回顶部）。
4. **密钥代名词双模式（仅执行时替换 / 全局替换）与熔断脱敏（`SecretKeySanitizer` / `WorkspaceSecretFileGuard`）**：单条密钥支持切换 **「仅执行时替换」**（默认，写/改文件保留代名词原样不落真值；仅替换执行工具调用入参本身而不改写磁盘脚本，命令执行后增量将刚变动文件中的真值洗回代名词；若执行命令拉取的文件含有未在本次工具入参中传入的已启用代名词，无论是否报错均在原输出末尾追加说明）与 **「全局替换」**（写文件与执行工具均直接替换为真值，内部子代理通信 `conversation_*`、记忆 `memory_*` 与剪贴板等仍严禁展开）；出站逐字段解包 JSON 脱敏，静默还原常规回显，将私有域名与核心串同步纳入全编码指纹库，结合四相位容错 `base64`、双相位 `hex`、`gzip`/zlib 解压、转义、`rev` 反转的双层递归解码归一化及 `od`/`xxd`/`hexdump`/拆字符/滑窗检测，一旦命中探测直接将整段输出（含同载荷附属通道）置空熔断并附零泄密格式诊断，配合 `ask_key` 工具支持聊天内点选或新建代名词。
5. **提供商重写父子继承、Markdown 盒模型与模型批量删除**：模型的 `providerOverwrite` 留空字段（`名称`、`API Key`、`API Base Url`、API 路径、Vertex 服务账号等）实时回退读取父渠道配置（跨协议自动适配 `/v1` ⇄ `/v1beta` 后缀），并同步继承父渠道的 `customHeaders` 与 `balanceOption`；消息 Markdown 中带 `padding` / `border` / `border-radius` / `background` 的 `<div style>` 支持渲染为整块圆角边框容器；渠道模型页长按右侧 `⋮` 进入多选批量删除；会话配置实时跟随所属助手设定。
6. **单块超长上下文与密集换行渲染性能加固**：移除正文气泡、代码块与思考链双层嵌套 `animateContentSize` 弹簧重排；流式输出按当前消息长度自适应节流（`< 8K` 字保持原生 60/120Hz 零人为节流、`>= 8K` / `>= 24K` 字逐步 60/30fps）并改用零回溯 `<think>` 扫描；思考块预览态仅截取末尾窗口渲染、倒序无分配提取思考小标题并下沉耗时计时读取；`MarkdownDocument` 提升跨过 `SelectionContainer` 切换并配字符权重 LRU 缓存与超长异步首帧；超长 Markdown 分片解析降 Jsoup 峰值、连续纯文本块/列表项分组为 `AnnotatedString` 削减 90%+ `LayoutNode`，并为超长单块、代码块（单 `Text` 行号列）、表格与 Diff 提供分段展开保护。
7. **工具尾部空输入一键继续（发送键「继续」模式）**：非生成中、输入为空（文字 `isBlank` 且无附件）、非编辑态，且当前最后一个 part 是已产生真实输出的 `Tool` 且没有 `Pending` 审批时，原本灰掉的发送键点亮为播放图标；点击直接把现有 `currentMessages` 交给 `handleMessageComplete()` 续跑，不追加 USER 消息、不改写已有 parts、不新建分支或塞假正文/思考，也不调用 `finishInterruptedPendingTools()`。输入非空仍走原发送/插话/编辑；生成中空输入仍是中断；`onSendClick`、键盘 IME 和 Custom UI `"send"` 动作均保持纯发送语义。

---

## 二、 构建说明

- **环境要求**：OpenJDK 21、Android Compile SDK 37
- **构建命令**：
  ```bash
  ./gradlew assembleDebug    # 构建 Debug 包
  ./gradlew assembleRelease  # 构建 Release 包
  ./gradlew test             # 运行 JVM 单元测试
  ```

---

## 三、 版本更新记录 (Changelog)

### v1.3.4（抽屉历史滚动与稳定性修复、进程并发卡死与通知丢失修复、增量落库与 fork 减负、压缩请求边界冻结与可选摘要编辑、中文精确搜索与分组、插件容错与补充小功能；基于 `v1.3.3`）
> **提示**：本节记录 `v1.3.4` 相对远端 `master`（`5c5140b`）之后的真实改动。本版以修 bug、稳定性与性能优化为主。**不改动对话数据结构、不改动 Room schema（仍为 `version = 31`）**；新增的设置字段均带默认值，无需迁移。完整文件清单另见 [`RELEASE_NOTES_v1.3.4.md`](RELEASE_NOTES_v1.3.4.md)。

1. **左侧抽屉历史会话滚动与显示修复**
   - 修复往下翻历史时因后台写库触发分页刷新、列表反复跳回前面难以翻到底的问题（修正不开占位符时的刷新位置计算，保留关闭占位设置）。子代理是否单独显示改为按数据库真实父子归属判断：父会话真被删除才放出来当普通会话；父还在且同属当前列表助手就只挂在父会话 `▸ N` 树下（跨文件夹去父树下看）；在子代理自己助手 B 的列表里正常显示，不再随分页加载范围忽隐忽现。同时当前主对话的子代理树默认收起（点 `▸ N` 展开），清理空日期标题与空占位间距，补预加载保护防止末尾全是隐藏子代理时翻不动；手动拖动列表后不再被自动定位抢走滚动；同时间戳排序增加 `id DESC` 唯一兜底。
   - **相关代码**：`data/repository/AbsoluteOffsetRefreshPagingSource.kt`（新增）、`ui/pages/chat/ConversationListVisibility.kt`（新增）、`data/repository/ConversationRepository.kt`、`data/db/dao/ConversationDAO.kt`、`ui/pages/chat/ConversationList.kt`、`ui/pages/chat/ChatDrawer.kt`；测试 `AbsoluteOffsetRefreshPagingSourceTest.kt`、`ConversationListVisibilityTest.kt`。
2. **修复终端 fork 与命令并发卡死**
   - 新增全局子进程创建锁（`ProcessStartLock`），把终端 JNI 创建伪终端与普通 `ProcessBuilder.start()` 串行化，修掉并行新建终端和运行 shell / 写文件工具时偶发相互卡死、stdin 写不进去的问题。
   - **相关代码**：`workspace/src/main/java/me/rerere/workspace/ProcessStartLock.kt`（新增）、`ProotShellRunner.kt`、`WorkspaceShellRunner.kt`、`terminal/src/main/java/com/termux/terminal/LocalPtyTransport.java`、`terminal/build.gradle.kts`。
3. **修复后台子代理完成通知丢失**
   - 主对话不在前台或未驻留内存时，改为先把主对话加载回内存、再取走待发完成报告并发送（取走与发送之间不再被慢速读库插入挂起点）。避免新完成的子代理取消旧通知任务时把已取出的通知文本一起丢掉（之前多只收到最后一条）。
   - **相关代码**：`service/ChatService.kt`（`scheduleParentSubAgentNotification` 顺序调整与去挂起点）。
4. **长对话落库、fork 与内存性能优化**
   - 会话保存改为增量落库（只重写脏尾部节点、32 个一批序列化，全文索引只重算脏节点）；打开会话时的冷启动恢复与实体构造移出主线程，检查点写回加「节点已变就不覆盖」保险。普通「创建分支」移到 IO 线程、克隆子代理直接搬数据库行不解析正文、fork 产物不再建常驻 session，修复抽屉查看子代理页造成的引用计数泄漏，历史预览搜索加 250ms 防抖。
   - **相关代码**：`data/repository/ConversationRepository.kt`、`data/db/dao/MessageNodeDAO.kt` / `ConversationDAO.kt`、`data/db/fts/MessageFtsManager.kt`、`data/model/Conversation.kt`、`service/ConversationSession.kt`（`persistedNodes`）、`service/ChatService.kt`（`forkMinimalFromCheckpoint` / `cloneChildConversation` / `persistForkConversation` 等）、`ui/pages/chat/`（`ConversationList.kt`、`ChatList.kt`、`ChatPage.kt`、`ChatVM.kt`）、`ai/src/main/java/me/rerere/ai/ui/Message.kt`。
5. **子代理设置页清理与 OCR 预设修复**
   - 嵌套子代理设置页去掉重复的自动压缩卡片、隐藏对子代理实际不生效的「操作审批」开关组，面板标题改为「对嵌套子代理的控制权限」。修复任务提示词默认预设第一次创建时漏补 `📌 任务内容` 标记块，导致全新安装首次改设置把整份设置重建一遍的问题。
   - **相关代码**：`ui/pages/assistant/detail/AssistantSubAgentPage.kt`、`data/model/TaskPrompt.kt`（`TaskPromptDefaults.defaultSet`）。
6. **插件容错与注销残留清理**
   - 生成链路上的插件 Hook（消息/预设/参数/流式/工具前后/审批/正则/宏/HTTP 拦截等）出错时只跳过该插件、不打断整轮对话，错误记入插件错误列表并在聊天页提示（同插件同 Hook 10 秒内只记一次；用户主动选择的插件工具、渠道、面板、`rikka.expose` 仍明确报错）。插件运行时崩溃立即从所有 Hook 链摘除并释放 QuickJS，不自动重启。注销注册后及时停止进行中的 `onStream` / `intercept` 会话回调、先按 tag 全清再重排定时任务、删除非活跃插件的 Skill 目录。
   - **相关代码**：`data/plugin/PluginBridge.kt`、`plugin/.../host/PluginHost.kt`、`plugin/.../runtime/PluginRuntime.kt`、`plugin/.../http/PluginInterceptor.kt`、`data/plugin/PluginScheduleManager.kt`、`data/skills/SkillManager.kt`、`ui/pages/chat/ChatPage.kt`；测试 `PluginInterceptTest.kt`。
7. **上下文压缩机制调整（基于 v1.3.3）**
   - 压缩改为「到请求边界冻结」：生成中的会话也可排队压缩，当前工具步跑完、发下一请求前冻结执行（压缩期间不发上游请求），压完换最新列表继续；正常结束/异常有收尾兜底，被手动停止时排队请求返回失败。自动压缩检查挪到每个请求边界（工具把上下文撑大不用等下一轮），压缩时状态栏显示「正在压缩…」。文档式新增可选开关「允许用编辑工具改写摘要」（`compressAllowEditSummary`，默认关）：在上一份摘要基础上用 `write` / `edit` / `delete_compression_document` 增删改文档，开启编辑且已有旧摘要时数量与字数约束留空（仅保留工具调用次数上限），未改部分原样保留。默认文档式措辞「压缩」改为「总结」（已安装预设不自动改写）；token 上限输入框下方实时显示 K / M 换算提示。
   - **相关代码**：`service/ChatService.kt`（`runCompressionGate`、`executeCompression`、`isCompressedRangeIntact` 等）、`data/ai/GenerationLoop.kt`（`beforeRequest`）、`data/ai/CompressionDocuments.kt`（新增）、`data/datastore/Settings.kt` / `PreferencesStore.kt` / `SettingsFields.kt`（`compressAllowEditSummary`）、`data/model/TaskPrompt.kt`（默认「总结」措辞）、`ui/pages/setting/CompressSettingsCard.kt`、`ui/components/ai/AutoCompressSettingsCard.kt`、`ui/components/ui/IntSettingItem.kt`、`ui/pages/chat/ChatVM.kt`；测试 `CompressionDocumentsTest.kt`、`CompressedRangeTest.kt`。
8. **中文精确搜索与结果按会话汇总**
   - 中文片段改为顺序紧挨的短语精确匹配（修复夹字/乱序误命中、句子带标点零结果的问题），标点与空白切段后段间 `AND`；英文数字继续走拼音与前缀，索引与分词器未动不用重建。搜索结果第一层按会话汇总命中数（最多 30 个会话），点进会话看具体命中（最多 50 条）并支持在该会话内继续搜索。
   - **相关代码**：`data/db/fts/MessageFtsManager.kt`、`data/repository/ConversationRepository.kt`、`ui/pages/search/SearchVM.kt`、`SearchPage.kt`、`res/values*/strings.xml`；测试 `FtsMatchQueryTest.kt`。
9. **HTTP 拦截注册级 `match` 预过滤（宿主先判断，不进 QuickJS）**
   - `rikka.intercept(fn, { match: { method, url, task } })` 支持注册级匹配：宿主在构造 payload、读 body、序列化和进入 QuickJS **之前**判断；不匹配的请求这个插件完全不参与，所有 intercept 都不匹配时直接放行，连会话都不建。
   - `method`（字符串或非空字符串数组，不区分大小写）、`url`（正则元字符按字面转义后按 `*` 通配任意字符，整体不区分大小写）、`task`（字符串或数组，对应 `ctx.task`）均可选，写了就都要满足（AND）；按「轮到该插件时的请求」判断（前面插件改过 URL/method 按改后算）；未知键或非法类型在注册时报错；没写 `match` 保持旧行为。匹配上的请求 body 仍送 JS（流式/句柄读取属于后续另一个 API 改动）。
   - **相关代码**：`plugin/src/main/java/me/rerere/plugin/runtime/Bootstrap.kt`、`plugin/src/main/java/me/rerere/plugin/http/PluginInterceptor.kt`（`interceptMatches`、`interceptGlobRegex`）；测试 `plugin/src/test/java/me/rerere/plugin/PluginInterceptTest.kt`。
10. **插件管理列表上下分区布局**
   - 不再向 `trailingContent` 横塞上移/下移图标按钮和开关（避免约 148dp 尾栏挤掉名称与 ID 宽度）。上方文字区完整展示名称（`titleMedium` 最多 2 行）、`版本 · 运行状态`（异常用 `error` 色）与单行省略 ID；下方独立控制栏左侧放带图标文字的 `TextButton`「上移」「下移」（首末禁用与原 `swapPriority` 不变），右侧放原 `UISwitch`（持久化与错误处理不变）。
   - 按钮圆角通过 `uiButtonShape()` 跟随 `ui.style("button")` / `ui.shapes`；保留整行点击进详情、`CardGroup.item` 与 `card_group.item` 插槽包装。
   - **相关代码**：`ui/pages/extensions/plugin/PluginsPage.kt`（仅已安装列表项布局与 import）。
11. **顺带新增的三个小功能**
   - ① **从摘要创建分支（最小 fork）**：长按消息菜单新增，只保留「最后一份压缩摘要 .. 目标消息」的当前分支（不留历史分支版本、不克隆子代理、不带旧子代理映射），成本只跟尾部长度有关，原「创建分支」完全不变；② **工具尾部一键继续**：工具跑完停在最后一个 part 且无待审批、非生成中且输入为空时，发送键变成播放图标，直接把当前上下文交给生成循环续跑，不追加 USER 消息、不改已有 parts（键盘回车、`onSendClick` 和 Custom UI `"send"` 语义不变）；③ **Markdown 工作区文件/图片多格式直开**：支持 `sandbox:` 变体、`file:`、Rootfs 绝对路径、相对 `workspaceCwd` 路径与反斜杠/百分号中文空格编码；图片本地直读或 SSH 按内容哈希缓存显示，点链接在应用内直接看图片、预览 HTML（自动内联本地图片/CSS/经典 JS 并可切源码）或看代码文本，其余走系统打开（失败回退分享），打不开时静默回退不弹 Toast，不改任何提示词。
   - **相关代码**：最小 fork：`service/ChatService.kt`（`forkMinimalFromCheckpoint`）、`ui/components/message/ChatMessageActions.kt` / `ChatMessage.kt`、`ui/pages/chat/`（`ChatList.kt`、`ChatPage.kt`、`ChatVM.kt`）、`res/values*/strings.xml`；工具尾继续：`service/ContinueGeneration.kt`（新增 `canContinueGenerationFromToolTail`）、`ChatService.kt`（`continueGeneration`）、`ChatVM.kt`、`ChatPage.kt`、`ui/components/ai/ChatInput.kt`、`res/values*/strings.xml`、测试 `ContinueGenerationTest.kt`；Markdown 工作区直开：`ui/components/richtext/WorkspaceLinkPaths.kt` / `WorkspaceHtmlInliner.kt` / `WorkspaceLinkSupport.kt`（均新增）、`Markdown.kt`、`ui/context/LocalWorkspace.kt`、`ChatList.kt`、`ChatMessage.kt`、`app/build.gradle.kts`、测试 `WorkspaceLinkPathsTest.kt` / `WorkspaceHtmlInlinerTest.kt`。
### v1.3.3（子代理嵌套协作、状态判据统一、压缩与任务预设初版、终端 PTY 与稳定性改造）
> **说明**：本版本主要支持了子代理嵌套派发能力（支持主代理、子代理与嵌套子代理（三层级）），重构了子代理状态机模型，统一了前后端状态判据，优化了顶栏面板与抽屉列表的分区折叠，并规范了公式渲染策略。

#### 1. 子代理嵌套派发（支持主代理、子代理与嵌套子代理（三层级））
- **按需授权机制**：
  - 主代理助手新增 `subAgentNestingIds` 权限字段。主代理可在助手设置中显式授权特定子代理拥有再派发子代理的权限；未授权子代理及第三层子代理不挂载控制工具，保证层级上限控制在主代理、子代理与嵌套子代理（三层级）。
  - 嵌套子代理权限隔离：嵌套子代理仅保留工作区及执行工具，`fork_context` 能力仅在顶层主对话中生效。
- **寻址与上下文隔离**：
  - 采用多级编号方案（如 `sub_1`、`sub_1.1`），避免跨分支会话命名冲突。
  - `conversation_read` 与 `conversation_read_json` 新增 `include_nested_sub_agents` 参数（默认为 `false`，仅读取直接子代理），避免递归读取导致上下文窗口暴涨。
- **完成判定与同步**：
  - 调整子代理结束判定条件：子代理回合结束时，需等待其派发的嵌套子代任务均处于非活跃状态，并预留缓冲窗口检测后续唤醒，避免过早推送完成报告。
- **涉及代码**：
  - `app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ChatToolFactory.kt`
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantSubAgentPage.kt`

#### 2. 子代理状态判据统一与新增状态模型
- **统一三值状态机**：
  - 新增 `ChatService.subAgentState()` 与 `subAgentTreeState()` 方法，将子代理状态归一为 `Active`、`Failed`、`Done` 三态，并提供包含后代状态汇总（Rollup）的模型。
  - 顶栏任务胶囊、抽屉会话列表与 `conversation_read` 总览统一使用该判据，消除了界面状态与后台调度状态不一致的问题。
- **状态枚举补齐**：
  - 补充 `interrupted_by_agent`（由主代理主动调用 stop 终止）与 `incomplete`（单轮工具执行步数达到上限但任务未完成）两种显式状态，避免此前异常或超限任务被误归为正常空闲状态。
  - 后台完成通知、`conversation_send` 同步响应及 `conversation_wait` 状态分类器同步支持上述新状态。
- **涉及代码**：
  - `app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`
  - `app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`

#### 3. 顶栏面板与抽屉分区折叠优化
- **状态分组与折叠**：
  - 顶栏面板默认展示 `Active` 与 `Failed` 状态卡片，已正常完成的任务归类至底部「空闲 / 已结束」分组中（默认折叠）。
  - 嵌套子代理紧随其父级代理卡片显示，支持按父级分组折叠；抽屉列表同步支持嵌套折叠。
  - 折叠状态下自动暂停对嵌套子代理的流式监听与摘要查询，降低页面重绘与调度消耗；折叠状态持久化于本地设置中。
- **交互与视觉语义规范**：
  - 状态指示灯采用固定语义色彩方案：运行中为呼吸绿、待审批为琥珀色、失败/未完成为红色、空闲/完成为灰色空心环，不受主题色动态取色影响。
  - 面板卡片操作优化：单卡片仅保留停止与查看按钮，删除功能整合进长按弹出菜单，并扩大了按钮点击热区。
- **涉及代码**：
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatDrawer.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessageTools.kt`

#### 4. LaTeX 公式渲染管线精简与缓存优化
- **解析规则简化**：
  - 保留单条公式长度上限机制（行内公式 500 字符、块级公式 2000 字符），防止非公式特殊文本块触发异常长耗时解析。
  - 移除容易产生误匹配的启发式规则，采用确定性的一次性解析与缓存。
- **内存与性能保护**：
  - 对公式解析结果与排版尺寸信息建立双层 LRU 缓存，避免列表滚动过程中的重复渲染计算。
- **涉及代码**：
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/LatexText.kt`
  - `app/src/main/java/me/rerere/rikkahub/ui/components/richtext/Markdown.kt`

#### 5. 插件扩展系统生命周期完善
- **事件注销支持**：
  - 新增 `rikka.off(id)` 接口，支持按注册 ID 显式解绑 `register*` / `on` / `onStream` / `intercept` 等各类型事件监听器，便于插件按生命周期管理资源。
- **日志输出规范**：
  - 将原有多处标准异常栈打印替换为带统一模块 TAG 的 `Log.w`，方便调试与日志筛选。
- **涉及代码**：
  - `plugin/src/main/java/me/rerere/plugin/runtime/Bootstrap.kt`
  - 详细 API 参数见 `PLUGIN_API_DOC.md`。


6. **防崩溃逃生出口与 adb 诊断模式**
   - 启动健康度判定（`LaunchGuard`）与隔离会话；设置读取失败移除 `halt(1)` 改为备份 + 降级默认值启动 + 逐字段容错（`coerceInputValues = true`）；独立 adb 诊断模式（`DiagnosticActivity`，PIN 存独立 SQLite `diag_auth.db`）。详见 [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md)。
   - **相关代码**：`utils/LaunchGuard.kt`、`utils/DiagAuth.kt`、`utils/PrefsProto.kt`、`utils/SettingsBackup.kt`、`ui/activity/DiagnosticActivity.kt`、`ui/activity/SafeModeActivity.kt`、`ui/pages/setting/SettingPreferencesSafetyPage.kt`。
7. **工作区终端 PTY 解耦与可打断等待**（已在 `v1.3.3` 包代码中，不重复计入 v1.3.4）
   - 拆解「写-等-读」强绑定：支持 `wait_ms=0` 发完即走与纯读屏；`wait_ms` 默认 15000 无上限，生成停止/插话时打断等待最多缓冲 300ms 返回 `status: "wait_cancelled"` + `screenSnapshot`（终端继续运行）；同一终端并发交互围栏（`list_only` / `kill` 例外）；`id` 与 `new_session=true` 冲突显式报错；界面创建锁 5 秒超时。
   - **相关代码**：`ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`、`data/ai/tools/WorkspaceTools.kt`、`service/ChatService.kt`。
8. **工具结果逐个落库与取消明确结果**（已在 `v1.3.3` 包代码中）
   - `GenerationLoop.generateText` 的 `onToolCheckpoint`：单个工具完成即写回并落库（`publishToolResult`），不等整批；被取消调用立即写入工具自身结果或 `{"status":"cancelled"}`，工具后处理放入 `withContext(NonCancellable)`。
   - **相关代码**：`data/ai/GenerationLoop.kt`、`service/ChatService.kt`、`data/secret/WorkspaceSecretFileGuard.kt`。
9. **子代理跨层跳板与步骤起止字段**（`include_nested_sub_agents` 已在 `v1.3.3` 包代码中）
   - 控制工具支持 `include_nested_sub_agents` 与 `sub_1.1` 显式寻址（`resolveToolTargets` 等），读取附带 `nested_sub_agents` 清单与步骤 `started_at` / `finished_at`（`SubConversationStep.startedAt` / `finishedAt`）。
   - **相关代码**：`data/ai/tools/ConversationTools.kt`、`service/ChatService.kt`。
10. **三种压缩模式与自动压缩初版**（已在 `v1.3.3` 发布说明中列出）
   - 常规模式（Legacy）/ 文档式（`write_compression_document`）/ 段落式（按消息步长切段转无损 XML 分别摘要合并）；自动压缩开关与消息条数 / token 上限双阈值（v1.3.4 将触发检查改为请求边界）；`conversation_compress` 工具与独立权限 `subAgentAllowCompress` / `subAgentApproveCompress`（默认关）。
   - **相关代码**：`data/datastore/CompressMode.kt`、`data/ai/ConversationXml.kt`、`data/ai/TokenEstimate.kt`、`data/ai/tools/ConversationTools.kt`、`service/ChatService.kt`、`ui/pages/setting/CompressSettingsCard.kt`、`ui/components/ai/AutoCompressSettingsCard.kt`。
11. **任务提示词预设系统**（已在 `v1.3.3` 发布说明中列出）
   - 标题、建议词、翻译、OCR 与三种压缩共 7 类任务各一套预设（复用 `PromptBlock`、固定 `📌 任务内容` 锚点块，支持角色定制、空白角色继承与 JSON 直通，高级提示词模式关闭时也可用）；旧单字符串提示词初次载入自动迁移。
   - **相关代码**：`data/model/TaskPrompt.kt`、`data/datastore/SettingsNormalization.kt`、`ui/pages/setting/TaskPromptEditor.kt`、`SettingModelPromptPage.kt`、`SettingModelPage.kt`。

### v1.3.2（优化子代理相关逻辑与界面性能、修复工作区终端等工具阻塞点；`versionCode = 195`）
> **提示**：本次更新优化了子代理调度/读取/界面性能，并修复了工作区终端等工具调用阻塞点。**本版本暂时未经充分测试，请谨慎更新（升级前建议先备份数据）**。

1. **工作区终端非阻塞化与锁超时保护**（`terminal/src/main/java/com/termux/terminal/ByteQueue.java`、`terminal/src/main/java/com/termux/terminal/TerminalSession.java`、`app/src/main/java/me/rerere/rikkahub/ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/WorkspaceTools.kt`）：
   - PTY 输入改为非阻塞写入并移至 IO 线程（`ByteQueue.tryWrite` / `TerminalSession.writeNonBlocking`），缓冲满或无响应时直接返回 `status: "input_not_accepted"`，避免阻塞主线程或挂死工具调用；
   - 关标签、初始化模拟器、创建会话等主线程操作统一设 3 秒超时（`onMainBounded`），终端创建锁设 5 秒超时；`kill` / `kill_all` 先在 IO 线程终止进程再更新界面标签。
2. **非阻塞停止链路与子代理有界删除**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`）：
   - `stopGeneration`、`conversation_stop` 与 `conversation_send(interrupt=true)` 发出取消信号后立即返回，任务退出与中断工具状态补写移至后台收尾（`stopCleanupJobs`），并提供 `stopGenerationAndWait`；
   - `conversation_delete` 最多等待 5 秒确认子代理停止，超时返回 `status: "not_deleted"` 且不删库，防止旧轮收尾写回幽灵会话。
3. **子代理调度、并发限流、等待与通知逻辑优化**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`app/src/main/java/me/rerere/rikkahub/service/SubAgentConcurrencyPool.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`、`app/src/main/java/me/rerere/rikkahub/ui/components/message/tools/BuiltinToolUIs.kt`、`app/src/main/java/me/rerere/rikkahub/ui/components/message/tools/ToolUI.kt`）：
   - `conversation_send` / `conversation_approve` 在 `wait=true` 时要求显式传入 `timeout_sec`，超时自动转后台通知；给运行中子代理插话排入队列后立即返回（`delivery: "queued"`），停在待审批时返回 `delivery: "blocked_by_approval"`；超出并发上限时直接拒绝返回 `status: "rejected"`；
   - 新增 `conversation_wait`（支持按时长、步数或 `return_on_first` 等待）与 `conversation_report` 重点标记工具；精简后台完成通知与同步返回（汇总工具调用总数、本轮最后 3 段正文、重点标记及写入/编辑文件清单），修正内存空闲回收后的子代理运行状态判定。
4. **子代理按「步」分页读取与输出免截断**（`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/SubConversationJsonView.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/GenerationLoop.kt`）：
   - `conversation_read` 读取子代理改为按固定「步」编号分页（用户消息、助手正文、工具调用各算一步，默认最后 5 步，支持负数 `offset` 与 `prev_offset`/`next_offset`）；
   - `conversation_read`、`conversation_read_json`、`conversation_wait` 调用立即返回且免除 32KB 工具输出截断；`conversation_read_json` 支持长字符串按真实换行与折行编号翻页读取。
5. **新增「复制自己为子代理」（`fork_context`）与提示词隔离**（`app/src/main/java/me/rerere/rikkahub/data/model/Assistant.kt`、`app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantSubAgentPage.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/ChatToolFactory.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/tools/ConversationTools.kt`、`app/src/main/java/me/rerere/rikkahub/service/ChatService.kt`、`app/src/main/java/me/rerere/rikkahub/data/ai/transformers/WorkspaceReminderTransformer.kt`）：
   - 助手「子代理管理 → 操作权限」新增开关「允许把自己作为子代理派发」（`subAgentAllowSelfFork`，默认关）；`conversation_send` 支持 `fork_context: "task" | "full"` 克隆当前会话上下文为 `[Fork]` 分身（深拷贝当前分支与附件并避免重复整理记忆）；子代理会话不再注入子代理控制工具说明。
6. **多子代理界面性能、轻量摘要查询与流式缓存优化**（`app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt`、`app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt`、`app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ConversationList.kt`、`app/src/main/java/me/rerere/rikkahub/data/db/dao/ConversationDAO.kt`、`app/src/main/java/me/rerere/rikkahub/data/repository/ConversationRepository.kt`、`ui/src/main/java/me/rerere/ui/markdown/Markdown.kt`、`app/src/main/java/me/rerere/rikkahub/ui/components/message/ChatMessage.kt`）：
   - 子代理预览面板（`SubAgentPeekSheet`）改为 `LazyColumn` 懒加载，单条长消息默认截断可展开，并补齐引用计数使关闭后的空闲副本自动回收释放内存；
   - 数据库子代理查询跳过 `nodes` 大字段，顶栏与侧边栏改为仅对运行中子代理保持实时流订阅、空闲子代理读取轻量摘要，降低多子代理 / `[Fork]` 副本内存占用与切回前台延迟；流式输出期间跳过向全局 `MarkdownDocumentCache` 写入中间前缀。
7. **`perf-fix` 修订包：全链路流式减负、Markdown 增量分片、多步输入缓存与子代理按需切片/混合唤醒**（`Conversation.kt`、`ChatService.kt`、`ConversationSession.kt`、`GenerationLoop.kt`、`StreamChunkHandler.kt`、`UIMessagePart.kt`、`Message.kt`、`MarkdownParser.kt`、`Markdown.kt`、`ChatMessageReasoning.kt`、`ChatMessageTools.kt`、`ChatMessageCot.kt`、`PlaceholderTransformer.kt`、`TemplateTransformer.kt`、`DocumentAsPromptTransformer.kt`、`WorkspaceReminderTransformer.kt`、`SkillManager.kt`、`SecretKeySanitizer.kt`、`SubConversationJsonView.kt`、`WorkspaceTerminalPage.kt`、`WorkspaceTerminalSessionManager.kt`、`ChatPage.kt`、`ChatList.kt`、`ChatSizeChecker.kt`、`ChatVM.kt`、`PreferencesStore.kt` 及 `:ai` 各 Provider）：
   - **流式主链路后台化与增量更新**：`launchGenerationJob` 与 `finishGeneration` 切至 `Dispatchers.Default`；`updateCurrentMessages` 对未变历史节点按 `===` 短路跳过复制；流式帧跳过 `checkFilesDelete` 并将其差集改为 `HashSet`；`checkpointConversationStep` 仅扫描尾部脏节点；`StreamChunkHandler` 改用 `StringBuilder` 缓冲并在节流点统一 `flush`；内置 `outputTransformers` 仅处理当前步切片，未启用 `response.visual` 时短路；5 个 Provider 的请求体与 SSE 日志纳入 `BuildConfig.DEBUG` 门控并消除重复序列化；
   - **Markdown 流式增量分片与工具 JSON 懒缓存**：新增 `StreamingMarkdownParser` 缓存已闭合前缀分片、仅重解析末尾活跃段（流结束同步写入标准缓存），思考块补齐 `useCache = !loading`；`UIMessagePart.Tool` 新增 `@Transient` 记忆化的 `inputAsJson()` / `outputAsJsonOrNull()` 并跳过未闭合流式 JSON；
   - **多步输入转换快路径与校验缓存**：`PlaceholderTransformer` 增加 `{` 与键名快路径，`TemplateTransformer` 对默认 `{{ message }}` 零拷贝跳过；`DocumentAsPromptTransformer` 按 `(路径, 大小, mtime, mime)` 缓存文档解析结果；`WorkspaceReminderTransformer` 与 `SkillManager` 对本地 `AGENTS.md` / `os-release` / `SKILL.md` 按 `(exists, length, lastModified)` 实时校验缓存；`SecretKeySanitizer` 复用预编译指纹表；手动改标题改走单列 `UPDATE title`；
   - **子代理混合唤醒、按需步骤切片、终端 UI 非阻塞与重组隔离**：`UIMessage` 新增 `@Transient` 已完成/待审批工具计数与前缀检查，子代理等待与后台通知改为 `subAgentStateSignal` 即时唤醒 + 1s 兜底复核；`sliceSubConversationSteps` 仅对命中分页窗口的消息展开文本与工具输出，`SubConversationJsonView` 新增 4 槽位快照折行缓存；终端 UI 按键与关标签补齐 IO 非阻塞化；`ChatPage` / `ChatList` / `ChatSizeChecker` / `ConversationList` 通过 `rememberUpdatedState` 与轻量标量 key 阻断流式无关重组。

### v1.3.1（修复多个重大 Bug：长文本防 OOM 与自适应流式、密钥双模式与熔断脱敏加固、子代理并发/精准读取/JSON 兜底/多助手归属隔离、消息编辑器防回顶与 Release 状态恢复修复）
> **提示**：本次更新集中修复了多个较严重的重大 Bug，**虽然作者依然未做全场景充分测试，但相比 `v1.3.0` 稳定性提升明显，建议更新**（升级前仍建议做好数据备份）。
1. **密钥代名词双模式与脱敏熔断加固（`SecretKeySanitizer` / `WorkspaceSecretFileGuard`）**：新增单条密钥「仅执行时替换」（默认，写/改文件不展开真值，仅替换命令入参本身并将刚变动文件中的真值洗回代名词，拉取文件含未传参代名词时在原输出后追加提示）与「全局替换」切换，排除内部子代理/记忆/提问/剪贴板工具入参展开；出站逐字段解包 JSON（覆盖 `stdout`、`stderr`、插件 `onProgress` 与编辑 Diff），静默还原常规回显，统一私有域名与去前缀核心的编码指纹，新增四相位容错 `base64`（防截断残段）、双相位 `hex`、`gzip`/zlib 解压、百分号/转义与 `rev` 反转的双层递归解码归一化扫描，结合 `od`/`xxd`/`hexdump`/拆字符/8 字符滑窗检测，命中探测时直接整块置空熔断（同载荷 `stdout`/`stderr` 连坐清空）并附零泄密格式诊断。
2. **单块超长文本、思考块与密集换行渲染性能修复（防卡顿与防 OOM）**：移除正文气泡、代码块与 `ChainOfThought` 双层 `animateContentSize` 弹簧动画；`GenerationLoop` 流式 UI 发射改为按长度自适应节流（`< 8K` 字不人为降帧保原生丝滑、`>= 8K` / `>= 24K` 字逐步 60/30fps，结束边界立即刷新）并将 `ThinkTagTransformer` 改为常数级索引扫描；思考块预览态仅截取末尾窗口渲染、倒序零分配提取加粗小标题并将计时状态读取下沉至叶子节点；提升 `rememberMarkdownDocument` 跨过 `SelectionContainer` 切换，新增按字符权重受控的 `MarkdownDocumentCache` 与超长首帧异步解析；`parseMarkdown` 对超 20K 文本按安全顶层空行切分 ~16KB 分片解析，单块多段落/多列表项自动合并为分组 `AnnotatedString`，并为超长单块、代码块（合并行号为单 `Text` 并修复换行行号绕过 4K 高亮熔断）、表格与 Diff 补充按需分段展开。
3. **子代理并发限流池、精准读取/JSON 兜底、多助手归属隔离与侧边栏显示修复**：
   - 抽离重构并发限流池 `SubAgentConcurrencyPool`，以活跃子代理集合替代裸计数器；排队取消路径改为先取消 `waiter` 并在 `NonCancellable` 中回收队列与槽位、清理 `"排队等待并发执行..."` 状态文案，根治取消导致的永久槽位泄漏；监听设置变更在调高 `subAgentMaxConcurrency` 后立即按 FIFO 唤醒排队任务，修复同子代理重复注册槽位信号互删问题；
   - 为 `ConversationSession` 新增 `saveMutex` 串行化落库并新增单事务原子 `upsertConversation`，根治并发创建/检查点触发 `UNIQUE constraint failed` 导致子代理落库失败；将 `generateTitle`/`generateSuggestion` 改为单列局部更新（子代理跳过自动生成建议），流式 `collect` 与子代理注册改为原子状态变换，落库前通过 `mergeSubAgentRegistrationConfig` 单调保护 `childConversationIds`/`subAgentIdMap` 不被旧快照覆盖；`sendToSubConversation` 在 `NonCancellable` 下完成注册与初始落库后再启动后台运行（前校验失败自动回滚预分配 `sub_N`，且不再误拷主对话 `config`）；新增数据库按 `parentConversationId` 反查与自动补录（`discoverAllChildConversationIds`），确保主代理始终能检索并操控已启动的子代理；
   - **子代理精准读取（`conversation_read`）与虚拟 JSON 文件兜底（`conversation_read_json`）**：`conversation_read` 读取子代理时未传 `offset` 默认拉取末尾最近 5 条（时间正序并附 `omitted_earlier_messages`/`has_more_after`），显式传 `offset` 仍按绝对位置正向分页；新增 `roles`、`include`（`text`/`reasoning`/`tool_summary`/`tool_input`/`tool_output`/`attachments`/`usage` 按需开关）、`tool_call_ids`（点查单步工具完整入参/输出）与 `max_chars`；新增兜底工具 `conversation_read_json`（`SubConversationJsonView.kt`）及卡片 `ConversationReadJsonToolUI`，仅导出子代理对话区底层存储（不含预设/世界书/工具定义，剥离不透明思考签名与 Base64 二进制、展开合法 JSON 入参），支持按行范围（含负行号从尾倒数）、`json_path` 子树切片与 `query` 关键字检索；
   - **多助手切换与后台唤醒归属隔离修复**：为 `ConversationSession` 暴露 `isInitialized` 并将未初始化占位壳标为 `newConversation = true`；在 `sendQueuedMessage`、`handleMessageComplete`、`finishInterruptedPendingTools`、`regenerateAtMessage`、`regenerateAtPart`、`editToolCallAndOptionallyRerun`、`scheduleParentSubAgentNotification`、`registerChildConversation`、`deleteSubConversation` 与 `sendToSubConversation` 统一强制先从数据库加载真身，并在 `saveConversation` 新增 `preservePersistedConversationIfPlaceholder` 硬防线，根治切换助手或久看子代理超过 5 秒触发空闲回收后，后台唤醒误拿带 UI 当前助手 ID 的空壳覆写数据库导致原主代理消失并异常迁移至其他助手的缺陷；
   - 修复 `ConversationList` 无条件隐藏子代理导致进入子代理助手或子代理会话界面时左侧列表空白无法点击的问题：仅当子代理已挂载在当前列表可见主对话树下时隐藏独立行，在子代理自身助手列表及孤儿场景中直接展示（带 `🤖` 标识与运行绿点），并为树状子项、父会话流与顶栏胶囊补上静默按需加载 `ensureConversationLoaded`。
4. **消息/工具编辑器防获焦回顶与 Release（R8）状态恢复 `BadParcelableException` 修复**：
   - 重构 `MessagePartsEditorSheet`（`EditablePartDraft` + `key(draft.id)`）与 `ToolCallEditorContent`：所有多行输入框从老版 `OutlinedTextField(value: String)` 升级为新版 `OutlinedTextField(state = TextFieldState, scrollState = rememberScrollState(), lineLimits = MultiLine(...))`（使用 `remember(message.id)` 而非 `rememberTextFieldState`，避免大消息切后台触发 `TransactionTooLargeException`），拆分为固定顶/底操作栏 + 独立滚动内容区 + `imePadding()` 并禁用编辑态弹窗拖拽冲突，根治滚动到靠下内容点击编辑时因初始 `TextRange.Zero` 被强行拉回顶部的跳动问题；
   - 在 `proguard-rules.pro` 强保留 `kotlin.uuid.UuidSerialized` 及标准 `Serializable`/`Externalizable` 反射序列化契约成员（防止 R8 裁掉 `UuidSerialized.<init>()` 与 `readResolve()` 导致 Activity 重建恢复 Compose `SaveableStateHolder` 时反序列化崩溃），并将 `ChatList` 列表 `key` 改为 `String` 避免 `Uuid` 走 Java 序列化写入 `Bundle`。

### v1.3.0（实验性界面自定义底座、插件原生反射/Hook 与真流式扩展、密钥防拆字节脱敏、单步增量落库、子渠道继承与 Markdown 盒样式）
> **提示**：新增的界面自定义模块仅提供底层底座能力，深度改界面需覆盖大量页面与组件，目前不太稳定也不太好用（默认关闭）。
1. **新增实验性「界面自定义（UI 代码）」模块（`ENGINE_VERSION = 14`）**：提供全局配色/字体/切角形状、`ui.style` 共用组件样式覆写、`ui.slot` 插槽与 `chat.layout` 骨架调整（含助手消息前置思考与正文中途工具时间序拆分）、`Shader`/`animate`/`Video` 节点、切角长卡片 `uiSafeClip` 裁剪修复、懒加载列表 `LazyColumn`、`Compose`/`NativeView` 控件反射借用、`java.copy` 数据桥与 `SafeModeActivity` 安全模式兜底。
2. **JS 插件系统能力扩充与宿主修复**：
   - 新增需 `native`/`hook` 权限的 `rikka.java`（含 `java.copy`、隐藏 API 与 `$async`/`$main`）/ `rikka.host` / `rikka.hook`、插件热重载与 `rikka.onUnload`；
   - Provider 支持 `async function*` 真流式输出，新增 `getBalance`、`generateEmbedding`、`generateImage`、`editImage` 与完整模型能力声明；TTS 支持流式分片；ASR 新增实时 PCM 流式识别（`startStream` / `pushAudio` / `stopStream`）；
   - 工具新增动态 `parameters`/`systemPrompt`、多媒体 `display` 与 `await ctx.askUser` 挂起提问；`rikka.fetch` 与 `intercept` 支持单次请求动态 `proxy`、`rikka.fetch` 支持流式与 Base64 二进制；新增 `rikka.ws`、`rikka.attachments.save`、`rikka.files`/`workspace` 二进制读写、声明式资源注册（Skill/世界书/快捷消息），插件宏支持在预设与世界书组装阶段（含 JSON 块内）展开；
   - 新增 `chat.more`、`message.footer`、`tool.card`、`conversation.menu` 挂载点、顶底栏 `menu` 下拉菜单与 `rikka.ui.update`；`form` 新增 `password`/`slider`/`segmented`/`model` 与实时变更回调；WebView 默认透明、注入宿主主题 CSS 变量、DOM 高度自适应，悬浮窗支持折叠为胶囊；
   - 修复 `ctx.progress` / `ctx.askUser` 跨协程 `emit` 抛异常、等待用户回答计入 30s 超时、UI 挂载变化触发多余后台同步的问题，并禁止经 `rikka.files` 修改自身 `manifest.json`。
3. **密钥代名词出入站阀门与防拆字节脱敏（`SecretKeySanitizer`）**：排除内部子代理通信/记忆/提问工具入参展开，出站逐字段解包 JSON 脱敏并拦截 `od`/`xxd`/`hexdump`/三相位 `base64`/拆字符探测。
4. **提供商重写（`providerOverwrite`）完整继承父渠道**：留空的 `名称`、`API Key`、`API Base Url`（跨协议自动适配 `/v1` ⇄ `/v1beta`）、API 路径及 Vertex 服务账号字段实时回退读取父渠道，同步继承父渠道 `customHeaders` 与 `balanceOption`；关闭重写启用开关时直接回退父渠道。
5. **连续工具单步增量落库与防连坐删消息**：新增步骤边界 `checkpointConversation` 增量写入；修复异常中断或未完结工具导致整条助手消息被连坐删除的问题（`finalizeInterruptedParts` / 冷启动保留 `Pending` 待审批工具）；补充落库前残留 `data:` Base64 图片（含工具输出内图片）转存兜底及超 2MB `CursorWindow` 节点 256K 分片流式读取。
6. **Markdown `<div style="...">` 盒模型样式支持**：支持将含 `padding` / `border` / `border-radius` / `background` 的 `<div style>` 渲染为整块圆角边框背景容器。

### v1.2.5（JS 插件系统基础架构、扩展面板交互调整、多代理分模块出站与沙盒透明出网）
1. **新增 JS 插件系统（`:plugin`）**：支持 `.zip` 导入、QuickJS ES2020 运行时、权限校验与单项开关、分层请求/响应 Hook、服务自动同步与表单/WebView 面板。
2. **扩展面板交互与预设记忆**：预设/世界书/Skills/快捷消息改为「点击主体进编辑页 + 右侧独立开关」分离；提示词预设页自动停留在上次打开项。
3. **多代理管理与本地沙盒透明出网**：支持多 `HTTP`/`HTTPS`/`SOCKS5` 节点测速与 LLM/工作区/MCP 独立出站；本地沙盒通过 libc 层预加载实现无环境变量痕迹的远端 DoH 解析与 TCP 转发。
4. **Gemini 流式工具参数支持**：`GoogleStreamDecoder` 解析 `streamFunctionCallArguments`（`partialArgs`）。

### v1.2.0（高级提示词模式、JSON 显式缓存编排、世界书引擎与深度正则）
1. **高级提示词轨道架构**：细化 6 个 `📌` 内置模块，对齐酒馆 3 种注入位置并支持导入酒馆预设 JSON，提供双保存防误触与「按预设发送工具调用」开关。
2. **常规思维链回传 ⇄ 原生 JSON 模式**：支持回传正文与思维链，JSON 模式块作为独立数组元素并入请求体（如配置 `cache_control` 缓存字段，并隔离历史合并边界）。
3. **世界书与深度正则**：支持蓝绿灯、递归、三档绿灯缓存策略（`STICKY_LOCKED_POSITION`）、`{{outlet::}}` 锚点与链式哈希增量扫描；正则支持三阶段控制、`世界书` 范围与最小/最大深度过滤；移除生成时强制重测量自动滚动以修复首条消息 ANR。

### v1.1.0 及更早版本汇总
1. **同步上游 RikkaHub (`3.1.0` / `3.1.1`)**：SSH 远程工作区与 `:terminal` 升级、后台生成悬浮窗、APK 体积缩减、PRoot 升级、工具耗时显示、`models.dev` 目录与独立记忆整理模型。
2. **早期定制能力**：子代理多助手绑定、长标签职责注入、`sub_N` 路由与 Fork 克隆隔离、5 级权限与双轨审批、顶栏窥屏小窗与抽屉树状跟随；工作区持久化多终端与沙箱兼容补丁；多工具并发、Steer 插话、双层 Roll、双模式消息编辑器、密钥代名词与 `ask_key`、模型多选批量删除及列表上拉回跳修复。

---

## 四、 致谢与开源协议

- **感谢 [re-ovo/rikkahub](https://github.com/re-ovo/rikkahub)**：本项目基于 RikkaHub 二次开发，感谢原作者 [re-ovo](https://github.com/re-ovo) 及上游贡献者的开源工作。
- **感谢 [SillyTavern（酒馆）](https://github.com/SillyTavern/SillyTavern)**：提示词预设编排、`@D` 深度注入、世界书与正则深度过滤等设计理念源自酒馆。
- **开源协议**：本项目遵循与上游一致的 [**GNU Affero General Public License v3.0 (AGPL-3.0)**](LICENSE) 开源协议。
