package dawr.core.discovery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Parses a tool's JSON. Output of another shape is a tool failure. */
internal fun <T> readJson(text: String, read: (JsonObject) -> T): T =
    try {
        read(Json.parseToJsonElement(text).jsonObject)
    } catch (_: IllegalArgumentException) {
        throw ToolFailedException("cannot read its JSON")
    }

internal fun JsonObject.at(vararg path: String): JsonElement? =
    path.fold(this as JsonElement?) { element, key -> (element as? JsonObject)?.get(key) }

internal fun JsonObject.text(vararg path: String): String? = (at(*path) as? JsonPrimitive)?.contentOrNull

internal fun majorVersion(version: String?): Int? = version?.substringBefore('.')?.toIntOrNull()
