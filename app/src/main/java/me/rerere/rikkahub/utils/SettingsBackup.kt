package me.rerere.rikkahub.utils

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File

private const val TAG = "SettingsBackup"

/**
 * 设置文件（DataStore）的备份 / 恢复。
 *
 * 全是纯文件操作，**不依赖 Koin、不读设置内容、几乎不分配内存**，
 * 所以在安全模式里（Koin 可能压根没起来）也能用。
 *
 * 路径：`<filesDir>/datastore/settings.preferences_pb`，备份是同目录下的 `settings.bak-<时间戳>`。
 * 这个目录是应用私有的，用户在文件管理器里看不到，所以恢复入口必须做在应用内。
 */
object SettingsBackup {
    private const val STORE_NAME = "settings"
    private const val DATASTORE_DIR = "datastore"
    private const val BACKUP_PREFIX = "settings.bak-"

    fun dir(context: Context): File = File(context.filesDir, DATASTORE_DIR)

    fun currentFile(context: Context): File = File(dir(context), "$STORE_NAME.preferences_pb")

    /** 按修改时间倒序：最近的在前。 */
    fun backups(context: Context): List<File> =
        dir(context).listFiles()
            ?.filter { it.isFile && it.name.startsWith(BACKUP_PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** 把当前设置文件备份一份，返回备份文件；没有当前文件时返回 null。 */
    fun backup(context: Context): File? {
        val current = currentFile(context)
        if (!current.exists()) return null
        val target = File(dir(context), "$BACKUP_PREFIX${System.currentTimeMillis()}")
        return runCatching { current.copyTo(target, overwrite = true) }
            .onFailure { Log.e(TAG, "backup failed", it) }
            .getOrNull()
            ?.takeIf { it.exists() }
    }

    /**
     * 用指定的备份覆盖当前设置文件。
     *
     * 覆盖前会先把当前文件另存一份（万一是误操作）。调用方必须在成功后结束进程：
     * DataStore 实例还活着的话会把文件写回去。
     */
    fun restore(context: Context, backup: File): Boolean {
        if (!backup.exists()) return false
        val current = currentFile(context)
        backup(context) // 先留一份当前状态
        return runCatching {
            current.delete()
            backup.copyTo(current, overwrite = true)
            true
        }.onFailure { Log.e(TAG, "restore failed", it) }.getOrDefault(false)
    }

    fun restoreLatest(context: Context): Boolean =
        backups(context).firstOrNull()?.let { restore(context, it) } ?: false

    fun deleteAll(context: Context) {
        backups(context).forEach { runCatching { it.delete() } }
    }

    /** 导出到 Documents/Rikkanon（Android 10+ 走 MediaStore，无需权限）。 */
    fun exportToDocuments(context: Context, backup: File): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, backup.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Rikkanon")
            }
            val uri = context.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
                ?: return false
            context.contentResolver.openOutputStream(uri)?.use { out ->
                backup.inputStream().use { it.copyTo(out) }
            } ?: return false
            true
        }.onFailure { Log.e(TAG, "export failed", it) }.getOrDefault(false)
    }

    /** 备份目录的可读路径，给界面显示用。 */
    fun displayPath(context: Context): String = dir(context).absolutePath
}
