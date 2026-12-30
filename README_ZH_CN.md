<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Rikkanon Icon" width="110" />
  <h1>Rikkanon</h1>
  <p><b>基于 <a href="https://github.com/re-ovo/rikkahub">RikkaHub</a> 二次开发的个人向 Android AI Agent 客户端</b></p>
  <p>
    <a href="https://github.com/xiusu318-bot/Rikkanon/releases/latest"><img src="https://img.shields.io/github/v/release/xiusu318-bot/Rikkanon?label=Release&color=ff7eb6" alt="Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-AGPL--3.0-blue.svg" alt="License: AGPL-3.0" /></a>
    <a href="MOD_DOCS.md"><img src="https://img.shields.io/badge/Docs-MOD__DOCS.md-success" alt="MOD_DOCS" /></a>
  </p>
</div>

> 本文件为中文说明（与 `README.md` 内容保持一致，均为中文，避免双语维护漂移）。

## ⚠️ 使用前必读

1. **个人自用向二开，谨慎升级**：更新未经全场景充分测试。**升级前请先备份聊天记录与配置数据**，通过同签名安装包可直接覆盖安装；包名为 `me.rerere.rikkahub.rikkanon`，可与官方原版 RikkaHub 共存安装。
2. **主题美化（界面自定义）是实验性底座，默认关闭**：宿主只提供底层渲染、插槽与反射能力，没有一键换肤模板。微调颜色字体容易，彻底改界面风格需要自行编写较多脚本覆盖插槽与页面。
3. **插件系统完全开放、无应用层额外限制**：安装任何插件前请务必完整审阅其源码。声明对应权限的插件可读写对话与全局设置、拦截改写底层 HTTP 与 SSE 流、操作工作区终端与子代理；声明 `native` / `hook` 权限后还可通过反射与方法 Hook 调用宿主和系统代码。**请只安装你自己编写或已审阅全部源码的插件。**

---

## 🚀 下载与安装

前往 [**GitHub Releases 页面**](https://github.com/xiusu318-bot/Rikkanon/releases) 下载（升级前建议先备份）：

- **当前版本 v1.3.4（ARM64 Release）**
  - 下载：[Rikkanon_v1.3.4_Release_arm64-v8a.apk](https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.4/Rikkanon_v1.3.4_Release_arm64-v8a.apk)
  - 大小：`21,074,557` 字节（约 `21.07 MB`）
  - SHA-256：`05542bee55beda1ed2feade8aefdf1a35e0a8f25f645476e791871c7b00f5d09`（同页附带 `.sha256` 文件）
  - 签名：与此前版本同一签名证书，可直接覆盖安装
- **上一正式版 v1.3.3**
  - 下载：[Rikkanon_v1.3.3_Release_arm64-v8a_noxmlcap.apk](https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.3/Rikkanon_v1.3.3_Release_arm64-v8a_noxmlcap.apk)（详见 [`RELEASE_NOTES_v1.3.3.md`](RELEASE_NOTES_v1.3.3.md)）
  - 大小：`20,994,669` 字节；SHA-256：`b7aee6f72d398a6d5e46006ee9c32f5f4cf73eee62cb68e10f74cdfe70c62dbc`

---

## 📚 文档导航（具体细节到各模块文档查看）

| 文档 | 内容 |
|---|---|
| [`MOD_DOCS.md`](MOD_DOCS.md) | 各功能模块详细设计、代码位置与完整版本更新记录 |
| [`RELEASE_NOTES_v1.3.4.md`](RELEASE_NOTES_v1.3.4.md) | v1.3.4 详细改动说明与相关文件清单 |
| [`CUSTOM_UI_DOCS.md`](CUSTOM_UI_DOCS.md) | 主题美化（`.ui.js`）语法、插槽、R8 反射规则与宿主字段字典 |
| [`ADVANCED_PROMPT_DOCS.md`](ADVANCED_PROMPT_DOCS.md) | 高级提示词组装、JSON 显式缓存、世界书与深度正则 |
| [`PLUGIN_API_DOC.md`](PLUGIN_API_DOC.md) | JS 插件开发接口文档（工具、Hook、服务、UI、原生反射/Hook） |
| [`PLUGIN_DESIGN.md`](PLUGIN_DESIGN.md) | 插件运行时、权限模型与原生桥架构设计 |
| [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md) | 防崩溃逃生出口、安全模式、设置容灾与 adb 诊断模式 |
| [`RELEASE_NOTES_v1.3.3.md`](RELEASE_NOTES_v1.3.3.md) / [`v1.3.2`](RELEASE_NOTES_v1.3.2.md) / [`v1.3.1`](RELEASE_NOTES_v1.3.1.md) | 历史版本详细发布说明 |

---

## ✨ 核心二开功能概览

- **🎨 主题美化 / 界面自定义**：内置 QuickJS 执行 `.ui.js`，支持全局配色/字体/切角、`ui.style` 组件样式、`ui.slot` 插槽接管与页面重写、手势/动画/着色器及宿主反射调用。详见 [`CUSTOM_UI_DOCS.md`](CUSTOM_UI_DOCS.md)。
- **🔌 JS 插件系统（`:plugin`）**：独立 QuickJS（ES2020）运行时，支持自定义工具与流式渲染、中途提问、分层请求/SSE 拦截、底层服务流式同步、声明式资源、WebView 面板及原生反射/Hook。详见 [`PLUGIN_API_DOC.md`](PLUGIN_API_DOC.md) 与 [`PLUGIN_DESIGN.md`](PLUGIN_DESIGN.md)。
- **🧩 高级提示词与世界书**：6 个平权内置块、酒馆式 `相对` / `@D 聊天中` / 附着消息三种注入位置、思维链回传与 JSON 原生块直通（可放 `cache_control` 缓存断点）、蓝绿灯递归世界书与三阶段深度正则。详见 [`ADVANCED_PROMPT_DOCS.md`](ADVANCED_PROMPT_DOCS.md)。
- **🌐 多代理分模块出站与沙盒透明出网**：多代理节点管理与测速，LLM / 工作区 / MCP 可分别走不同代理；本地沙盒 libc 层预加载实现远端 DoH 与 TCP 转发，不注入代理环境变量。
- **🖥️ 工作区持久化交互式多终端**：主对话、子代理与终端页共享 PTY 池（本地沙盒与远程 SSH），支持多命名会话、增量输出 + 屏幕快照、等待打断与并发保护。
- **🤖 子代理（Sub-Agent）多助手协作**：多助手绑定、职责说明注入、层级编号与嵌套派发、权限与双轨审批（用户 / 主代理）、`fork_context` 自我复制、按步读取与后台通知唤醒、顶栏窥屏面板与抽屉树状跟随。
- **⚡ 生成控制、编辑器与密钥安全**：同轮多工具并发、Steer 免暂停插话、单工具落库与中断恢复、双层 Roll 与双模式消息编辑器、密钥代名词双模式与防拆字节熔断脱敏、提供商重写继承。生成主链路细节见 [`docs/references/chat-generation-pipeline.md`](docs/references/chat-generation-pipeline.md)。

> 防崩溃逃生出口、设置损坏降级与 adb 诊断模式详见 [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md)。

---

## 📌 v1.3.4 更新内容

> 本版以修 bug、稳定性与性能优化为主。这里只列概览；完整技术细节、代码位置与边界说明见 [`MOD_DOCS.md`](MOD_DOCS.md) 和 [`RELEASE_NOTES_v1.3.4.md`](RELEASE_NOTES_v1.3.4.md)。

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

---

## 📌 历史版本摘要

- **v1.3.3（子代理嵌套协作、压缩初版与稳定性改造）**：支持主代理授权子代理再派发一层子代理（最多三层，`subAgentNestingIds` 授权、`sub_1` / `sub_1.1` 寻址、读取开关 `include_nested_sub_agents`）及跨层跳板控制与步骤起止时间；统一子代理三态判据并补齐 `interrupted_by_agent` 与 `incomplete`；顶栏与抽屉分区折叠；回退过度 LaTeX 防线并保留长度上限与缓存；新增 `rikka.off(id)` 注销监听、防崩溃逃生与 adb 诊断；终端 PTY 解耦与可打断等待、工具逐个落库；推出三种压缩模式（常规/文档式/段落式）、自动压缩与 `conversation_compress`、7 类任务提示词预设。完整内容见 [`RELEASE_NOTES_v1.3.3.md`](RELEASE_NOTES_v1.3.3.md) 与 [`MOD_DOCS.md`](MOD_DOCS.md)。
- **v1.3.2（子代理调度与性能优化、工具非阻塞化）**：工作区终端非阻塞写入与超时保护、非阻塞停止链路与有界删除、子代理并发限流/插话/等待优化、按「步」分页读取与 `fork_context` 自我复制、多子代理界面与流式渲染缓存优化。详见 [`RELEASE_NOTES_v1.3.2.md`](RELEASE_NOTES_v1.3.2.md)。
- **v1.3.1（重大 Bug 修复）**：超长文本防 OOM 与自适应流式刷新、密钥代名词双模式与脱敏加固、子代理并发槽位泄漏修复与归属隔离、精准读取与 JSON 兜底、消息编辑器防回顶与 Release 状态恢复崩溃修复。详见 [`RELEASE_NOTES_v1.3.1.md`](RELEASE_NOTES_v1.3.1.md)。
- **v1.3.0 及更早**：界面自定义底座、插件原生反射/Hook、密钥脱敏、单步增量落库、JS 插件系统与多代理出站等，完整记录见 [`MOD_DOCS.md`](MOD_DOCS.md)。

---

## 🔄 与上游 RikkaHub 的关系

- 本项目基于上游 [re-ovo/rikkahub](https://github.com/re-ovo/rikkahub) 二次开发，同步过上游 `3.1.0` / `3.1.1` 的部分能力（SSH 远程工作区与终端升级、后台生成悬浮窗、PRoot 升级与 APK 体积优化、工具耗时显示、`models.dev` 模型目录、独立记忆整理模型等）。
- 保留了偏 2.5.6 的紧凑卡片与弹窗交互习惯（一体式卡片、提供商/MCP 弹窗、聊天页单层 `+` 面板、会话配置实时跟随所属助手最新设定等）。若偏好现代 Material 3 Expressive 与更稳的官方完整体验，推荐使用 [上游官方原版](https://github.com/re-ovo/rikkahub)。

---

## 🛠️ 构建说明

- 环境：OpenJDK 21、Android Compile SDK 37（子模块相关初始化参考仓库 `.gitmodules`）。
- 命令：
  ```bash
  ./gradlew assembleDebug    # Debug 包
  ./gradlew assembleRelease  # Release 包
  ./gradlew test             # JVM 单元测试
  ./gradlew lint             # Android Lint
  ```

## 🙏 致谢与开源协议

- 感谢 [re-ovo/rikkahub](https://github.com/re-ovo/rikkahub) 原作者 [re-ovo](https://github.com/re-ovo) 及所有上游贡献者。
- 提示词预设编排、`@D` 深度注入、世界书与正则深度过滤等设计理念源自 [SillyTavern（酒馆）](https://github.com/SillyTavern/SillyTavern)。
- 本项目遵循与上游一致的 [**GNU Affero General Public License v3.0 (AGPL-3.0)**](LICENSE)。
