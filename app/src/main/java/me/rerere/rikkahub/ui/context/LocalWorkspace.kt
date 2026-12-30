package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf

/**
 * 当前内容所属的工作区 ID, 用于把 Markdown 里引用的 Rootfs 绝对路径 (如 /workspace/out.png) 解析成宿主机文件
 */
val LocalWorkspaceId = compositionLocalOf<String?> { null }

/** 当前会话的工作目录（Rootfs 绝对路径），用于把 Markdown 里的相对文件/图片路径解析到工作区 */
val LocalWorkspaceCwd = compositionLocalOf<String?> { null }
