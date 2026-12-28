package dev.opencodemonitor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class ToolTiming(val name: String, val calls: List<ToolCall>) {
    val totalMillis = calls.sumOf { it.millis }
}

internal data class ToolCallId(val messageId: String, val partId: String)

internal data class ToolCall(val id: ToolCallId, val name: String, val detail: String, val millis: Long, val failed: Boolean)

internal data class ToolPage(val calls: List<ToolCall>, val next: String?)

internal fun parseToolPage(json: String): ToolPage = decode {
    val response = Json.parseToJsonElement(json).jsonObject
    val messages = requireNotNull(response["data"]).jsonArray
    val next = requireNotNull(response["cursor"]).jsonObject.text("next")
    val calls = messages.flatMap { message ->
        val assistant = message.jsonObject
        require(assistant.required("type") == "assistant")
        val messageId = assistant.required("id")
        requireNotNull(assistant["content"]).jsonArray.mapNotNull { parseToolCall(messageId, it.jsonObject) }
    }
    ToolPage(calls, next?.takeIf { messages.isNotEmpty() && it.isNotBlank() })
}

private fun parseToolCall(messageId: String, part: JsonObject): ToolCall? {
    if (part.text("type") != "tool") return null
    val time = part["time"] as? JsonObject ?: return null
    val start = time["ran"]?.jsonPrimitive?.longOrNull ?: return null
    val end = time["completed"]?.jsonPrimitive?.longOrNull ?: return null
    if (start < 0 || end < start) return null
    val state = requireNotNull(part["state"]).jsonObject
    val status = state.required("status")
    if (status != "completed" && status != "error") return null
    val name = part.required("name")
    val id = ToolCallId(messageId, part.required("id"))
    val detail = callDetail(name, state)?.takeIf { it.isNotBlank() } ?: id.partId
    return ToolCall(id, name, detail, end - start, status == "error")
}

private fun callDetail(name: String, state: JsonObject): String? {
    val input = state["input"] as? JsonObject ?: return null
    return when (name) {
        "shell" -> input.text("command")
        "skill" -> input.text("id")
        "read", "edit", "write" -> input.text("path")
        "grep", "glob" -> listOfNotNull(input.text("pattern"), input.text("path")).joinToString(" · ")
        "execute" -> input.text("code")
        "websearch" -> input.text("query")
        "webfetch" -> input.text("url")
        "question" -> (input["questions"] as? JsonArray)?.firstOrNull()?.jsonObject?.text("header")
        "patch" -> ((state["metadata"] as? JsonObject)?.get("files") as? JsonArray)
            ?.mapNotNull { it.jsonObject.text("file") }?.joinToString("\n")
        else -> null
    }
}
