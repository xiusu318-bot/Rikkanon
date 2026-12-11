# 防崩溃逃生出口 / LaTeX 渲染防线 / adb 诊断模式

> 适用版本：`v1.3.2` + `perf-fix` 之后的未发布改动
> 入口：`设置 → 数据设置 → 防崩溃设置`（页面标题与入口同名）
> 诊断模式：`adb shell am start -n me.rerere.rikkahub.rikkanon/.ui.activity.DiagnosticActivity --es pin <PIN>`

本文档说明三组防御性改动：**防崩溃逃生出口**、**LaTeX 渲染防线**、**adb 诊断模式**，以及它们的代码位置。

**共同前提**：不改动对话数据结构、不改动 Room schema（`version = 31` 未变）、不改动任何已有用户数据。逃生开关与诊断 PIN 存在独立的 `escape_hatch` SharedPreferences / `diag_auth.db` 中，与 DataStore 设置文件互不干扰。

---

## 目录

- [一、代码索引](#一代码索引)
- [二、防崩溃逃生出口](#二防崩溃逃生出口)
- [三、设置读取失败不再变砖](#三设置读取失败不再变砖)
- [四、LaTeX 渲染防线](#四latex-渲染防线)
- [五、adb 诊断模式](#五adb-诊断模式)
- [六、升级、关闭与移除](#六升级关闭与移除)

---

## 一、代码索引

### 新增文件

| 文件 | 行数 | 职责 |
|---|---|---|
| `app/src/main/java/me/rerere/rikkahub/utils/LaunchGuard.kt` | 643 | 逃生出口核心：启动健康度判定、`ApplicationExitInfo` 读取、看门狗、毒会话隔离、设置内提醒、逃生总闸 |
| `app/src/main/java/me/rerere/rikkahub/utils/DiagAuth.kt` | 150 | 诊断模式 PIN：独立 SQLite、SHA-256 + 盐、进程内缓存 |
| `app/src/main/java/me/rerere/rikkahub/utils/PrefsProto.kt` | 221 | 手写 DataStore Preferences 的 protobuf 读写（诊断模式用） |
| `app/src/main/java/me/rerere/rikkahub/utils/SettingsBackup.kt` | 93 | 设置文件备份 / 恢复 / 导出 / 删除 |
| `app/src/main/java/me/rerere/rikkahub/ui/activity/DiagnosticActivity.kt` | 517 | 诊断模式四个 Tab |
| `app/src/main/java/me/rerere/rikkahub/ui/pages/setting/SettingPreferencesSafetyPage.kt` | 354 | 「防崩溃设置」页面 |

### 修改的文件

| 文件 | 改动 |
|---|---|
| `RikkaHubApp.kt` | `CrashHandler.install` 提到 `onCreate` 首行；逃生入口；`startKoin` 后才 `get<AppScope>()`；重活逐项包 `runCatching`；`DiagAuth.loadOnce` |
| `RouteActivity.kt` | 安全模式判定加逃生总闸；隔离会话不再自动打开；看门狗 Snackbar |
| `utils/CrashHandler.kt` | 两步写入、OOM 不建栈、新增 `isOom()` |
| `utils/Json.kt` | `coerceInputValues = true` |
| `data/datastore/PreferencesStore.kt` | 移除 `halt(1)`，改降级 + 备份 + `loadFailed` |
| `data/datastore/SettingsFields.kt` | `read()` 逐字段 `runCatching` |
| `data/datastore/Settings.kt` | 新增 5 个 `launchGuard*` 字段 |
| `ui/activity/SafeModeActivity.kt` | 拆 Koin / 非 Koin 两半；6 个按钮全部可退出；两个重置按钮 |
| `ui/components/richtext/LatexText.kt` | `LatexOutcome` 三态、`looksLikeLatex`、长度上限、解析预算、零风险缓存、去重复解析 |
| `ui/components/richtext/Markdown.kt` | 行内公式走 outcome、延迟重试计数与轮询 |
| `ui/pages/setting/SettingPage.kt` | 「防崩溃设置」入口移入「数据设置」 |
| `ui/pages/chat/ChatVM.kt` | `deleteConversation` 末尾调 `LaunchGuard.unquarantine()`，对话删了隔离名单跟着清 |
| `ui/pages/setting/SettingPreferencesPage.kt` | 移除旧入口 |
| `AndroidManifest.xml` | 注册 `DiagnosticActivity`（`exported=true`，无 launcher filter） |

### 关键调用点

```
RikkaHubApp.onCreate
  ├─ LaunchGuard.isHatchDisabled(this)          ← 总闸
  ├─ CrashHandler.install(this)                 ← 仅总闸开启时
  ├─ LaunchGuard.onLaunchStart(this)            ← 读 ApplicationExitInfo + 判定坏启动
  ├─ LaunchGuard.startWatchdog(this)            ← 默认关
  ├─ runCatching { startKoin { ... } }
  ├─ DiagAuth.loadOnce(this)                    ← 读一次 PIN 库进内存
  └─ runCatching { get<AppScope>().launch { delay(15s); markHealthy() } }

RouteActivity.onCreate
  └─ if (!isHatchDisabled && (hasCrashed || shouldEnterMinimalMode)) → SafeModeActivity

DiagnosticActivity.onCreate
  └─ DiagAuth.verify(this, intent.getStringExtra("pin")) ?: finish()
```

---

## 二、防崩溃逃生出口

### 2.1 启动健康度判定

`LaunchGuard.onLaunchStart()` 的判定条件是**两个条件同时成立**：

```
进程未活过健康窗口（15 秒）  AND  ApplicationExitInfo 判定退出原因属于坏原因
```

**算坏启动的原因**（`isBadExitReason`）：

| `ApplicationExitInfo` reason | 算 |
|---|---|
| `REASON_ANR` | ✅ |
| `REASON_CRASH` | ✅ |
| `REASON_CRASH_NATIVE` | ✅ |
| `REASON_SIGNALED` | ✅ |
| `REASON_USER_REQUESTED`（用户划掉） | ❌ |
| `REASON_FREEZER`（系统冻结，API 33+） | ❌ |
| `REASON_LOW_MEMORY`（后台被回收） | ❌ |
| `REASON_EXCESSIVE_RESOURCE_USAGE` | ❌ 本应用有工作区 / PRoot / 后台服务，挂后台久了可能被系统这样杀 |
| `REASON_PACKAGE_UPDATED` / `PERMISSION_CHANGE` | ❌ |
| `REASON_UNKNOWN` 及未来新增 | ❌ 保守：宁可漏判不误判 |
| `null`（Android 11 以下拿不到） | ❌ |

连续达到阈值（默认 2，设置里 1–10 可调）自动进入最小模式：启动时跳过插件加载（`host.startEnabled()`）与界面自定义编译（`UIPresetCompileSync.start()`）。

坏启动后自动把「上次打开的会话」加入隔离名单，下次不再自动打开。**仅对关闭了「启动时新建会话」的用户生效**（该选项默认开启，默认行为本就是开新会话）。

**隔离 ≠ 隐藏**：`isQuarantined` 全仓只有 `RouteActivity` 一处使用（决定启动时自动打开哪条会话），`ConversationList` / `ChatVM` 完全不感知隔离。那条会话在左侧列表里照常显示，可以点进去、长按删除、置顶、移文件夹、导出备份，与普通对话无异。手动点进去同样会再卡一次——隔离只拦「自动打开」。

**名单自清理**：

- `ChatVM.deleteConversation` 末尾调 `LaunchGuard.unquarantine()`，对话删了名单里的 UUID 跟着消失
- 名单上限 20 条，超出时丢弃最早加入的
- 用**换行分隔的字符串**存储而不是 `SharedPreferences.getStringSet`：后者返回的集合不保证插入顺序（内部是 HashSet），做不了 FIFO 淘汰

### 2.2 主线程卡死探测（看门狗）

**默认关闭**，纯诊断。

机制：后台 daemon 线程每 2 秒往主线程 Looper 投一个空任务，主线程执行时刷新 `lastBeatUptime`；后台线程检查 `uptimeMillis() - lastBeatUptime` 是否超阈值（默认 10 秒，设置里 3–60 秒可调）。

- 用 `SystemClock.uptimeMillis()`（单调、深度休眠不走），避免设备睡着被误判
- 只写 int / long，**绝不构造字符串或栈**——ANR 现场堆内存已紧，写不进去的标记等于没有
- `reportedForThisStall` 去重：一次卡死只记一条
- 只在启动后 15 秒内运行，`markHealthy()` 里 `stopWatchdog()`
- 卡顿时发 Snackbar（`alertEvents` SharedFlow）带「查看」动作直达设置页，30 秒冷却防刷屏
- **不参与**坏启动判定、不隔离会话、不触发降级

### 2.3 设置内提醒

`LaunchGuard.alerts()` 返回结构化提醒，`SettingPreferencesSafetyPage` 渲染成顶部提示卡，`SettingPage` 的入口渲染成角标：

| id | 级别 | 触发 |
|---|---|---|
| `stall` | Warning | 卡顿次数 > 0 |
| `bad_launch` | Error | 坏启动计数 > 0 |
| `quarantine` | Warning | 隔离名单非空 |
| `settings_failed` | Error | 设置读取失败标记 |

每条可点「知道了」关闭（记入 `dismissed_alerts`）。逃生总闸关闭时 `alerts()` 直接返回空列表。

### 2.4 崩溃捕获加固

`CrashHandler.markCrashed()` 改为两步：

1. 先写 `crashed = true` + `is_oom` + 200 字以内摘要（几乎不分配）
2. 再尝试写完整栈；`OutOfMemoryError` 时**跳过**这一步

旧实现先 `stackTraceToString()` 拼 8000 字符再一次性写入——OOM 现场那次分配会再抛 OOM，`crashed` 标记根本没写上，于是「无限 OOM 但不计入崩溃」。

### 2.5 安全模式（`SafeModeActivity`）

拆成两半：

- **不依赖 Koin**（永远可用）：崩溃栈、`LaunchGuard.summary`、进入应用、关掉插件与界面自定义、不再自动打开上次会话、恢复备份、删除设置文件
- **依赖 Koin**（`runCatching` 解析，失败则隐藏）：切换助手、关闭界面自定义、只重置界面与行为设置

六个按钮全部能退出。**修掉了一个循环 bug**：此前存在一个 `minimal_mode` 标记，安全模式内的按钮会写它，而只有破坏性的「重置全部设置」才清它，导致「点按钮 → 跳主界面 → 检查到标记 → 又弹回安全模式」。该标记已删除，判定纯由坏启动计数决定，六个按钮统一调 `dismissSafeModePrompt()`（只清计数，保留用户刚设的降级开关）。

两个重置按钮的取舍：

| 按钮 | 做法 | 数据影响 |
|---|---|---|
| 只重置界面与行为设置 | `copy()` 只覆盖 11 个设置字段 | **保留**助手 / 提供商（含 API Key）/ 密钥代名词 / 提示词预设 / 世界书 / 快捷消息 / MCP / 各服务渠道 / 备份配置 / 自定义主题 |
| 删除设置文件（保留备份） | `copyTo` + `delete()` + 结束进程 | 全清；只删 `settings.preferences_pb`，**不动对话库、工作区 rootfs、附件、`tool_outputs`** |

第二个是最后手段：读改写方案在堆紧张时会失败，删文件零内存分配。

### 2.6 逃生出口总闸

`escape_hatch` 中的 `hatch_disabled`。开启后：

- 应用入口不装 `CrashHandler`、不跑看门狗、不做健康判定、不注册内存压力回调（`onTrimMemory` 入口本身只记日志，见 2.7）
- 主界面不再拦去安全模式

等于这套机制不存在，回到上游行为。**不受影响**的是那些「bug 修复」而非逃生机制的部分：设置读取失败降级、坏字段容错、`coerceInputValues`、LaTeX 防线、诊断模式。

三个入口可开关：防崩溃设置页、诊断模式 Tab 4、root 改 `escape_hatch.xml`。

### 2.7 内存压力：只记日志，不显示

`RikkaHubApp` 注册了 `ComponentCallbacks2`，`onTrimMemory` / `onLowMemory` 会调 `LaunchGuard.noteMemoryPressure()`，但它**只记一条 `Log.d`**：

```kotlin
fun noteMemoryPressure(context: Context, level: Int) {
    if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return   // 每次切后台都会来
    Log.d(TAG, "onTrimMemory level=$level")
}
```

早先的版本会累加计数并落盘，在「当前状态」显示「内存告急：N 次」并出一条提醒卡。**已全部删除**：系统喊「内存告急」时应用一个字节都不释放，也没有对应开关或降级动作，提醒用户「系统曾要求释放内存」没有任何可操作性，纯属噪音。

保留这个入口是为了将来做「高压时清 `MarkdownDocumentCache` / LaTeX 缓存」时能直接接上，不用重新接回调。

### 2.8 界面文案

设置页所有说明文案只描述「能做到什么」，不写「不会什么」（关闭一个开关当然不做那件事，写出来是废话）。

| 开关 | 文案 |
|---|---|
| 启用逃生出口（安全模式 / 崩溃捕获 / 启动健康度） | 应用崩溃后自动进入安全模式，可在那里关闭插件、主题、或重置设置避免再次崩溃。 |
| 启用启动健康度检测 | 记录应用启动时是否发生卡死或崩溃，连续出现会自动跳过插件和主题加载。 |
| 主线程卡死探测（看门狗） | 应用启动后 15 秒内，每 2 秒检查一次主线程响应情况，卡住超过设定时长会弹出提示，并记下次数和时长，可进入诊断模式查询具体情况。 |
| 判定为卡死的时长 | 超时未响应，会弹出提示并记录为一次卡顿。 |
| 连续异常时自动进最小模式 | 连续启动异常达到设定次数时，自动跳过插件和主题加载。关掉后只记录和隔离可疑会话。 |
| 诊断模式 | 诊断模式只能用 adb 进入。该密码只影响诊断模式本身，不影响其他功能，并且这里可以无条件设置或清除密码或备份。 |

提醒卡（`LaunchGuard.alerts()`）：

| 标题 | 详情 |
|---|---|
| 检测到主线程卡顿 N 次 | 最长一次卡了 X 秒。说明启动阶段有耗时过长的操作（常见原因：超长消息排版、LaTeX 公式解析、大量插件初始化）。 |
| 连续 N 次启动异常 | 上次退出原因：X。已自动跳过插件和主题加载。 |
| 已隔离 N 个会话 | 这些会话在打开时发生过启动异常，已不再自动打开。可以在下方解除隔离。 |
| 设置读取失败，已临时使用默认设置 | 原设置文件已另存为 settings.corrupt-<时间戳>，可以导出抢救。 |

「上次退出原因」直接显示 `ApplicationExitInfo` 的原始 reason 名（如 `reason_16`、`anr`）与系统给的 description 原文，不做二次映射——排查时原始值比转译更有用。

---

## 三、设置读取失败不再变砖

### 问题

`PreferencesStore.init` 原本在读设置失败时 `Runtime.getRuntime().halt(1)`。作者的判断是对的——注释写明「读不出设置就不能带着占位值继续运行：界面上是一份默认设置，而任何修改都落不了盘」，因为 `persist()` 首次写入是整份全写，带着默认值继续跑会把用户设置全部覆盖。

**但 `halt` 不是未捕获异常** → `CrashHandler` 不执行 → `crashed` 标记永远写不上 → 下次启动走同一条路 → **应用永久打不开，没有任何 UI 出口**。

触发条件比想象中近：

- DataStore 的 `ReplaceFileCorruptionHandler` 只兜 **protobuf 层**损坏
- `toSettings()` 里的 **JSON 解码异常**（`SerializationException`）不是 `CorruptionException`，直接落进 `catch (Throwable)` → halt
- 旧 `SettingsField.read()` 是裸 `decode(stored)`，`JsonInstant` 也没有 `coerceInputValues`

即：**任一字段类型不对、出现 null、或枚举值在新版本被删掉，整份设置永久变砖**。

### 修法

| 位置 | 改动 |
|---|---|
| `PreferencesStore.kt` | 移除 `halt(1)`；把坏文件另存为 `settings.corrupt-<时间戳>` → 用 `MISSING_KEY_DEFAULTS.normalized()` 启动 → 标记 `loadFailed: StateFlow<Boolean>` |
| `SettingsFields.kt` | `read()` 逐字段 `runCatching`，坏字段回落默认值并记日志（坏值仍留盘上，`putSettings` 只写变化字段不主动清） |
| `Json.kt` | `coerceInputValues = true`，null / 未知枚举自动回落 |

---

## 四、LaTeX 渲染防线

> **已回退（`v1.3.3`）**：本节描述的解析预算、`LatexOutcome` 三态、行内「换掉 `MarkdownComponents` 实例强制整段重排」与 `looksLikeLatex` 误判过滤均已移除，只保留单条公式长度上限（行内 500 / 块级 2000）、零风险缓存与去重复解析。本节其余内容仅作历史记录。

### 4.1 根因：`MathParser` 的误判

`$...$` 的识别完全交给 `com.github.rikkahub:markdown`（JetBrains markdown 的 fork）里的 `MathParser`：

```java
private final boolean canOpenInlineMath(Iterator)    // 下一个 token 不能是空白
private final boolean canCloseInlineMath(Iterator)   // 上一个 token 不能是空白
private final Iterator findClosingDollar(Iterator, int, boolean)  // 一路向前扫，跨 EOL
private final boolean isWhitespace(IElementType)
```

类里只引用 `WHITE_SPACE` 和 `HARD_LINE_BREAK`——**没有长度限制、没有换行限制、没有「看起来像 LaTeX」的检查**。

JSON 里 `$` 开头的 token 极常见（MongoDB 操作符 `$gt` / `$set` / `$match`、JSON Schema 的 `$schema` / `$ref`、价格 `"$19.99"`、模板 `${VAR}`）。**任意两个 `$xxx` 之间的全部文本被当成一个行内公式**，jlatexmath 试图把整段 JSON 当 LaTeX 解析 + 排版，在 UI 线程跑到 ANR。

这才是「几万行字符的公式」的真正来源：不是有人写了 2 万字符的 LaTeX，而是两个 `$gt` 夹了 2 万字符的 JSON。

`normalizeLatexDelimiters`（`MarkdownParser.kt`）只保护代码围栏 / 行内代码里的 `\( \)`，**`$` 本身没有任何预过滤**。只有真正在 ```` ``` ```` 或 `` ` `` 里的 JSON 才安全。

### 4.2 四层防线

```
looksLikeLatex 过滤  →  长度上限  →  解析预算  →  Deferred 重试
   挡住误判            挡住超长      挡住「几百个真公式」   保证不永久降级
```

**① `looksLikeLatex(source, allowMultiline)`**

```kotlin
if (source.startsWith("$")) return false          // 两个 $xxx 夹住一大段
if (!allowMultiline && '\n' in source) return false  // 真行内公式不跨行
if ('"' in source) return false
if ('`' in source) return false
if ("://" in source || "=>" in source) return false
return true
```

刻意不检查 `": "`——`\text{a: b}` 会误伤，而 `"key": value` 已被引号那条挡住。误伤面只剩 `\text{"x"}` 这类公式里真带引号的（退化成源码显示，不崩）。

过滤的额外收益：**误判不再消耗解析预算**，把预算留给真公式。

**② 长度上限**：`MAX_INLINE_LATEX_LENGTH = 500`、`MAX_BLOCK_LATEX_LENGTH = 2000`，超限不解析直接显示源码（`MarkdownInline.kt` 在 widgets 为空时用 `MATH_SOURCE_STYLE` 追加源码）。

**③ 解析预算 `LatexParseBudget`**：1 秒窗口最多 40 次实际解析。缓存命中与超长被拒都不消耗预算。

**④ `LatexOutcome` 三态 + 重试**

```kotlin
internal sealed interface LatexOutcome<out T> {
    data class Ready<T>(val value: T) : LatexOutcome<T>
    data object Rejected : LatexOutcome<Nothing>   // 永久不该渲染：超长 / 不像 LaTeX / 解析失败
    data object Deferred : LatexOutcome<Nothing>   // 暂时没排上：预算耗尽，稍后重试
}
```

必须区分这两者：旧实现预算耗尽返回 `null` 会被 `remember` 缓存，公式**永久退化成源码**。

- 块级（`LatexText`）：`remember` 改存 `mutableStateOf`，`Deferred` 时 `LaunchedEffect` 重试，最多 12 次 × 250ms
- 行内（`inlineMathWidgets`）：按消息隔离的 `AtomicInteger` 计数 + `MarkdownBlock` 低频轮询换掉 `MarkdownComponents` 实例强制整段重排。连续 1 秒无变化就停止轮询（无待补公式的消息只唤醒 4 次）
  - 计数必须**按消息隔离**：全局计数会让任意一条消息的推迟把所有可见消息一起重排
  - 不能在 `inlineMathWidgets` 里直接写 Compose state：它在组合阶段被调用，会和读它的 `remember` 死循环

### 4.3 零风险缓存

只缓存**无状态**的结果：

- `processLatex` 结果（纯字符串）
- `assumeLatexSize` 的 `Rect`（**返回副本**，`Rect` 是可变对象）——这个最值：它原本是为量尺寸而完整解析 + 排版一次然后扔掉

LRU：`LinkedHashMap(accessOrder=true)`，256 条 / 20 万字符双上限，单条超 4000 字符不入缓存。

**刻意不缓存 `JLatexMathDrawable` 实例**：`javap` 显示它内部持有 `private final AndroidGraphics2D graphics2D`，而后者有 `private Canvas canvas` 字段和公开的 `setCanvas()`，另有可变 `bounds`。多处共享同一实例依赖「仅主线程、只读使用」这一对第三方库内部实现的隐含假设，不值得冒险。

### 4.4 去重复解析

- `getLatexDrawable` 内部不再重复调 `processLatex`（拆成 private `buildLatexDrawable(processedLatex, ...)` + public 包装保持原语义）
- `processLatex` 改用一次 `matchEntire`（原为 `matches` + `find` 扫两遍），行距正则仅在含 `\\` 时执行
- 4 处 `printStackTrace()` 改为 `Log.w(TAG, "...: ${it.javaClass.simpleName}")`

### 4.5 已知边界

长度上限按**单个公式**设，没有「单条消息所有公式的总字符数」上限。一条消息里有 40 个 2000 字符的块级公式时，首帧可能卡 1–2 秒（不到 ANR 但明显顿）；预算是 40 次/秒、块级重试上限 3 秒，这种极端消息会有部分公式永久显示源码。

---

## 五、adb 诊断模式

### 5.1 入口与前提

```bash
# 未设密码
adb shell am start -n me.rerere.rikkahub.rikkanon/.ui.activity.DiagnosticActivity

# 设了密码（密码别直接写命令里，会进 shell 历史）
adb shell am start -n me.rerere.rikkahub.rikkanon/.ui.activity.DiagnosticActivity --es pin "$(cat ~/.rikka-pin)"
```

- **不注册 launcher intent-filter** → 桌面和应用列表都看不到
- `exported="true"` 是必须的：adb 以 shell UID 运行，非 exported 组件多数 ROM 进不去
- 任意 App 都能启动它，但没 PIN 会立刻 `finish()`；且所有导出 / 删除都要手动点按钮，恶意 App 启动它也导不出东西

**零依赖**：不 inject Koin、不用 DataStore API（避免 `There are multiple DataStores active for the same file`）、不用 Room，全部通过裸文件 / 裸 SQLite / 裸 SharedPreferences 访问。应用起不来时也能进。

### 5.2 四个 Tab

| Tab | 能力 |
|---|---|
| **设置** | 手写 protobuf（`PrefsProto`）解析 `settings.preferences_pb` 全部 key；**单 key 编辑**（写前自动备份到 Documents）；导出 JSON / 导出原文件 |
| **数据库** | 任意 SQL（**含 UPDATE / DELETE**，写语句前自动备份整库）；默认填 `SELECT id, title, length(nodes) AS bytes FROM conversation ORDER BY bytes DESC LIMIT 20`，可直接定位卡死的消息；备份整库 |
| **文件** | `files/` 树 + 各目录 `du` + 逐级进入；任意文件导出；**任意文件 / 目录删除**（含工作区 rootfs） |
| **状态** | `escape_hatch` 摘要、崩溃栈原文、逃生总闸开关、诊断密码设置 / 清除 / 清除全部残留、路径清单 |

导出目标 `Documents/Rikkanon/`，走 MediaStore（Android 10+ 免权限）。

### 5.3 PIN 门禁（`DiagAuth`）

| 项 | 说明 |
|---|---|
| 字符 | **纯数字**；允许空（不设 = 不校验） |
| 存储 | **独立 SQLite** `files/databases/diag_auth.db`，SHA-256 + 16 字节随机盐，不存明文 |
| 为什么不用 Room 主库 | 主库 `version = 31` 且未开启破坏性迁移，加表必须写 Migration，写错会让整个应用起不来 |
| 校验时机 | 应用入口 `DiagAuth.loadOnce()` 读一次库缓存进内存（`@Volatile`），之后诊断模式只比对缓存、不再查库 |
| 兜底 | 内存里没有（Koin 挂了导致 `loadOnce` 没跑）时直接读一次库 |
| 语义 | 只拦诊断模式本身，不影响其他功能 |

**设置与清除均无条件**——PIN 是「想用诊断模式要过这一关」的开关，不是安全锁。理由：这个应用的威胁模型里，拿到解锁手机的人本来就能装插件（`native` / `hook` 权限可反射调用宿主任意代码、读 `Settings.secretKeys` 明文），root 也能 `rm` 掉库，校验当前 PIN 没有意义。

UI 位置：`设置 → 数据设置 → 防崩溃设置 → 诊断模式`。root 兜底：`rm files/databases/diag_auth.db`。

### 5.4 残留

诊断模式自身产生的持久数据**只有 PIN 库**。`DiagnosticActivity` / `PrefsProto` / `SettingsBackup` 全是纯代码不落数据；导出到 `Documents/` 是用户主动点的。

「清除诊断模式全部残留」一键删除 PIN 库（`DiagAuth.deleteDatabase`）+ 全部设置备份（`SettingsBackup.deleteAll`）。清完后 `hasPin() == false`，进诊断模式不需要密码（空密码）。

### 5.5 安全说明

诊断模式能读到 `Settings.secretKeys` 与 `providers` 的**真实密钥明文**，能执行任意 SQL、能删任意文件。这是刻意的：它的价值就是绕过正常 UI 的限制。

对这个应用来说这不扩大攻击面——`PLUGIN_DESIGN.md` 明确写着插件「能力完全开放、使用者自负」，声明 `native` / `hook` 后可「反射调用宿主与系统的任意代码、取得宿主内部任意服务、Hook 任意方法」。装插件的门槛（手机 + 一个 zip）比进诊断模式（电脑 + adb）更低。

唯一保留的保护不是防误操作，而是**破坏性操作前自动备份**（`copyTo` 流式，零内存分配）——让你后悔了能救回来。

---

## 六、升级、关闭与移除

### 6.1 覆盖安装一个不含这些代码的新 APK

**不会静默生效。** 逃生状态全在独立文件里，新 APK 没有任何代码读它们：

| 残留 | 新 APK 读它的代码 | 生效 |
|---|---|---|
| `shared_prefs/escape_hatch.xml`（20+ key） | 无（`LaunchGuard` 已删） | ❌ |
| `files/databases/diag_auth.db` | 无（`DiagAuth` 已删） | ❌ |
| `files/datastore/settings.bak-*` | 无（`SettingsBackup` 已删） | ❌ |
| `settings.preferences_pb` 里 5 个 `launch_guard_*` key | 无（`SETTINGS_FIELDS` 不含） | ❌ |
| `Documents/Rikkanon/` | 无 | ❌ |

`Settings` 在磁盘上是**逐字段 key-value**（不是整体 JSON），删字段后那些 key 成为惰性字段：`putSettings` 只写 `SETTINGS_FIELDS` 里的字段不删其他 key，`toSettings` 也只 fold `SETTINGS_FIELDS`。

**文件会留着**（覆盖安装不清 `filesDir` / `shared_prefs`），从几 KB 到几 MB。普通量产机 + Release APK **无法用 adb 删除**（`run-as` 需 debuggable，`adb root` 需 userdebug）。

**行为变化**：

- 被隔离的会话恢复自动打开（默认「启动时新建会话」为开，影响有限）
- 设置读取失败回到 `halt(1)` —— **建议保留那 3 行降级逻辑**，它与逃生机制无关，是纯 bug 修复

**例外**：`shared_prefs/crash_handler.xml` 的 `crashed` 标记由上游 `CrashHandler` 写。若新 APK 保留了上游的 `CrashHandler` + `SafeModeActivity`（它们来自 baseline commit，不是本轮新增），崩溃后仍会进安全模式——那是上游行为，符合预期。

### 6.2 关闭而不删代码

| 层级 | 效果 |
|---|---|
| 关「启用启动健康度检测」 | 不记坏启动、不跑看门狗、不自动降级、不隔离会话；`CrashHandler` + 安全模式仍在 |
| 关「逃生出口」总闸 | 连 `CrashHandler` 都不装、主界面不拦去安全模式，等于机制不存在 |

### 6.3 彻底移除清单

**删除这 7 个文件**：

```
app/src/main/java/me/rerere/rikkahub/utils/LaunchGuard.kt
app/src/main/java/me/rerere/rikkahub/utils/DiagAuth.kt
app/src/main/java/me/rerere/rikkahub/utils/PrefsProto.kt
app/src/main/java/me/rerere/rikkahub/utils/SettingsBackup.kt
app/src/main/java/me/rerere/rikkahub/utils/CrashHandler.kt              ← 上游的
app/src/main/java/me/rerere/rikkahub/ui/activity/DiagnosticActivity.kt
app/src/main/java/me/rerere/rikkahub/ui/activity/SafeModeActivity.kt    ← 上游的
```

**修改这 6 处**：

| 文件 | 改什么 |
|---|---|
| `RikkaHubApp.kt` | 删 `onCreate` 里逃生入口那一段（`CrashHandler.install` / `LaunchGuard` / `DiagAuth.loadOnce`） |
| `RouteActivity.kt` | 删 `hasCrashed` 检查与 `SafeModeActivity` import |
| `PreferencesStore.kt` | 删 `loadFailed` 与 `LaunchGuard.setSettingsLoadFailed` 调用 |
| `Settings.kt` + `SettingsFields.kt` | 删 5 个 `launchGuard*` 字段及其注册 |
| `SettingPage.kt` + `SettingPreferencesSafetyPage.kt` | 删入口与页面 |
| `AndroidManifest.xml` | 删两个 `<activity>` |

R8 会自动裁掉未引用的类，APK 体积随之下降。

**root 清理残留**：

```bash
su -c 'rm -f /data/data/me.rerere.rikkahub.rikkanon/files/databases/diag_auth.db \
              /data/data/me.rerere.rikkahub.rikkanon/files/datastore/settings.bak-* \
              /data/data/me.rerere.rikkahub.rikkanon/shared_prefs/escape_hatch.xml'
```

---

## 七、致谢与开源协议

与项目一致：**GNU Affero General Public License v3.0 (AGPL-3.0)**。本模块的 `MathParser` 行为分析基于 `com.github.rikkahub:markdown`（JetBrains markdown 的 fork），`JLatexMathDrawable` 内部结构分析基于 `com.github.rikkahub.jlatexmath-android:jlatexmath` 1.5。
