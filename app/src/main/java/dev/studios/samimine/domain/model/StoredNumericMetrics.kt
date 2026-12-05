package dev.studios.samimine.domain.model

import com.google.gson.JsonParser

fun storedNumericMetrics(json: String?): Map<String, Double?> {
    val root = runCatching { JsonParser.parseString(json ?: "{}").asJsonObject }.getOrNull() ?: return emptyMap()
    val stored = root.getAsJsonArray("storedMetrics")
    if (stored != null) return stored.mapNotNull { element -> runCatching {
        val row = element.asJsonObject
        val value = row.get("value")?.takeUnless { it.isJsonNull }?.asDouble
        row.get("key").asString to value
    }.getOrNull() }.toMap()
    if (!root.has("metrics")) return root.get("total")?.let { runCatching { mapOf("total" to it.asDouble) }.getOrNull() } ?: emptyMap()
    val metrics = root.getAsJsonObject("metrics") ?: return emptyMap()
    val values = metrics.getAsJsonObject("values") ?: metrics
    return values.entrySet().mapNotNull { (key, element) -> runCatching {
        key to element.takeUnless { it.isJsonNull }?.asDouble
    }.getOrNull() }.toMap()
}
