# Rikkanon v1.3.3

> **⚠️ 升级建议**：本次 `v1.3.3` 重点支持了**子代理嵌套派发**（最多主代理、子代理与嵌套子代理三层级），重构并统一了子代理状态模型，优化了顶栏面板与抽屉列表的分区折叠，回退了上一轮过度激进的 LaTeX 渲染防线，并补充了防崩溃逃生出口、adb 诊断模式、工作区终端 PTY 解耦改造、三种上下文压缩模式与任务提示词预设等能力。
> 个人日常自用向，**更新未经全场景充分测试，升级前请先备份聊天记录与配置数据**；完整架构说明见 [`MOD_DOCS.md`](MOD_DOCS.md)。

- 标题参考：v1.3.3: 子代理嵌套协作、状态判据统一与面板折叠优化
- 应用包名：`me.rerere.rikkahub.rikkanon`（与官方原版 RikkaHub 独立共存）

---

## 本次更新内容

> 下文相对代码路径（除已写全路径者外）均相对于 `app/src/main/java/me/rerere/rikkahub/`。

1. **子代理嵌套派发（支持主代理、子代理与嵌套子代理三层级）**
   - 助手配置新增 `subAgentNestingIds` 权限项：主代理可勾选授权特定子代理在运行时进一步派发自己的子代理；未授权子代理及最末层（嵌套子代理）不挂载子代理管理工具。
   - 层级命名与寻址：使用 `sub_1` / `sub_1.1` 多级编号；`conversation_read` 与 `conversation_read_json` 新增 `include_nested_sub_agents` 参数（默认仅检索直接子代理，避免上下文膨胀；该参数仅在授权过再派发时暴露）。
   - 嵌套子代理权限隔离：`fork_context` 仅在顶层主对话生效，嵌套子代理仅保留工作区及执行工具；子代理回合结束需等其派发的嵌套任务非活跃并经过缓冲窗口。
   - 涉及代码：`data/model/Assistant.kt`、`data/ai/tools/ConversationTools.kt`、`data/ai/tools/ChatToolFactory.kt`、`service/ChatService.kt`、`ui/pages/assistant/detail/AssistantSubAgentPage.kt`。

2. **子代理统一状态判据与新增状态标识**
   - 统一抽象 `ChatService.subAgentState()` 与 `subAgentTreeState()`，归纳为 `Active` / `Failed` / `Done` 三态并支持一层后代状态自动汇总（Rollup），顶栏面板、抽屉列表与 `conversation_read` 总览共用。
   - 补齐状态标识：`interrupted_by_agent`（主代理主动终止）与 `incomplete`（单轮工具步数超限未完成任务，此前会落入 `idle`）；完成通知、`conversation_send` 同步响应与 `conversation_wait` 分类器同步适配。
   - 主代理总览同步：`active_sub_conversations` 默认只列 Active + Failed，新增 `inactive_count` 与 `include_inactive` 参数及每条 `state` 字段。
   - 涉及代码：`service/ChatService.kt`、`data/ai/GenerationLoop.kt`、`data/ai/tools/ConversationTools.kt`。

3. **顶栏面板与抽屉列表分区折叠**
   - 顶栏面板默认展示进行中（`Active`）与异常（`Failed`）卡片，已正常结束任务归入底部「空闲 / 已结束 (N)」分组（默认折叠）；胶囊只统计需要关注的数量。
   - 嵌套子代理紧随父级缩进展示（编号 `▸ N`），支持按父分组展开/折叠，抽屉同步支持嵌套折叠；折叠时暂停对折叠子代理的实时流订阅与摘要查询，折叠状态持久化在 `Settings` 中。
   - 状态点采用固定语义色彩（运行中 `green6` 呼吸、待审批琥珀色、异常红、空闲/完成空心灰环，不随主题动态取色变化）；卡片「删除」整合进长按菜单，触控区域扩大到 32dp。
   - 涉及代码：`ui/pages/chat/ChatPage.kt`、`ui/pages/chat/ConversationList.kt`、`data/datastore/Settings.kt`。

4. **LaTeX 渲染机制精简与性能兜底**
   - 简化解析管线，回退 `looksLikeLatex` 过滤、解析预算、`LatexOutcome` 三态与 Deferred 重试等容易误匹配的激进规则。
   - 保留单条公式长度上限（行内 `500` 字符、块级 `2000` 字符）与基于 LRU 的结果/尺寸缓存及去重复解析，保证长文本混排与滚动流畅度。
   - 涉及代码：`app/src/main/java/me/rerere/rikkahub/ui/components/richtext/LatexText.kt`、`Markdown.kt`。历史防线细节存档见 [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md)（其中第四章已注明回退）。

5. **插件监听生命周期管理**
   - 新增 `rikka.off(id)` 接口：可显式注销 `register*` / `on` / `onStream` / `intercept` / `expose` / `ui.mount` 等返回的注册 ID（详见 [`PLUGIN_API_DOC.md`](PLUGIN_API_DOC.md) 第四章第 10、11 节）。
   - 规范模块内部异常输出，替换 `printStackTrace()` 为带模块 TAG 的 `Log.w`（给模型看的工具错误输出不变）。
   - 涉及代码：`plugin/src/main/java/me/rerere/plugin/runtime/Bootstrap.kt` 及插件相关模块。

6. **防崩溃逃生出口与 adb 诊断模式**
   - 启动健康度判定（`LaunchGuard`）：连续异常退出/ANR 达到阈值自动进入最小安全模式（跳过插件与界面自定义编译），并将可疑会话加入「不再自动打开」隔离名单（会话本身照常显示、可手动打开和删除）。
   - 设置读取失败容灾：移除读取失败 `halt(1)` 强退，改为备份损坏文件 + 降级默认值启动 + 逐字段容错（`coerceInputValues = true`），避免配置 JSON 异常导致应用无法打开。
   - 独立 adb 诊断模式（`DiagnosticActivity`）：零 Koin/DataStore/Room 依赖，通过 adb 命令配合数字 PIN 唤起（PIN 存独立 SQLite 库，设置/清除均无条件），支持直接查看/单键编辑设置、执行 SQL（写前自动备份）、浏览导出/删除文件、切换逃生总闸。
   - 入口：`设置 → 数据设置 → 防崩溃设置`（完整说明、边界与移除清单见 [`CRASH_GUARD_DOCS.md`](CRASH_GUARD_DOCS.md)）。

7. **工作区终端 PTY 工具重构（解耦「写-等-读」一体化阻塞）**
   - **异步发完即走**：支持 `wait_ms=0`，输入后立即返回会话；不传 `input` 为纯读屏与增量获取。
   - **弹性长等待与随时打断**：`wait_ms` 取消上限（默认 `15000ms`），生成停止或插话时打断等待循环，最多缓冲 `300ms` 捕获当前屏幕快照落库并返回 `status: "wait_cancelled"`，后台终端进程保持运行。
   - **并发围栏与参数保护**：同一终端会话同一时刻限制并发交互（`list_only` 与 `kill` 走无阻塞专用通道）；显式拦截 `id` 与 `new_session=true` 冲突传参；界面创建锁增加 5 秒超时保护。
   - 涉及代码：`ui/pages/extensions/workspace/WorkspaceTerminalSessionManager.kt`、`data/ai/tools/WorkspaceTools.kt`、`service/ChatService.kt`。

8. **压缩上下文模式与自动压缩系统重构**
   - **三种压缩模式**（模型设置 → 压缩设置）：常规模式（Legacy）、文档式压缩（通过 `write_compression_document` 提炼多份文档，可设文档数量建议与单份 token 上下限）、段落式压缩（按消息步长切段转无损 XML 分别摘要后合并）。
   - **多层级自动压缩**：助手基础设置与子代理工具管理面板提供自动压缩卡片（消息条数 / token 上限双阈值）。
   - **子代理压缩授权（`conversation_compress`）**：主代理可对子代理下发压缩，新增独立权限 `subAgentAllowCompress` / `subAgentApproveCompress`（默认关闭，不与打断停止共用）。
   - 涉及代码：`data/datastore/CompressMode.kt`、`data/ai/ConversationXml.kt`、`data/ai/TokenEstimate.kt`、`data/ai/tools/ConversationTools.kt`、`service/ChatService.kt`、`ui/pages/setting/CompressSettingsCard.kt`、`ui/components/ai/AutoCompressSettingsCard.kt`。（注：压缩在下一版 `v1.3.4` 继续演进为请求边界冻结并新增摘要编辑开关，详见 `RELEASE_NOTES_v1.3.4.md`。）

9. **默认模型与提示词拼装架构更新（任务提示词预设系统）**
   - 将标题、建议词、翻译、OCR 与三种压缩共 7 类任务从单一硬编码提示词解耦为独立预设；复用 `PromptBlock` 积木编排，带固定 `📌 任务内容` 锚点块，支持角色定制、空白角色继承与 JSON 块直通，不依赖高级提示词总开关。
   - 旧版单字符串提示词初次载入自动迁移为预设块。涉及代码：`data/model/TaskPrompt.kt`、`data/datastore/SettingsNormalization.kt`、`ui/pages/setting/TaskPromptEditor.kt`、`ui/pages/setting/SettingModelPromptPage.kt`、`SettingModelPage.kt`。

> 本版本上线 GitHub 后，开发过程中又追加过中文精确搜索、搜索按会话分组、插件出错隔离、注销残留清理、`intercept` 注册级 `match` 等未包含在 `v1.3.3` GitHub Release 中的改动——这些均归入下一版 `v1.3.4`，详见 [`MOD_DOCS.md`](MOD_DOCS.md) 与 [`RELEASE_NOTES_v1.3.4.md`](RELEASE_NOTES_v1.3.4.md)，**不属于 v1.3.3 正式包内容**。

---

## 安装包与校验

- **正式包（GitHub Release 已发布）**：[Rikkanon_v1.3.3_Release_arm64-v8a_noxmlcap.apk](https://github.com/xiusu318-bot/Rikkanon/releases/download/v1.3.3/Rikkanon_v1.3.3_Release_arm64-v8a_noxmlcap.apk)
- **版本**：`versionName = 1.3.3`，`versionCode = 196`，ABI `arm64-v8a`
- **大小**：`20,994,669` 字节
- **SHA-256**：`b7aee6f72d398a6d5e46006ee9c32f5f4cf73eee62cb68e10f74cdfe70c62dbc`（GitHub 同页附 `.sha256` 文件）
- **签名**：与前后版本一致的签名证书，可直接覆盖安装

## 整理说明

本文件原先未随 `v1.3.3` 提交进仓库（仓库只有 `RELEASE_NOTES_v1.3.1.md`、`v1.3.2.md`）。整理时以 GitHub `v1.3.3` Release 实际正文（与提交 `5c5140b` 的 `README_ZH_CN.md` 对应段落逐字节一致）为底稿，补齐了当年丢失反引号导致空白的第 1～5 条代码标识符与文件路径，并剔除了后续才合入的未发布条目，确保记录与 `v1.3.3` 线上正式包一致。
