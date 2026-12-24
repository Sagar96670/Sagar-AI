package com.sagarai.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class AiProvider { OPENAI, GEMINI }

data class AssistantCommand(
    val reply: String,
    val action: String,
    val number: String = "",
    val value: Int = 0,
    val query: String = "",
    val target: String = "general"
) {
    fun toJson(): JSONObject = JSONObject()
        .put("reply", reply)
        .put("action", action)
        .put("number", number)
        .put("value", value)
        .put("query", query)
        .put("target", target)
}

class AiBrain {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun ask(provider: AiProvider, apiKey: String, transcript: String): AssistantCommand =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "API key is missing. Open Settings to add it." }
            require(transcript.isNotBlank()) { "I did not receive a voice transcript." }
            when (provider) {
                AiProvider.OPENAI -> askOpenAi(apiKey, transcript)
                AiProvider.GEMINI -> askGemini(apiKey, transcript)
            }
        }

    private fun schemaProperties(openAi: Boolean): JSONObject {
        val stringType = if (openAi) "string" else "STRING"
        val integerType = if (openAi) "integer" else "INTEGER"
        val actionType = JSONObject().put("type", stringType).put("enum", actionNames())
        val targetType = JSONObject().put("type", stringType).put("enum", JSONArray(listOf("general", "wifi", "accessibility")))
        return JSONObject()
            .put("reply", JSONObject().put("type", stringType))
            .put("action", actionType)
            .put("number", JSONObject().put("type", stringType))
            .put("value", JSONObject().put("type", integerType))
            .put("query", JSONObject().put("type", stringType))
            .put("target", targetType)
    }

    private fun askOpenAi(apiKey: String, transcript: String): AssistantCommand {
        val schema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", schemaProperties(true))
            .put("required", JSONArray(listOf("reply", "action", "number", "value", "query", "target")))
        val format = JSONObject().put("type", "json_schema").put("name", "sagar_ai_command")
            .put("strict", true).put("schema", schema)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt()))
            .put(JSONObject().put("role", "user").put("content", transcript))
        val body = JSONObject().put("model", "gpt-4o-mini").put("messages", messages)
            .put("response_format", JSONObject().put("type", "json_schema").put("json_schema", format))
        val request = Request.Builder().url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        val content = JSONObject(execute(request)).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
        return parseCommand(content)
    }

    private fun askGemini(apiKey: String, transcript: String): AssistantCommand {
        val properties = schemaProperties(false)
        val responseSchema = JSONObject().put("type", "OBJECT").put("properties", properties)
            .put("required", JSONArray(listOf("reply", "action", "number", "value", "query", "target")))
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", transcript)))))
            .put("generationConfig", JSONObject().put("temperature", 0.2)
                .put("responseMimeType", "application/json").put("responseSchema", responseSchema))
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent")
            .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        val content = JSONObject(execute(request)).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
        return parseCommand(content)
    }

    private fun execute(request: Request): String {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try { JSONObject(body).optJSONObject("error")?.optString("message") }
                    catch (_: Exception) { null }
                throw IOException(detail?.takeIf { it.isNotBlank() } ?: "AI request failed (HTTP ${response.code}).")
            }
            if (body.isBlank()) throw IOException("AI provider returned an empty response.")
            return body
        }
    }

    private fun parseCommand(raw: String): AssistantCommand {
        val json = JSONObject(raw.trim())
        val reply = json.optString("reply").trim()
        val action = json.optString("action", "none")
        val number = json.optString("number", "")
        val value = json.optInt("value", 0)
        val query = json.optString("query", "")
        val target = json.optString("target", "general")
        require(reply.isNotBlank()) { "AI response did not contain a reply." }
        require(action in ALLOWED_ACTIONS) { "AI returned an unsupported action." }
        require(target in ALLOWED_SETTINGS_TARGETS) { "AI returned an unsupported settings target." }
        return AssistantCommand(reply, action, number, value, query, target)
    }

    private fun systemPrompt() = """
        You are Sagar-AI, a helpful Android voice assistant. Understand Hindi and English.
        Return only the required JSON object. Never invent a phone number: for call_number,
        copy a number explicitly spoken by the user into number; otherwise use action none
        and ask the user for the number. For open_youtube, put the requested search phrase
        in query; if no phrase was requested leave query empty. Use set_volume and
        set_brightness with integer value 0..100 only when explicitly requested.
        For open_settings choose target general, wifi, or accessibility.
        Use toggle_torch only when explicitly requested. Supported actions:
        open_youtube, call_number, set_volume, set_brightness, toggle_torch, open_settings, none.
        Never claim an action succeeded. Keep reply concise and suitable for speech.
    """.trimIndent()

    private fun actionNames() = JSONArray(ALLOWED_ACTIONS.toList())

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val ALLOWED_ACTIONS = setOf(
            "open_youtube", "call_number", "set_volume", "set_brightness",
            "toggle_torch", "open_settings", "none"
        )
        val ALLOWED_SETTINGS_TARGETS = setOf("general", "wifi", "accessibility")
    }
}
