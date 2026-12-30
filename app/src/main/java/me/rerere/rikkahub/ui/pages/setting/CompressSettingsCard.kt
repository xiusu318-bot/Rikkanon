package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.CompressMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.intSettingItem
import me.rerere.rikkahub.ui.components.ui.switchItem

/**
 * 压缩设置：压缩方式（旧压缩 / 文档式 / 段落式）、是否使用对话模型，以及各方式自己的参数。
 * 默认是旧压缩；新方式需要用户自己开。
 */
@Composable
fun CompressSettingsCard(
    settings: Settings,
    onUpdate: (Settings) -> Unit,
) {
    // CardGroup 的内容 lambda 不是 @Composable 上下文，字符串先在这里解析好
    val emptyHint = stringResource(R.string.setting_compress_empty_hint)
    val modeTitle = stringResource(R.string.setting_compress_mode)
    val modeDesc = stringResource(R.string.setting_compress_mode_desc)
    val legacyLabel = stringResource(R.string.setting_compress_mode_legacy)
    val documentLabel = stringResource(R.string.setting_compress_mode_document)
    val segmentLabel = stringResource(R.string.setting_compress_mode_segment)
    val useChatModelTitle = stringResource(R.string.setting_compress_use_chat_model)
    val useChatModelDesc = stringResource(R.string.setting_compress_use_chat_model_desc)
    val targetTokensTitle = stringResource(R.string.setting_compress_target_tokens)
    val targetTokensDesc = stringResource(R.string.setting_compress_target_tokens_desc)
    val docMinCountTitle = stringResource(R.string.setting_compress_doc_min_count)
    val docMaxCountTitle = stringResource(R.string.setting_compress_doc_max_count)
    val docCountDesc = stringResource(R.string.setting_compress_doc_count_desc)
    val docMinTokensTitle = stringResource(R.string.setting_compress_doc_min_tokens)
    val docMaxTokensTitle = stringResource(R.string.setting_compress_doc_max_tokens)
    val docTokensDesc = stringResource(R.string.setting_compress_doc_tokens_desc)
    val maxToolCallsTitle = stringResource(R.string.setting_compress_max_tool_calls)
    val maxToolCallsDesc = stringResource(R.string.setting_compress_max_tool_calls_desc)
    val allowEditTitle = stringResource(R.string.setting_compress_allow_edit_summary)
    val allowEditDesc = stringResource(R.string.setting_compress_allow_edit_summary_desc)
    val segmentTitle = stringResource(R.string.setting_compress_segment_messages)
    val segmentDesc = stringResource(R.string.setting_compress_segment_messages_desc)
    val tokenCostHint = stringResource(R.string.setting_compress_hint_token_cost)

    CardGroup {
        formItem(
            headlineContent = { Text(modeTitle) },
            supportingContent = { Text(modeDesc) },
        ) {
            val modes = listOf(
                CompressMode.LEGACY to legacyLabel,
                CompressMode.DOCUMENT to documentLabel,
                CompressMode.SEGMENT to segmentLabel,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, (mode, label) ->
                    SegmentedButton(
                        selected = settings.compressMode == mode,
                        onClick = { onUpdate(settings.copy(compressMode = mode)) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                    ) {
                        Text(label)
                    }
                }
            }
        }

        switchItem(
            checked = settings.compressUseChatModel,
            onCheckedChange = { onUpdate(settings.copy(compressUseChatModel = it)) },
            headlineContent = { Text(useChatModelTitle) },
            supportingContent = { Text(useChatModelDesc) },
        )

        when (settings.compressMode) {
            CompressMode.LEGACY -> {
                intSettingItem(
                    title = targetTokensTitle,
                    description = targetTokensDesc,
                    value = settings.compressTargetTokens,
                    onValueChange = { onUpdate(settings.copy(compressTargetTokens = it)) },
                )
            }

            CompressMode.SEGMENT -> {
                intSettingItem(
                    title = segmentTitle,
                    description = segmentDesc,
                    value = settings.compressSegmentMessages,
                    onValueChange = { onUpdate(settings.copy(compressSegmentMessages = it.coerceAtLeast(1))) },
                )
                intSettingItem(
                    title = targetTokensTitle,
                    description = targetTokensDesc,
                    value = settings.compressTargetTokens,
                    onValueChange = { onUpdate(settings.copy(compressTargetTokens = it)) },
                )
            }

            CompressMode.DOCUMENT -> {
                switchItem(
                    checked = settings.compressAllowEditSummary,
                    onCheckedChange = { onUpdate(settings.copy(compressAllowEditSummary = it)) },
                    headlineContent = { Text(allowEditTitle) },
                    supportingContent = { Text(allowEditDesc) },
                )
                intSettingItem(
                    title = docMinCountTitle,
                    description = docCountDesc,
                    placeholder = emptyHint,
                    value = settings.compressDocMinCount,
                    onValueChange = { onUpdate(settings.copy(compressDocMinCount = it)) },
                )
                intSettingItem(
                    title = docMaxCountTitle,
                    placeholder = emptyHint,
                    value = settings.compressDocMaxCount,
                    onValueChange = { onUpdate(settings.copy(compressDocMaxCount = it)) },
                )
                intSettingItem(
                    title = docMinTokensTitle,
                    description = docTokensDesc,
                    placeholder = emptyHint,
                    value = settings.compressDocMinTokens,
                    onValueChange = { onUpdate(settings.copy(compressDocMinTokens = it)) },
                )
                intSettingItem(
                    title = docMaxTokensTitle,
                    placeholder = emptyHint,
                    value = settings.compressDocMaxTokens,
                    onValueChange = { onUpdate(settings.copy(compressDocMaxTokens = it)) },
                )
                intSettingItem(
                    title = maxToolCallsTitle,
                    description = maxToolCallsDesc,
                    value = settings.compressMaxToolCalls,
                    onValueChange = { onUpdate(settings.copy(compressMaxToolCalls = it.coerceAtLeast(1))) },
                )
                item(
                    headlineContent = { Text(tokenCostHint) },
                )
            }
        }
    }
}
