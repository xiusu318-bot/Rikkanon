package me.rerere.rikkahub.utils

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

private const val TAG = "DiagAuth"

/**
 * 诊断模式的 PIN 门禁。
 *
 * 存在**独立的 SQLite 文件**（`files/databases/diag_auth.db`）里，刻意不碰 Room 主库：
 * 主库 `version = 31` 且没开破坏性迁移，加表必须写 Migration，写错会让整个 App 起不来。
 * 独立文件还能让 root 下 `rm` 直接清空。
 *
 * 只存 SHA-256(salt + PIN)，不存明文。PIN 只允许数字；不设 PIN 时不校验。
 *
 * 校验只在**进程内缓存**：应用入口读一次库，之后诊断模式只比对内存里的 hash，不再查库。
 */
object DiagAuth {
    private const val DB_NAME = "diag_auth.db"
    private const val TABLE = "diag_auth"

    @Volatile
    private var cachedSalt: ByteArray? = null

    @Volatile
    private var cachedHash: ByteArray? = null

    @Volatile
    private var loaded = false

    private fun dbFile(context: Context): File =
        File(context.filesDir, "databases/$DB_NAME").also { it.parentFile?.mkdirs() }

    private fun open(context: Context): SQLiteDatabase? = runCatching {
        SQLiteDatabase.openDatabase(
            dbFile(context).absolutePath,
            null,
            SQLiteDatabase.CREATE_IF_NECESSARY,
        )
    }.onFailure { Log.w(TAG, "open failed", it) }.getOrNull()

    private fun ensureTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS $TABLE (" +
                "id INTEGER PRIMARY KEY CHECK (id = 1), " +
                "salt TEXT NOT NULL, hash TEXT NOT NULL, updated_at INTEGER NOT NULL)"
        )
    }

    /** 应用入口调一次：把库里的 salt / hash 读进内存，之后不再查库。 */
    fun loadOnce(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching {
                open(context)?.use { db ->
                    ensureTable(db)
                    db.rawQuery("SELECT salt, hash FROM $TABLE WHERE id = 1", null).use { c ->
                        if (c.moveToFirst()) {
                            cachedSalt = Base64.decode(c.getString(0), Base64.NO_WRAP)
                            cachedHash = Base64.decode(c.getString(1), Base64.NO_WRAP)
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "loadOnce failed", it) }
            loaded = true
        }
    }

    /** 内存里没有（Koin 挂了导致 loadOnce 没跑）时兜底直接读一次库。 */
    private fun ensureLoaded(context: Context) {
        if (!loaded) loadOnce(context)
    }

    fun hasPin(context: Context): Boolean {
        ensureLoaded(context)
        return cachedHash != null
    }

    /** 校验传入的 PIN。空 PIN 等于没设过，直接放行。 */
    fun verify(context: Context, pin: String?): Boolean {
        ensureLoaded(context)
        val hash = cachedHash ?: return true
        val salt = cachedSalt ?: return true
        if (pin.isNullOrEmpty()) return false
        return constantTimeEquals(sha256(salt + pin.toByteArray()), hash)
    }

    /** 设置或修改 PIN。传空字符串表示清除。 */
    fun setPin(context: Context, pin: String) {
        require(pin.all { it.isDigit() }) { "PIN 只能是数字" }
        open(context)?.use { db ->
            ensureTable(db)
            if (pin.isEmpty()) {
                db.execSQL("DELETE FROM $TABLE")
                cachedSalt = null
                cachedHash = null
            } else {
                val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val hash = sha256(salt + pin.toByteArray())
                db.execSQL(
                    "INSERT OR REPLACE INTO $TABLE (id, salt, hash, updated_at) VALUES (1, ?, ?, ?)",
                    arrayOf(
                        Base64.encodeToString(salt, Base64.NO_WRAP),
                        Base64.encodeToString(hash, Base64.NO_WRAP),
                        System.currentTimeMillis(),
                    )
                )
                cachedSalt = salt
                cachedHash = hash
            }
        }
        loaded = true
    }

    fun clearPin(context: Context) = setPin(context, "")

    /**
     * 彻底删掉诊断密码库文件 + 清内存缓存。
     *
     * 效果和 [clearPin] 一样（之后进诊断模式不需要 PIN），区别只是不留那个几 KB 的空表文件。
     * 下次 [loadOnce] 会 `CREATE TABLE IF NOT EXISTS` 重建一个空表。
     */
    fun deleteDatabase(context: Context): Boolean {
        cachedSalt = null
        cachedHash = null
        loaded = true
        return runCatching { dbFile(context).delete() }
            .onFailure { Log.w(TAG, "deleteDatabase failed", it) }
            .getOrDefault(false)
    }

    fun dbPath(context: Context): String = dbFile(context).absolutePath

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }
}
