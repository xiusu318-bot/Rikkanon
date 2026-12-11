package me.rerere.rikkahub.ui.activity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.NetworkSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.LaunchGuard
import me.rerere.rikkahub.utils.SettingsBackup
import org.koin.android.ext.android.inject
import kotlin.uuid.Uuid

private const val TAG = "SafeModeActivity"

/**
 * 只重置「界面与行为」类设置，**保留用户的数据资产**：
 * 助手、提供商（含 API Key）、密钥代名词、提示词预设、世界书、快捷消息、模式注入、
 * MCP 服务器、搜索/TTS/ASR/媒体生成渠道、备份配置、自定义主题与界面自定义预设。
 *
 * 那些是用户花时间配出来的东西，不该被「重置设置」清掉。
 */
private fun Settings.resetBehaviorOnly(): Settings = copy(
    dynamicColor = true,
    themeId = PresetThemes[0].id,
    developerMode = false,
    displaySetting = DisplaySetting(),
    networkSetting = NetworkSetting(),
    enableAutoTitle = true,
    enableSuggestion = true,
    enableAdvancedPrompt = true,
    enableCustomUi = false,
    enableSecretKeyAlias = false,
    webServerEnabled = false,
    // 启动健康度那几个开关不动：逃生时不要把逃生机制自己关掉
)

class SafeModeActivity : ComponentActivity() {
    private val settingsStore by inject<SettingsStore>()

    /**
     * Koin 可能压根没起来（堆紧张时 startKoin 失败），这时访问 [settingsStore] 会抛。
     * 页面必须能起来，所以解析失败就退化成 null：依赖设置的那几个按钮隐藏，
     * 其余（崩溃栈、逃生开关、删除设置文件）全部不依赖 Koin，照常可用。
     */
    private val settingsStoreOrNull: SettingsStore? by lazy { runCatching { settingsStore }.getOrNull() }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stackTrace = CrashHandler.getStackTrace(this)
        CrashHandler.clearCrashed(this)
        enableEdgeToEdge()
        setContent {
            RikkahubTheme(ignoreCustomUi = true) {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val store = remember { settingsStoreOrNull }
                val settings by remember(store) {
                    store?.settingsFlow ?: MutableStateFlow<Settings?>(null)
                }.collectAsStateWithLifecycle()
                var showAssistantPicker by remember { mutableStateOf(false) }

                fun enterApp() {
                    // 用户已经做过选择了：不再拦他。保留他刚设的降级开关。
                    LaunchGuard.dismissSafeModePrompt(context)
                    startActivity(Intent(this@SafeModeActivity, RouteActivity::class.java))
                    finish()
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TopAppBar(title = { Text(stringResource(R.string.safe_mode_title)) })
                    }
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.safe_mode_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // ---- 逃生出口（全部不依赖 Koin）----
                        Text(
                            text = LaunchGuard.summary(context),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (CrashHandler.isOom(context)) {
                            Text(
                                text = "上次是内存耗尽（OOM）退出的：多半是某条超大消息或超大会话把堆撑爆。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }

                        Button(
                            onClick = { enterApp() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(stringResource(R.string.safe_mode_enter_app))
                        }

                        OutlinedButton(
                            onClick = {
                                LaunchGuard.enterMinimalMode(context)
                                enterApp()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("关掉插件与界面自定义后进入")
                        }

                        OutlinedButton(
                            onClick = {
                                context.writeStringPreference("lastConversationId", null)
                                LaunchGuard.clearQuarantine(context)
                                enterApp()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("不再自动打开上次会话后进入")
                        }

                        // ---- 依赖设置的两项：Koin 起不来时隐藏 ----
                        if (store == null) {
                            Text(
                                text = "设置模块未能加载，助手切换与设置重置不可用。可以用下面的「删除设置文件」。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            if (settings?.enableCustomUi == true) {
                                Text(
                                    text = "崩溃时「界面自定义」处于开启状态，可能是主题引起的。可以先关闭它再进入。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            store.update { it.copy(enableCustomUi = false) }
                                            enterApp()
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("关闭界面自定义后进入")
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        store.update { it.resetBehaviorOnly() }
                                        enterApp()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("只重置界面与行为设置（保留助手 / 密钥 / 预设）")
                            }

                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        store.update { it.copy(enableLaunchGuard = false) }
                                        LaunchGuard.setEnabled(context, false)
                                        enterApp()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("关闭启动健康度检测后进入")
                            }
                        }

                        // ---- 设置备份：不依赖 Koin ----
                        val backupCount = SettingsBackup.backups(context).size
                        Text(
                            text = "设置备份：$backupCount 个\n位置：${SettingsBackup.displayPath(context)}\n" +
                                "（应用私有目录，文件管理器里看不到；恢复入口就在这里和设置页）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (backupCount > 0) {
                            OutlinedButton(
                                onClick = {
                                    SettingsBackup.restoreLatest(context)
                                    // DataStore 实例还活着的话会把文件写回去，必须结束进程
                                    window.decorView.postDelayed({ Runtime.getRuntime().halt(0) }, 800L)
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("恢复最近的设置备份（应用会重启）")
                            }
                        }

                        // ---- 最后手段：零内存分配，Koin 起不来时也能用 ----
                        OutlinedButton(
                            onClick = {
                                SettingsBackup.backup(context)
                                runCatching { SettingsBackup.currentFile(context).delete() }
                                    .onFailure { Log.e(TAG, "failed to delete settings file", it) }
                                // 删完结束进程：DataStore 实例还活着的话可能把文件写回来
                                window.decorView.postDelayed({ Runtime.getRuntime().halt(0) }, 800L)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("删除设置文件（先备份，应用会重启）")
                        }

                        if (stackTrace != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.safe_mode_crash_report),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("crash", stackTrace))
                                    }
                                ) {
                                    Text(stringResource(R.string.safe_mode_copy))
                                }
                            }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp, max = 320.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Text(
                                    text = stackTrace,
                                    modifier = Modifier
                                        .padding(12.dp)
                                        .verticalScroll(rememberScrollState())
                                        .horizontalScroll(rememberScrollState()),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }

                if (showAssistantPicker && settings != null) {
                    AssistantPickerSheet(
                        settings = settings!!,
                        onAssistantSelected = { assistantId ->
                            scope.launch { store?.selectAssistant(assistantId) }
                            context.writeStringPreference("lastConversationId", null)
                            showAssistantPicker = false
                        },
                        onDismiss = { showAssistantPicker = false }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantPickerSheet(
    settings: Settings,
    onAssistantSelected: (Uuid) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    var selectedTagIds by remember { mutableStateOf(emptySet<Uuid>()) }
    val filteredAssistants = remember(settings.assistants, selectedTagIds) {
        if (selectedTagIds.isEmpty()) settings.assistants
        else settings.assistants.filter { it.tags.any { id -> id in selectedTagIds } }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.8f)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.safe_mode_assistants),
                style = MaterialTheme.typography.titleLarge
            )

            if (settings.assistantTags.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(settings.assistantTags, key = { it.id }) { tag ->
                        FilterChip(
                            onClick = {
                                selectedTagIds = if (tag.id in selectedTagIds) {
                                    selectedTagIds - tag.id
                                } else {
                                    selectedTagIds + tag.id
                                }
                            },
                            label = { Text(tag.name) },
                            selected = tag.id in selectedTagIds,
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredAssistants, key = { it.id }) { assistant ->
                    val checked = assistant.id == settings.assistantId
                    Card(
                        onClick = {
                            scope.launch {
                                sheetState.hide()
                                onAssistantSelected(assistant.id)
                            }
                        },
                        modifier = Modifier.animateItem(),
                    ) {
                        Text(
                            text = assistant.name.ifEmpty { stringResource(R.string.safe_mode_default_assistant) },
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        }
    }
}
