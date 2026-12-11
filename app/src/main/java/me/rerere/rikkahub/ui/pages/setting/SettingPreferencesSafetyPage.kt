package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupValue
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.DiagAuth
import me.rerere.rikkahub.utils.LaunchGuard
import me.rerere.rikkahub.utils.SettingsBackup
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel

/**
 * 启动健康度与逃生出口。
 *
 * 这些开关只影响「检测与自动降级」，不影响安全模式界面本身：
 * 即使全部关掉，崩溃后仍然会进安全模式，那里依然可以手动关插件 / 关界面自定义 / 重置设置。
 */
@Composable
fun SettingPreferencesSafetyPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // 提醒列表只在页面进入时读一次；点「知道了」后递增版本重新读取
    var alertsVersion by remember { mutableIntStateOf(0) }
    var backupVersion by remember { mutableIntStateOf(0) }
    val alerts = remember(alertsVersion) { LaunchGuard.alerts(context) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("防崩溃设置") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 设置内提醒：检测到异常时在页面顶部显示醒目的提示卡
            if (alerts.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        alerts.forEach { alert ->
                            val container = when (alert.level) {
                                LaunchGuard.AlertLevel.Error -> MaterialTheme.colorScheme.errorContainer
                                LaunchGuard.AlertLevel.Warning -> MaterialTheme.colorScheme.tertiaryContainer
                            }
                            val onContainer = when (alert.level) {
                                LaunchGuard.AlertLevel.Error -> MaterialTheme.colorScheme.onErrorContainer
                                LaunchGuard.AlertLevel.Warning -> MaterialTheme.colorScheme.onTertiaryContainer
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = container,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = alert.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = onContainer,
                                        )
                                        Text(
                                            text = alert.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = onContainer,
                                        )
                                    }
                                    TextButton(onClick = {
                                        LaunchGuard.dismissAlert(context, alert.id)
                                        alertsVersion++
                                    }) {
                                        Text("知道了", color = onContainer)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                val hatchDisabled = remember(backupVersion) { LaunchGuard.isHatchDisabled(context) }
                CardGroup {
                    switchItem(
                        checked = !hatchDisabled,
                        onCheckedChange = { LaunchGuard.setHatchDisabled(context, !it) },
                        headlineContent = { Text("启用逃生出口（安全模式 / 崩溃捕获 / 启动健康度）") },
                        supportingContent = {
                            Text("应用崩溃后自动进入安全模式，可在那里关闭插件、主题、或重置设置避免再次崩溃。")
                        },
                    )
                }
            }

            item {
                CardGroup {
                    switchItem(
                        checked = settings.enableLaunchGuard,
                        onCheckedChange = { vm.updateSettings { s -> s.copy(enableLaunchGuard = it) } },
                        headlineContent = { Text("启用启动健康度检测") },
                        supportingContent = {
                            Text("记录应用启动时是否发生卡死或崩溃，连续出现会自动跳过插件和主题加载。")
                        },
                    )
                }
            }

            if (settings.enableLaunchGuard) {
                item {
                    CardGroup {
                        switchItem(
                            checked = settings.launchGuardWatchdog,
                            onCheckedChange = { vm.updateSettings { s -> s.copy(launchGuardWatchdog = it) } },
                            headlineContent = { Text("主线程卡死探测（看门狗）") },
                            supportingContent = {
                                Text("应用启动后${LaunchGuard.HEALTHY_WINDOW_MS / 1000}秒内，每2秒检查一次主线程响应情况，卡住超过设定时长会弹出提示，并记下次数和时长，可进入诊断模式查询具体情况。")
                            },
                        )
                        if (settings.launchGuardWatchdog) {
                            formItem(
                                headlineContent = { Text("判定为卡死的时长") },
                                supportingContent = { Text("超时未响应，会弹出提示并记录为一次卡顿。") },
                                trailingContent = { CardGroupValue("${settings.launchGuardStallTimeoutSec}s") },
                            ) {
                                Slider(
                                    value = settings.launchGuardStallTimeoutSec.toFloat(),
                                    onValueChange = {
                                        vm.updateSettings { s -> s.copy(launchGuardStallTimeoutSec = it.toInt()) }
                                    },
                                    valueRange = 3f..60f,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                item {
                    CardGroup {
                        switchItem(
                            checked = settings.launchGuardAutoMinimalMode,
                            onCheckedChange = { vm.updateSettings { s -> s.copy(launchGuardAutoMinimalMode = it) } },
                            headlineContent = { Text("连续异常时自动进最小模式") },
                            supportingContent = {
                                Text("连续启动异常达到设定次数时，自动跳过插件和主题加载。关掉后只记录和隔离可疑会话。")
                            },
                        )
                        if (settings.launchGuardAutoMinimalMode) {
                            formItem(
                                headlineContent = { Text("连续几次异常才降级") },
                                trailingContent = { CardGroupValue("${settings.launchGuardBadLaunchThreshold}") },
                            ) {
                                Slider(
                                    value = settings.launchGuardBadLaunchThreshold.toFloat(),
                                    onValueChange = {
                                        vm.updateSettings { s -> s.copy(launchGuardBadLaunchThreshold = it.toInt()) }
                                    },
                                    valueRange = 1f..10f,
                                    steps = 8,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                item {
                    CardGroup {
                        formItem(
                            headlineContent = { Text("当前状态") },
                            supportingContent = { Text(LaunchGuard.summary(context)) },
                        ) {}
                        if (LaunchGuard.quarantinedConversations(context).isNotEmpty() ||
                            LaunchGuard.shouldEnterMinimalMode(context)
                        ) {
                            formItem(
                                headlineContent = { Text("解除隔离并退出最小模式") },
                                supportingContent = { Text("清空被隔离的会话名单，并恢复插件与界面自定义的正常加载。") },
                            ) {
                                androidx.compose.material3.OutlinedButton(
                                    onClick = { LaunchGuard.leaveMinimalMode(context) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("解除")
                                }
                            }
                        }
                    }
                }

                // ---- 诊断模式密码 + 清除残留 ----
                item {
                    val hasPin = remember(backupVersion) { DiagAuth.hasPin(context) }
                    var pinInput by remember { mutableStateOf("") }
                    CardGroup(
                        title = { Text("诊断模式") },
                    ) {
                        formItem(
                            headlineContent = { Text(if (hasPin) "已设置密码" else "未设置密码（adb 直接进）") },
                            supportingContent = {
                                Text("诊断模式只能用 adb 进入。该密码只影响诊断模式本身，不影响其他功能，并且这里可以无条件设置或清除密码或备份。")
                            },
                        ) {
                            OutlinedTextField(
                                value = pinInput,
                                onValueChange = { pinInput = it.filter { c -> c.isDigit() } },
                                label = { Text("新密码（纯数字）") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        runCatching { DiagAuth.setPin(context, pinInput) }
                                        pinInput = ""
                                        backupVersion++
                                    },
                                    enabled = pinInput.isNotEmpty(),
                                    modifier = Modifier.weight(1f),
                                ) { Text("设置") }
                                OutlinedButton(
                                    onClick = {
                                        DiagAuth.clearPin(context)
                                        pinInput = ""
                                        backupVersion++
                                    },
                                    enabled = hasPin,
                                    modifier = Modifier.weight(1f),
                                ) { Text("清除") }
                            }
                            OutlinedButton(
                                onClick = {
                                    DiagAuth.deleteDatabase(context)
                                    SettingsBackup.deleteAll(context)
                                    backupVersion++
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("清除诊断模式全部残留（密码库 + 设置备份）") }
                        }
                    }
                }

                // ---- 设置备份管理 ----
                item {
                    val backups = remember(backupVersion) { SettingsBackup.backups(context) }
                    CardGroup(
                        title = { Text("设置备份") },
                    ) {
                        formItem(
                            headlineContent = { Text("${backups.size} 个备份") },
                            supportingContent = {
                                Text(
                                    "位置：${SettingsBackup.displayPath(context)}\n" +
                                        "应用私有目录，文件管理器里看不到。恢复会覆盖当前设置并重启应用。"
                                )
                            },
                        ) {
                            if (backups.isEmpty()) {
                                Text(
                                    text = "还没有备份。在安全模式里点「删除设置文件」或「恢复最近的设置备份」时会自动生成。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    androidx.compose.material3.OutlinedButton(
                                        onClick = {
                                            SettingsBackup.restoreLatest(context)
                                            // DataStore 还活着的话会把文件写回去，必须结束进程
                                            android.os.Handler(android.os.Looper.getMainLooper())
                                                .postDelayed({ Runtime.getRuntime().halt(0) }, 800L)
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("恢复最近的")
                                    }
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                        androidx.compose.material3.OutlinedButton(
                                            onClick = {
                                                backups.firstOrNull()?.let {
                                                    SettingsBackup.exportToDocuments(context, it)
                                                }
                                                backupVersion++
                                            },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("导出到文档")
                                        }
                                    }
                                }
                                androidx.compose.material3.OutlinedButton(
                                    onClick = {
                                        SettingsBackup.deleteAll(context)
                                        backupVersion++
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("删除全部备份")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
