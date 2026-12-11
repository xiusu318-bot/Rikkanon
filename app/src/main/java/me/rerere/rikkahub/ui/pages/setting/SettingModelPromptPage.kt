package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.ai.core.ReasoningLevel
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.TaskPromptDefaults
import me.rerere.rikkahub.data.model.TaskPromptKind
import me.rerere.rikkahub.ui.components.ai.ReasoningButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope

/**
 * 提示词页：每种任务（标题 / 建议词 / 翻译 / OCR / 三种压缩）一张入口卡片，
 * 点进去是该任务的提示词预设管理（块 + 任务内容标记块）。
 *
 * 任务预设和高级提示词预设互不影响：这里不读也不改高级提示词的任何代码，
 * 高级提示词没打开时也照常工作。
 */
@Composable
internal fun PromptSettingsPage(settings: Settings, vm: SettingVM, contentPadding: PaddingValues) {
    var editingKind by remember { mutableStateOf<TaskPromptKind?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            CardGroup {
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_page_thinking_budget)) },
                    trailingContent = {
                        ReasoningButton(
                            reasoningLevel = ReasoningLevel.fromBudgetTokens(settings.translateThinkingBudget),
                            onUpdateReasoningLevel = {
                                vm.updateSettings { latest -> latest.copy(translateThinkingBudget = it.budgetTokens) }
                            },
                        )
                    },
                )
            }
        }
        item {
            CardGroup {
                TaskPromptKind.entries.forEach { kind ->
                    taskPromptItem(kind = kind, settings = settings, onClick = { editingKind = kind })
                }
            }
        }
    }

    editingKind?.let { kind ->
        val set = settings.taskPromptSets.firstOrNull { it.task == kind.id }
            ?: TaskPromptDefaults.defaultSet(kind)
        TaskPromptEditorDialog(
            kind = kind,
            set = set,
            onUpdate = { updated ->
                vm.updateSettings { latest ->
                    latest.copy(
                        taskPromptSets = latest.taskPromptSets.filterNot { it.task == kind.id } + updated
                    )
                }
            },
            onDismiss = { editingKind = null },
        )
    }
}

private fun CardGroupScope.taskPromptItem(
    kind: TaskPromptKind,
    settings: Settings,
    onClick: () -> Unit,
) = item(
    onClick = onClick,
    headlineContent = { Text(stringResource(kind.titleRes())) },
    supportingContent = {
        val preset = settings.taskPromptSets.firstOrNull { it.task == kind.id }?.selected
        Text(
            text = preset?.let {
                "${it.name} · ${stringResource(R.string.task_prompt_blocks_count, it.blocks.size)}"
            }.orEmpty(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    },
    trailingContent = {
        Icon(
            HugeIcons.ArrowRight01,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    },
)
