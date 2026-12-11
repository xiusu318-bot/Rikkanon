package me.rerere.rikkahub.ui.pages.setting

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.rerere.ai.core.MessageRole
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.PencilEdit02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.PromptBlock
import me.rerere.rikkahub.data.model.TASK_CONTENT_IDENTIFIER
import me.rerere.rikkahub.data.model.TaskPromptDefaults
import me.rerere.rikkahub.data.model.TaskPromptKind
import me.rerere.rikkahub.data.model.TaskPromptPreset
import me.rerere.rikkahub.data.model.TaskPromptSet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.longPressReorder
import me.rerere.rikkahub.ui.custom.UISwitch
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.Select
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.uuid.Uuid

@StringRes
fun TaskPromptKind.titleRes(): Int = when (this) {
    TaskPromptKind.TITLE -> R.string.task_prompt_kind_title
    TaskPromptKind.SUGGESTION -> R.string.task_prompt_kind_suggestion
    TaskPromptKind.TRANSLATE -> R.string.task_prompt_kind_translate
    TaskPromptKind.OCR -> R.string.task_prompt_kind_ocr
    TaskPromptKind.COMPRESS_LEGACY -> R.string.task_prompt_kind_compress_legacy
    TaskPromptKind.COMPRESS_SEGMENT -> R.string.task_prompt_kind_compress_segment
    TaskPromptKind.COMPRESS_DOCUMENT -> R.string.task_prompt_kind_compress_document
}

@StringRes
fun TaskPromptKind.variablesRes(): Int = when (this) {
    TaskPromptKind.TITLE, TaskPromptKind.SUGGESTION -> R.string.task_prompt_vars_title
    TaskPromptKind.TRANSLATE -> R.string.task_prompt_vars_translate
    TaskPromptKind.OCR -> R.string.task_prompt_vars_ocr
    TaskPromptKind.COMPRESS_LEGACY, TaskPromptKind.COMPRESS_SEGMENT -> R.string.task_prompt_vars_compress
    TaskPromptKind.COMPRESS_DOCUMENT -> R.string.task_prompt_vars_document
}

/**
 * 某个任务的提示词预设管理。
 *
 * 界面与交互对齐「高级提示词 → 提示词组装」那一套：预设下拉 + ⋮ 菜单、块卡片（📌 固定块 / 📝 普通块、
 * 名称 + 角色徽章 + 内容预览 + 启用开关）、长按拖拽排序、底部悬浮「添加块」。
 * 高级提示词的代码一点没动，这里只是复刻它的样子。
 */
@Composable
fun TaskPromptEditorDialog(
    kind: TaskPromptKind,
    set: TaskPromptSet,
    onUpdate: (TaskPromptSet) -> Unit,
    onDismiss: () -> Unit,
) {
    val presets = set.presets.ifEmpty { listOf(TaskPromptDefaults.defaultPreset(kind)) }
    val preset = presets.firstOrNull { it.id == set.selectedId } ?: presets.first()

    var editingBlockId by remember { mutableStateOf<Uuid?>(null) }
    var showNewDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var toolbarExpanded by rememberSaveable { mutableStateOf(true) }
    var blocks by remember(preset.id) { mutableStateOf(preset.blocks) }

    fun commit(newBlocks: List<PromptBlock>) {
        blocks = newBlocks
        val updated = preset.copy(blocks = newBlocks)
        val next = if (set.presets.any { it.id == preset.id }) {
            set.presets.map { if (it.id == preset.id) updated else it }
        } else {
            listOf(updated)
        }
        onUpdate(set.copy(presets = next, selectedId = preset.id))
    }

    val lazyListState = remember(preset.id) { LazyListState() }
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        if (from.index in blocks.indices && to.index in blocks.indices) {
            commit(blocks.toMutableList().apply { add(to.index, removeAt(from.index)) })
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(stringResource(kind.titleRes())) },
                            navigationIcon = {
                                IconButton(onClick = onDismiss) {
                                    Icon(HugeIcons.Cancel01, contentDescription = null)
                                }
                            },
                        )
                    },
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // 顶部预设控制栏：下拉 + ⋮ 菜单（和高级提示词那套一样）
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Select(
                                options = presets,
                                selectedOption = preset,
                                onOptionSelected = { onUpdate(set.copy(selectedId = it.id)) },
                                optionToString = { "${it.name} (${it.blocks.count { b -> b.enabled }}/${it.blocks.size})" },
                                modifier = Modifier.weight(1f),
                            )
                            ItemActionMenu(
                                actions = buildList {
                                    add(
                                        ItemAction(
                                            text = stringResource(R.string.task_prompt_preset_new),
                                            icon = HugeIcons.Add01,
                                            onClick = { showNewDialog = true },
                                        )
                                    )
                                    add(
                                        ItemAction(
                                            text = stringResource(R.string.task_prompt_preset_rename),
                                            icon = HugeIcons.PencilEdit02,
                                            onClick = { showRenameDialog = true },
                                        )
                                    )
                                    if (presets.size > 1) {
                                        add(
                                            ItemAction(
                                                text = stringResource(R.string.task_prompt_preset_delete),
                                                icon = HugeIcons.Delete01,
                                                destructive = true,
                                                onClick = { showDeleteDialog = true },
                                            )
                                        )
                                    }
                                }
                            )
                        }

                        Text(
                            text = stringResource(kind.variablesRes()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        LazyColumn(
                            state = lazyListState,
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp),
                        ) {
                            items(blocks, key = { it.id }) { block ->
                                ReorderableItem(reorderableState, key = block.id) { isDragging ->
                                    TaskBlockRow(
                                        block = block,
                                        onClick = { editingBlockId = block.id },
                                        onToggleEnabled = { enabled ->
                                            commit(blocks.map { if (it.id == block.id) it.copy(enabled = enabled) else it })
                                        },
                                        modifier = longPressReorder(isDragging, enabled = blocks.size > 1),
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalFloatingToolbar(
                    expanded = toolbarExpanded,
                    colors = CustomColors.floatingToolbarColors,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 16.dp),
                ) {
                    Button(
                        onClick = {
                            commit(
                                blocks + PromptBlock(
                                    identifier = "block${blocks.size + 1}",
                                    name = "自定义块",
                                    enabled = true,
                                    role = MessageRole.USER,
                                    content = "",
                                )
                            )
                        }
                    ) {
                        Icon(HugeIcons.Add01, contentDescription = null)
                        AnimatedVisibility(visible = toolbarExpanded) {
                            Text(stringResource(R.string.task_prompt_block_add), modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }
    }

    editingBlockId?.let { id ->
        val block = blocks.firstOrNull { it.id == id }
        if (block != null) {
            TaskBlockEditDialog(
                initialBlock = block,
                onDismiss = { editingBlockId = null },
                onSave = { updated ->
                    commit(blocks.map { if (it.id == updated.id) updated else it })
                },
                onDelete = if (block.identifier == TASK_CONTENT_IDENTIFIER) null else {
                    {
                        commit(blocks.filterNot { it.id == block.id })
                        editingBlockId = null
                    }
                },
            )
        }
    }

    if (showNewDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewDialog = false },
            title = { Text(stringResource(R.string.task_prompt_preset_new)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.task_prompt_preset_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val created = TaskPromptDefaults.defaultPreset(kind).copy(
                        id = Uuid.random(),
                        name = name.ifBlank { "新预设" },
                    )
                    onUpdate(set.copy(presets = presets + created, selectedId = created.id))
                    showNewDialog = false
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showNewDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showRenameDialog) {
        var name by remember { mutableStateOf(preset.name) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(stringResource(R.string.task_prompt_preset_rename)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.task_prompt_preset_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val updated = preset.copy(name = name.ifBlank { preset.name }, blocks = blocks)
                    onUpdate(
                        set.copy(
                            presets = presets.map { if (it.id == preset.id) updated else it },
                            selectedId = preset.id,
                        )
                    )
                    showRenameDialog = false
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.task_prompt_preset_delete)) },
            text = { Text(preset.name) },
            confirmButton = {
                TextButton(onClick = {
                    val rest = presets.filterNot { it.id == preset.id }
                    onUpdate(set.copy(presets = rest, selectedId = rest.first().id))
                    showDeleteDialog = false
                }) { Text(stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** 块卡片：和高级提示词的块卡片一个样子（📌 固定块 / 📝 普通块、名称 + 角色徽章、内容预览、启用开关）。 */
@Composable
private fun TaskBlockRow(
    block: PromptBlock,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isMarker = block.identifier == TASK_CONTENT_IDENTIFIER
    val containerColor = if (isMarker) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (isMarker) "📌" else "📝",
                style = MaterialTheme.typography.titleMedium,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val roleBadge = when {
                    block.jsonMode -> "JSON"
                    block.blankRole -> "？"
                    block.role == MessageRole.SYSTEM -> "系统"
                    block.role == MessageRole.USER -> "用户"
                    block.role == MessageRole.ASSISTANT -> "AI"
                    else -> block.role.name
                }
                val badge = if (isMarker) " [内置 · $roleBadge]" else " [$roleBadge]"
                Text(
                    text = block.name.ifBlank { block.identifier.ifBlank { "未命名块" } } + badge,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isMarker) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val preview = if (block.jsonMode) {
                    block.rawJson.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                } else {
                    block.content.lineSequence().firstOrNull()?.trim().orEmpty()
                }
                Text(
                    text = when {
                        isMarker -> stringResource(R.string.task_prompt_content_marker_short)
                        preview.isNotEmpty() -> preview
                        block.jsonMode -> "（点击编辑 JSON）"
                        else -> "（点击编辑内容）"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            UISwitch(checked = block.enabled, onCheckedChange = onToggleEnabled)
        }
    }
}

private enum class TaskBlockRoleOption { SYSTEM, USER, ASSISTANT, BLANK }

/** 块编辑弹窗：只留任务预设用得到的字段（名称 / 启用 / 角色 / 空白角色 / JSON 模式 / 内容）。 */
@Composable
private fun TaskBlockEditDialog(
    initialBlock: PromptBlock,
    onDismiss: () -> Unit,
    onSave: (PromptBlock) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val isMarker = initialBlock.identifier == TASK_CONTENT_IDENTIFIER

    var name by remember(initialBlock.id) { mutableStateOf(initialBlock.name) }
    var enabled by remember(initialBlock.id) { mutableStateOf(initialBlock.enabled) }
    var jsonMode by remember(initialBlock.id) { mutableStateOf(!isMarker && initialBlock.jsonMode) }
    var content by remember(initialBlock.id) {
        mutableStateOf(if (initialBlock.jsonMode) initialBlock.rawJson else initialBlock.content)
    }
    var roleOption by remember(initialBlock.id) {
        mutableStateOf(
            when {
                initialBlock.blankRole -> TaskBlockRoleOption.BLANK
                initialBlock.role == MessageRole.USER -> TaskBlockRoleOption.USER
                initialBlock.role == MessageRole.ASSISTANT -> TaskBlockRoleOption.ASSISTANT
                else -> TaskBlockRoleOption.SYSTEM
            }
        )
    }

    val roleOptions = TaskBlockRoleOption.entries

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isMarker) stringResource(R.string.task_prompt_content_marker) else stringResource(R.string.task_prompt_block_name)
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!isMarker) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text(stringResource(R.string.task_prompt_block_name)) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                        )
                        UISwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }

                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        roleOptions.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = roleOption == option,
                                onClick = { roleOption = option },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = roleOptions.size),
                                enabled = !jsonMode,
                            ) {
                                Text(
                                    when (option) {
                                        TaskBlockRoleOption.SYSTEM -> "系统"
                                        TaskBlockRoleOption.USER -> "用户"
                                        TaskBlockRoleOption.ASSISTANT -> "AI"
                                        TaskBlockRoleOption.BLANK -> "？"
                                    }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.task_prompt_block_json_mode),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        UISwitch(checked = jsonMode, onCheckedChange = { jsonMode = it })
                    }
                }

                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text(if (jsonMode) "JSON" else stringResource(R.string.task_prompt_block_content)) },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 12,
                    enabled = !isMarker,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    initialBlock.copy(
                        name = if (isMarker) initialBlock.name else name,
                        enabled = enabled,
                        role = when (roleOption) {
                            TaskBlockRoleOption.SYSTEM -> MessageRole.SYSTEM
                            TaskBlockRoleOption.USER -> MessageRole.USER
                            TaskBlockRoleOption.ASSISTANT -> MessageRole.ASSISTANT
                            TaskBlockRoleOption.BLANK -> initialBlock.role
                        },
                        blankRole = roleOption == TaskBlockRoleOption.BLANK && !jsonMode,
                        jsonMode = jsonMode,
                        content = if (jsonMode) "" else content,
                        rawJson = if (jsonMode) content else "",
                    )
                )
                onDismiss()
            }) { Text(stringResource(R.string.confirm)) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text(stringResource(R.string.task_prompt_delete)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
