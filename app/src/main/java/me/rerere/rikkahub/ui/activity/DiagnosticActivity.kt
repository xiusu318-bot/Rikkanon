package me.rerere.rikkahub.ui.activity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.db.SQLiteConfiguration
import me.rerere.rikkahub.ui.theme.RikkahubTheme
import me.rerere.rikkahub.utils.CrashHandler
import me.rerere.rikkahub.utils.DiagAuth
import me.rerere.rikkahub.utils.LaunchGuard
import me.rerere.rikkahub.utils.PrefsProto
import me.rerere.rikkahub.utils.SettingsBackup
import java.io.File

private const val TAG = "DiagnosticActivity"

/**
 * 诊断模式。
 *
 * 零依赖：不 inject Koin、不读 DataStore 的 API、不用 Room。所有数据都通过
 * 裸文件 / 裸 SQLite / 裸 SharedPreferences 访问，所以应用起不来时也能进。
 *
 * 入口只有 adb（不注册 launcher intent-filter，桌面看不到）：
 * ```
 * adb shell am start -n me.rerere.rikkahub.rikkanon/.ui.activity.DiagnosticActivity --es pin 1234
 * ```
 */
class DiagnosticActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pin = intent?.getStringExtra("pin")
        if (!DiagAuth.verify(this, pin)) {
            Log.w(TAG, "PIN 校验失败")
            finish()
            return
        }
        setContent {
            RikkahubTheme(ignoreCustomUi = true) {
                DiagnosticScreen()
            }
        }
    }
}

private enum class DiagTab(val title: String) {
    Settings("设置"), Database("数据库"), Files("文件"), Status("状态")
}

@Composable
private fun DiagnosticScreen() {
    val context = LocalContext.current
    var tab by remember { mutableStateOf(DiagTab.Settings) }
    var refresh by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(title = { Text("诊断模式") })
                TabRow(selectedTabIndex = tab.ordinal) {
                    DiagTab.entries.forEach { t ->
                        Tab(
                            selected = tab == t,
                            onClick = { tab = t },
                            text = { Text(t.title) },
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(12.dp),
        ) {
            when (tab) {
                DiagTab.Settings -> SettingsTab(refresh) { refresh++ }
                DiagTab.Database -> DatabaseTab(refresh) { refresh++ }
                DiagTab.Files -> FilesTab(refresh) { refresh++ }
                DiagTab.Status -> StatusTab(refresh) { refresh++ }
            }
        }
    }
}

// ------------------------------------------------------------------ Tab 1：设置

@Composable
private fun SettingsTab(refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val file = remember { SettingsBackup.currentFile(context) }
    val prefs = remember(refresh) { runCatching { PrefsProto.read(file) }.getOrDefault(emptyMap()) }
    var editing by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "${prefs.size} 个键 · ${file.absolutePath}",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    exportToDocuments(context, "settings.json", settingsAsJson(prefs))
                    onChanged()
                },
                modifier = Modifier.weight(1f),
            ) { Text("导出 JSON") }
            OutlinedButton(
                onClick = {
                    backupToDocuments(context, file, "settings.preferences_pb")
                    onChanged()
                },
                modifier = Modifier.weight(1f),
            ) { Text("导出原文件") }
        }

        if (editing != null) {
            val key = editing!!
            OutlinedTextField(
                value = editText,
                onValueChange = { editText = it },
                label = { Text(key) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val original = prefs[key] ?: return@Button
                        val parsed = PrefsProto.parseLike(original, editText) ?: return@Button
                        backupToDocuments(context, file, "settings.preferences_pb")
                        runCatching {
                            PrefsProto.write(file, prefs + (key to parsed))
                        }.onFailure { Log.e(TAG, "write prefs failed", it) }
                        editing = null
                        onChanged()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("保存（已先备份）") }
                OutlinedButton(
                    onClick = { editing = null },
                    modifier = Modifier.weight(1f),
                ) { Text("取消") }
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(prefs.entries.toList(), key = { it.key }) { (key, value) ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(key, style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = PrefsProto.display(value).take(400),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 6,
                    )
                    OutlinedButton(
                        onClick = {
                            editing = key
                            editText = PrefsProto.display(value)
                        }
                    ) { Text("编辑") }
                }
            }
        }
    }
}

private fun settingsAsJson(prefs: Map<String, PrefsProto.Value>): String = buildString {
    append("{\n")
    prefs.entries.forEachIndexed { index, (key, value) ->
        val escaped = PrefsProto.display(value).replace("\\", "\\\\").replace("\"", "\\\"")
        append("  \"$key\": \"$escaped\"")
        if (index != prefs.size - 1) append(",")
        append("\n")
    }
    append("}\n")
}

// ------------------------------------------------------------------ Tab 2：数据库

@Composable
private fun DatabaseTab(refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    val dbFile = remember { File(context.filesDir, "databases/${SQLiteConfiguration.DATABASE_NAME}") }
    var sql by remember { mutableStateOf("SELECT id, title, length(nodes) AS bytes FROM conversation ORDER BY bytes DESC LIMIT 20") }
    var result by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(dbFile.absolutePath, style = MaterialTheme.typography.bodySmall)
        Text(
            text = "库大小：${dbFile.length() / 1024 / 1024} MB",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = sql,
            onValueChange = { sql = it },
            label = { Text("SQL（可写）") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    error = null
                    result = runCatching { runSql(dbFile, sql) }
                        .onFailure { error = it.message }
                        .getOrDefault("")
                    onChanged()
                },
                modifier = Modifier.weight(1f),
            ) { Text("执行") }
            OutlinedButton(
                onClick = {
                    backupToDocuments(context, dbFile, dbFile.name)
                    onChanged()
                },
                modifier = Modifier.weight(1f),
            ) { Text("备份整库") }
        }
        error?.let {
            Text("错误：$it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(modifier = Modifier.weight(1f)) {
            item {
                Text(
                    text = result,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

private fun runSql(dbFile: File, sql: String): String {
    if (!dbFile.exists()) return "数据库文件不存在"
    // 写语句先备份整库
    val isWrite = sql.trimStart().takeWhile { !it.isWhitespace() }.uppercase()
        .let { it.startsWith("UPDATE") || it.startsWith("DELETE") || it.startsWith("INSERT") || it.startsWith("DROP") || it.startsWith("ALTER") }
    if (isWrite) backupToDocuments(null, dbFile, dbFile.name)
    val sb = StringBuilder()
    SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
        if (isWrite) {
            db.execSQL(sql)
            sb.append("已执行写语句（整库已备份到 Documents）\n")
        } else {
            db.rawQuery(sql, null).use { c ->
                val cols = c.columnNames
                sb.append(cols.joinToString(" | ")).append("\n")
                sb.append("-".repeat(40)).append("\n")
                while (c.moveToNext()) {
                    val row = (0 until c.columnCount).joinToString(" | ") { i ->
                        c.getString(i)?.take(200) ?: "NULL"
                    }
                    sb.append(row).append("\n")
                }
                sb.append("\n${c.count} 行")
            }
        }
    }
    return sb.toString()
}

// ------------------------------------------------------------------ Tab 3：文件

@Composable
private fun FilesTab(refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    var sub by remember { mutableStateOf("") }
    val root = remember { context.filesDir }
    val dir = remember(sub, refresh) { File(root, sub) }
    val entries = remember(sub, refresh) {
        dir.listFiles()?.sortedByDescending { it.length() } ?: emptyList()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(dir.absolutePath, style = MaterialTheme.typography.bodySmall)
        Text(
            text = "总占用：${dirSize(dir) / 1024 / 1024} MB",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { sub = sub.substringBeforeLast("/", "").let { if (it == sub) "" else it } },
                enabled = sub.isNotEmpty(),
            ) { Text("上一级") }
            OutlinedButton(
                onClick = { sub = "" },
                enabled = sub.isNotEmpty(),
            ) { Text("根目录") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            items(entries, key = { it.absolutePath }) { f ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = (if (f.isDirectory) "📁 " else "📄 ") + f.name,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (f.isDirectory) "${dirSize(f) / 1024 / 1024}MB" else "${f.length() / 1024}KB",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (f.isDirectory) {
                        OutlinedButton(onClick = { sub = f.relativeTo(root).path }) { Text("进入") }
                    } else {
                        OutlinedButton(onClick = {
                            backupToDocuments(context, f, f.name)
                            onChanged()
                        }) { Text("导出") }
                    }
                    OutlinedButton(onClick = {
                        runCatching { if (f.isDirectory) f.deleteRecursively() else f.delete() }
                        onChanged()
                    }) { Text("删") }
                }
            }
        }
    }
}

private fun dirSize(dir: File): Long = runCatching {
    if (!dir.exists()) 0L
    else dir.walk().filter { it.isFile }.sumOf { it.length() }
}.getOrDefault(0L)

// ------------------------------------------------------------------ Tab 4：状态

@Composable
private fun StatusTab(refresh: Int, onChanged: () -> Unit) {
    val context = LocalContext.current
    var pinInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("—— 逃生出口（escape_hatch）——", style = MaterialTheme.typography.titleSmall)
        Text(LaunchGuard.summary(context), style = MaterialTheme.typography.bodySmall)

        Text("—— 崩溃记录 ——", style = MaterialTheme.typography.titleSmall)
        Text(
            text = CrashHandler.getStackTrace(context) ?: "无",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )

        Text("—— 逃生出口总闸 ——", style = MaterialTheme.typography.titleSmall)
        val hatchDisabled = remember(refresh) { LaunchGuard.isHatchDisabled(context) }
        Text(
            text = if (hatchDisabled) "已彻底关闭（不装崩溃处理器、不跳安全模式）" else "启用中",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    LaunchGuard.setHatchDisabled(context, false)
                    onChanged()
                },
                enabled = hatchDisabled,
                modifier = Modifier.weight(1f),
            ) { Text("启用逃生出口") }
            OutlinedButton(
                onClick = {
                    LaunchGuard.setHatchDisabled(context, true)
                    onChanged()
                },
                enabled = !hatchDisabled,
                modifier = Modifier.weight(1f),
            ) { Text("彻底关闭") }
        }

        Text("—— 诊断密码 ——", style = MaterialTheme.typography.titleSmall)
        val hasPin = remember(refresh) { DiagAuth.hasPin(context) }
        Text(
            text = if (hasPin) "已设置" else "未设置（不校验）",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = pinInput,
            onValueChange = { pinInput = it.filter { c -> c.isDigit() } },
            label = { Text("新 PIN（纯数字）") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    runCatching { DiagAuth.setPin(context, pinInput) }
                        .onFailure { Log.e(TAG, "setPin failed", it) }
                    pinInput = ""
                    onChanged()
                },
                enabled = pinInput.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("设置") }
            OutlinedButton(
                onClick = {
                    DiagAuth.clearPin(context)
                    pinInput = ""
                    onChanged()
                },
                enabled = hasPin,
                modifier = Modifier.weight(1f),
            ) { Text("清除") }
        }

        Text("—— 清除诊断模式残留 ——", style = MaterialTheme.typography.titleSmall)
        Text(
            text = "诊断模式自己产生的持久数据只有 PIN 库（${DiagAuth.dbPath(context)}）。" +
                "清掉之后进诊断模式不需要密码，等于空密码。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = {
                DiagAuth.deleteDatabase(context)
                SettingsBackup.deleteAll(context)
                onChanged()
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("清除 PIN 库 + 全部设置备份") }

        Text("—— 路径 ——", style = MaterialTheme.typography.titleSmall)
        Text(
            text = buildString {
                appendLine("设置文件：${SettingsBackup.currentFile(context).absolutePath}")
                appendLine("设置备份：${SettingsBackup.backups(context).size} 个")
                appendLine("诊断库：${DiagAuth.dbPath(context)}")
                appendLine("filesDir：${context.filesDir.absolutePath}")
            },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

// ------------------------------------------------------------------ 导出工具

private fun exportToDocuments(context: Context, name: String, content: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    runCatching {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Rikkanon")
        }
        val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: return
        context.contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
    }.onFailure { Log.e(TAG, "export failed", it) }
}

private fun backupToDocuments(context: Context?, file: File, name: String) {
    if (!file.exists()) return
    if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        // 没有 Context 时退回到应用内备份目录（runSql 的写操作走这里）
        runCatching {
            val target = File(file.parentFile, "$name.bak-${System.currentTimeMillis()}")
            file.copyTo(target, overwrite = true)
        }
        return
    }
    runCatching {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Rikkanon")
        }
        val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: return
        context.contentResolver.openOutputStream(uri)?.use { out ->
            file.inputStream().use { it.copyTo(out) }
        }
    }.onFailure { Log.e(TAG, "backup failed", it) }
}
