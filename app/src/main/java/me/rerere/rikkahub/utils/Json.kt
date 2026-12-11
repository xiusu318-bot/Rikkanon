package me.rerere.rikkahub.utils

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

val JsonInstant by lazy {
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        // 盘上的旧值类型不对 / 出现 null / 枚举项在新版本里被删掉时回落到默认值，
        // 而不是抛 SerializationException。设置读取失败会直接 halt(1) 让应用永久打不开，
        // 单个坏字段不该拖垮整份设置。
        coerceInputValues = true
    }
}

val JsonInstantPretty by lazy {
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
}

val JsonElement.jsonPrimitiveOrNull: JsonPrimitive?
    get() = this as? JsonPrimitive
