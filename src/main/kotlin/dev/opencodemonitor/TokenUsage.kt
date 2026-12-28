package dev.opencodemonitor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.math.roundToLong

internal data class SessionTokens(
    val input: Long,
    val output: Long,
    val reasoning: Long,
    val cacheRead: Long,
    val cacheWrite: Long,
)

internal data class ContextUsage(
    val measured: Long,
    val limit: Long,
    val compactionTrigger: Long?,
    val compactions: Long,
    val estimated: Long,
    val buckets: List<UsageBucket>,
    val steps: List<UsageStep>,
)

internal data class UsageBucket(
    val id: String,
    val tokens: Long,
    val items: List<UsageItem>,
    val omitted: Long,
)

internal data class UsageItem(val label: String, val tokens: Long, val count: Int = 1)

internal data class UsageStep(val prompt: Long, val delta: Long, val label: String, val messageId: String? = null)

private fun JsonObject.number(name: String) = required(name).toLong().also { require(it >= 0) }
private fun JsonObject.obj(name: String) = requireNotNull(get(name)).jsonObject
private fun JsonObject.rows(name: String) = requireNotNull(get(name)).jsonArray.map { it.jsonObject }

internal fun parseSessionTokens(json: String, id: String): SessionTokens = decode {
    val data = Json.parseToJsonElement(json).jsonObject.obj("data")
    require(data.required("id") == id)
    val tokens = data.obj("tokens")
    val cache = tokens.obj("cache")
    SessionTokens(
        tokens.number("input"), tokens.number("output"), tokens.number("reasoning"),
        cache.number("read"), cache.number("write"),
    )
}

internal fun parseContextUsage(json: String, id: String): ContextUsage = decode {
    val data = Json.parseToJsonElement(json).jsonObject.obj("data")
    require(data.required("sessionID") == id)
    val window = data.obj("window")
    val prompt = data.obj("prompt")
    val buckets = data.rows("buckets").map { bucket ->
        val items = bucket.rows("items")
        val details = items.flatMap { item ->
            val ref = item["ref"]?.jsonObject
            val fallback = UsageItem(item.required("label"), item.number("tokens"))
            when {
                ref?.text("source") == "core/mcp-guidance" -> serverEstimates(prompt, fallback.tokens)
                ref?.text("kind") == "tools" -> prompt.rows("tools").map {
                    UsageItem(it.required("label"), it.number("tokens"))
                }
                else -> emptyList()
            }.ifEmpty { listOf(fallback) }
        }
        val grouped = details.groupBy { it.label }.map { (label, occurrences) ->
            UsageItem(label, occurrences.sumOf { it.tokens }, occurrences.size)
        }
        UsageBucket(
            bucket.required("id"), bucket.number("tokens"), grouped.sortedByDescending { it.tokens },
            (bucket.number("count") - items.size).coerceAtLeast(0),
        )
    }
    val steps = data.rows("steps").map {
        UsageStep(it.number("prompt"), it.required("delta").toLong(), it.text("label").orEmpty(), it.text("messageID"))
    }
    ContextUsage(
        window.number("measured"), window.number("limit"), window.text("compactionTrigger")?.toLong(),
        data.number("compactionCount"), data.number("estimatedTotal"), buckets, steps,
    )
}

private val serverBlock = Regex("""<server name="([^"]+)">.*?</server>""", RegexOption.DOT_MATCHES_ALL)

// OpenCode attributes one block to MCP. Keep only server names and their share by text length.
private fun serverEstimates(prompt: JsonObject, tokens: Long): List<UsageItem> {
    val text = prompt.rows("system").firstOrNull { it.text("source") == "core/mcp-guidance" }?.text("text")
        ?: return emptyList()
    return serverBlock.findAll(text).map { match ->
        UsageItem(match.groupValues[1], (tokens.toDouble() * match.value.length / text.length).roundToLong())
    }.toList()
}
