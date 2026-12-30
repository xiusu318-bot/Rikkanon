package me.rerere.rikkahub.ui.components.ai

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.intSettingItem
import me.rerere.rikkahub.ui.components.ui.switchItem
import java.util.Locale

/**
 * 自动压缩设置（助手 / 子代理面板共用）。
 *
 * 开启后每次发请求前检查：上下文消息条数或 token 任一达到上限就自动压缩。
 * 两个上限都可以留空（= 不限制），整体也可以不开。
 */
@Composable
fun AutoCompressSettingsCard(
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit,
) {
    // CardGroup 的内容 lambda 不是 @Composable 上下文，字符串先在这里解析好
    val emptyHint = stringResource(R.string.setting_compress_empty_hint)
    val title = stringResource(R.string.assistant_page_auto_compress)
    val desc = stringResource(R.string.assistant_page_auto_compress_desc)
    val messageLimitTitle = stringResource(R.string.assistant_page_auto_compress_message_limit)
    val tokenLimitTitle = stringResource(R.string.assistant_page_auto_compress_token_limit)
    val tokenLimitDesc = stringResource(R.string.assistant_page_auto_compress_token_limit_desc)
    val keepRecentTitle = stringResource(R.string.assistant_page_auto_compress_keep_recent)
    val keepRecentDesc = stringResource(R.string.assistant_page_auto_compress_keep_recent_desc)

    CardGroup {
        switchItem(
            checked = assistant.autoCompressEnabled,
            onCheckedChange = { onUpdate(assistant.copy(autoCompressEnabled = it)) },
            headlineContent = { Text(title) },
            supportingContent = { Text(desc) },
        )
        if (assistant.autoCompressEnabled) {
            intSettingItem(
                title = messageLimitTitle,
                placeholder = emptyHint,
                value = assistant.autoCompressMessageLimit,
                onValueChange = { onUpdate(assistant.copy(autoCompressMessageLimit = it)) },
            )
            intSettingItem(
                title = tokenLimitTitle,
                description = tokenLimitDesc,
                placeholder = emptyHint,
                value = assistant.autoCompressTokenLimit,
                onValueChange = { onUpdate(assistant.copy(autoCompressTokenLimit = it)) },
                hint = tokenLimitHint(assistant.autoCompressTokenLimit),
            )
            intSettingItem(
                title = keepRecentTitle,
                description = keepRecentDesc,
                value = assistant.autoCompressKeepRecent,
                onValueChange = { onUpdate(assistant.copy(autoCompressKeepRecent = it.coerceAtLeast(0))) },
            )
        }
    }
}

/** 把 token 上限读成 K / M，免得 500000 和 5000000 看岔。 */
private fun tokenLimitHint(value: Int): String? {
    if (value < 1_000) return null
    val (divisor, unit) = if (value >= 1_000_000) 1_000_000.0 to "M" else 1_000.0 to "K"
    val scaled = value / divisor
    val number = if (scaled % 1.0 == 0.0) {
        scaled.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", scaled).trimEnd('0').trimEnd('.')
    }
    return "= $number$unit"
}
