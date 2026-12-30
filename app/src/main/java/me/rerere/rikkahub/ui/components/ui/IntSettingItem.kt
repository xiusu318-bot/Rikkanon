package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/**
 * 一个「整数设置项」：标题 + 说明 + 数字输入框。
 *
 * 注意：`CardGroup { }` 的内容 lambda 不是 @Composable 上下文，所以这里和 [switchItem] 一样是普通 DSL 函数，
 * 字符串要在进入 CardGroup 之前先解析好传进来。输入框留空表示 0（= 不限制 / 模型自己决定）。
 */
fun CardGroupScope.intSettingItem(
    title: String,
    description: String? = null,
    placeholder: String? = null,
    value: Int,
    onValueChange: (Int) -> Unit,
    // 输入框下面的一行换算提示（可选），用来把大数字读成 K / M
    hint: String? = null,
) {
    formItem(
        headlineContent = { Text(title) },
        supportingContent = description?.let { { Text(it) } },
    ) {
        var input by remember(value) { mutableStateOf(if (value == 0) "" else value.toString()) }
        OutlinedTextField(
            value = input,
            onValueChange = { raw ->
                if (raw.all(Char::isDigit) && raw.length <= 9) {
                    input = raw
                    val parsed = raw.toIntOrNull() ?: 0
                    if (parsed != value) onValueChange(parsed)
                }
            },
            placeholder = placeholder?.let { { Text(it) } },
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            singleLine = true,
        )
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}
