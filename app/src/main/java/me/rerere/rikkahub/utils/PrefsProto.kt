package me.rerere.rikkahub.utils

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * DataStore Preferences 的 protobuf 读写。
 *
 * 诊断模式**不能用 DataStore 的 API**：应用正常运行时 `SettingsStore` 已经持有一个实例，
 * 再 create 一个指向同一文件会抛「There are multiple DataStores active for the same file」。
 * 所以这里手写最小 protobuf 编解码，直接操作文件字节。
 *
 * 格式（androidx.datastore.preferences）：
 * ```
 * Preferences { repeated Preference preferences = 1; }
 * Preference  { string name = 1; Value value = 2; }
 * Value       { oneof { bool boolean=1; float float=2; int32 integer=3;
 *                        int64 long=4; string string=5; StringSet string_set=6; } }
 * StringSet   { repeated string strings = 1; }
 * ```
 */
object PrefsProto {

    sealed interface Value {
        data class Bool(val v: kotlin.Boolean) : Value
        data class Flt(val v: kotlin.Float) : Value
        data class I32(val v: kotlin.Int) : Value
        data class I64(val v: kotlin.Long) : Value
        data class Str(val v: String) : Value
        data class StrSet(val v: List<String>) : Value
    }

    fun read(file: File): Map<String, Value> {
        if (!file.exists()) return emptyMap()
        val bytes = file.readBytes()
        val result = LinkedHashMap<String, Value>()
        val reader = Reader(bytes)
        while (reader.hasMore()) {
            val tag = reader.readVarint().toInt()
            val field = tag ushr 3
            val wire = tag and 0x7
            if (field == 1 && wire == 2) {
                val pref = Reader(reader.readBytes())
                var name: String? = null
                var value: Value? = null
                while (pref.hasMore()) {
                    val t = pref.readVarint().toInt()
                    when (t ushr 3) {
                        1 -> name = String(pref.readBytes(), Charsets.UTF_8)
                        2 -> value = readValue(Reader(pref.readBytes()))
                        else -> pref.skip(t and 0x7)
                    }
                }
                if (name != null && value != null) result[name] = value
            } else {
                reader.skip(wire)
            }
        }
        return result
    }

    private fun readValue(r: Reader): Value? {
        var result: Value? = null
        while (r.hasMore()) {
            val t = r.readVarint().toInt()
            when (t ushr 3) {
                1 -> result = Value.Bool(r.readVarint() != 0L)
                2 -> result = Value.Flt(kotlin.Float.fromBits(r.readFixed32()))
                3 -> result = Value.I32(r.readVarint().toInt())
                4 -> result = Value.I64(r.readVarint())
                5 -> result = Value.Str(String(r.readBytes(), Charsets.UTF_8))
                6 -> {
                    val setReader = Reader(r.readBytes())
                    val list = mutableListOf<String>()
                    while (setReader.hasMore()) {
                        val st = setReader.readVarint().toInt()
                        if (st ushr 3 == 1) list += String(setReader.readBytes(), Charsets.UTF_8)
                        else setReader.skip(st and 0x7)
                    }
                    result = Value.StrSet(list)
                }
                else -> r.skip(t and 0x7)
            }
        }
        return result
    }

    fun write(file: File, prefs: Map<String, Value>) {
        val out = ByteArrayOutputStream()
        prefs.forEach { (name, value) ->
            val pref = ByteArrayOutputStream()
            writeString(pref, 1, name)
            val v = ByteArrayOutputStream()
            when (value) {
                is Value.Bool -> writeVarint(v, (1 shl 3) or 0, if (value.v) 1L else 0L)
                is Value.Flt -> writeFixed32(v, (2 shl 3) or 5, value.v.toRawBits())
                is Value.I32 -> writeVarint(v, (3 shl 3) or 0, value.v.toLong())
                is Value.I64 -> writeVarint(v, (4 shl 3) or 0, value.v)
                is Value.Str -> writeString(v, 5, value.v)
                is Value.StrSet -> {
                    val set = ByteArrayOutputStream()
                    value.v.forEach { writeString(set, 1, it) }
                    writeBytes(v, (6 shl 3) or 2, set.toByteArray())
                }
            }
            writeBytes(pref, (2 shl 3) or 2, v.toByteArray())
            writeBytes(out, (1 shl 3) or 2, pref.toByteArray())
        }
        file.parentFile?.mkdirs()
        file.writeBytes(out.toByteArray())
    }

    /** 给 UI 显示用的字符串形式。 */
    fun display(value: Value): String = when (value) {
        is Value.Bool -> value.v.toString()
        is Value.Flt -> value.v.toString()
        is Value.I32 -> value.v.toString()
        is Value.I64 -> value.v.toString()
        is Value.Str -> value.v
        is Value.StrSet -> value.v.joinToString(", ", "[", "]")
    }

    /** 尝试从字符串解析回原类型；失败返回 null。 */
    fun parseLike(original: Value, text: String): Value? = when (original) {
        is Value.Bool -> text.trim().toBooleanStrictOrNull()?.let { Value.Bool(it) }
        is Value.Flt -> text.trim().toFloatOrNull()?.let { Value.Flt(it) }
        is Value.I32 -> text.trim().toIntOrNull()?.let { Value.I32(it) }
        is Value.I64 -> text.trim().toLongOrNull()?.let { Value.I64(it) }
        is Value.Str -> Value.Str(text)
        is Value.StrSet -> Value.StrSet(
            text.trim().removePrefix("[").removeSuffix("]")
                .split(",").map { it.trim() }.filter { it.isNotEmpty() }
        )
    }

    // ---- 底层 ----

    private fun writeVarint(out: ByteArrayOutputStream, tag: Int, value: Long) {
        writeVarintRaw(out, tag.toLong())
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write((v and 0x7F).toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun writeVarintRaw(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write((v and 0x7F).toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun writeFixed32(out: ByteArrayOutputStream, tag: Int, bits: Int) {
        writeVarintRaw(out, tag.toLong())
        for (i in 0 until 4) out.write((bits ushr (i * 8)) and 0xFF)
    }

    private fun writeString(out: ByteArrayOutputStream, field: Int, value: String) =
        writeBytes(out, (field shl 3) or 2, value.toByteArray(Charsets.UTF_8))

    private fun writeBytes(out: ByteArrayOutputStream, tag: Int, bytes: ByteArray) {
        writeVarintRaw(out, tag.toLong())
        writeVarintRaw(out, bytes.size.toLong())
        out.write(bytes)
    }

    private class Reader(private val buf: ByteArray) {
        private var pos = 0
        fun hasMore(): Boolean = pos < buf.size

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < buf.size) {
                val b = buf[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
                if (shift > 63) break
            }
            return result
        }

        fun readFixed32(): Int {
            var result = 0
            for (i in 0 until 4) {
                if (pos >= buf.size) break
                result = result or ((buf[pos++].toInt() and 0xFF) shl (i * 8))
            }
            return result
        }

        fun readBytes(): ByteArray {
            val len = readVarint().toInt().coerceAtLeast(0)
            val end = (pos + len).coerceAtMost(buf.size)
            val out = buf.copyOfRange(pos, end)
            pos = end
            return out
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(buf.size)
                2 -> readBytes()
                5 -> pos = (pos + 4).coerceAtMost(buf.size)
                else -> pos = buf.size
            }
        }
    }
}
