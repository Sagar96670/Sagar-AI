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
import java.util.Locale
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
            require(transcript.isNotBlank()) { "I did not receive a voice transcript." }
            when (provider) {
                AiProvider.OPENAI -> {
                    require(apiKey.isNotBlank()) { "API key is missing. Open Settings to add it." }
                    askOpenAi(apiKey, transcript)
                }
                AiProvider.GEMINI -> if (apiKey.isBlank()) localRuleBasedFallback(transcript)
                    else askGemini(apiKey, transcript)
            }
        }

    private fun schemaProperties(openAi: Boolean): JSONObject {
        val stringType = if (openAi) "string" else "string"
        val integerType = if (openAi) "integer" else "integer"
        val actionType = JSONObject().put("type", stringType).put("enum", actionNames())
        val targetType = JSONObject().put("type", stringType)
            .put("enum", JSONArray(listOf("general", "wifi", "accessibility")))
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
            .put("required", requiredFields())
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

    /**
     * Gemini 3.8 uses the Interactions API. The request is stateless so voice
     * transcripts are not retained as server-side interaction history.
     */
    private fun askGemini(apiKey: String, transcript: String): AssistantCommand {
        val models = listOf(GEMINI_MODEL) + GEMINI_FALLBACK_MODELS
        for ((modelIndex, model) in models.withIndex()) {
            val attempts = if (modelIndex == 0) PRIMARY_RETRY_DELAYS_MS.size + 1 else 1
            for (attempt in 0 until attempts) {
                try { return askGeminiModel(apiKey, transcript, model) }
                catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    val retryAllowed = modelIndex == 0 && attempt < attempts - 1 && isTransientGeminiFailure(error)
                    if (retryAllowed) Thread.sleep(PRIMARY_RETRY_DELAYS_MS[attempt]) else break
                }
            }
        }
        return localRuleBasedFallback(transcript)
    }

    private fun askGeminiModel(apiKey: String, transcript: String, model: String): AssistantCommand {
        val responseSchema = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", schemaProperties(false)).put("required", requiredFields())
        val prompt = systemPrompt() + "\n\nUser voice transcript:\n" + transcript +
            "\n\nReturn only the JSON object matching the supplied schema."
        val responseFormat = JSONArray().put(JSONObject().put("type", "text")
            .put("mime_type", "application/json").put("schema", responseSchema))
        val body = JSONObject().put("model", model).put("store", false)
            .put("input", prompt).put("response_format", responseFormat)
        val request = Request.Builder().url(GEMINI_INTERACTIONS_URL)
            .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        return parseCommand(extractGeminiOutputText(JSONObject(execute(request))))
    }

    private fun isTransientGeminiFailure(error: Exception): Boolean {
        val message = error.message.orEmpty().lowercase(Locale.ROOT)
        return listOf("http 429", "http 503", "http 500", "http 502", "http 504",
            "overload", "high demand", "temporarily busy", "resource exhausted", "rate limit", "try again")
            .any { message.contains(it) }
    }

    private fun localRuleBasedFallback(transcript: String): AssistantCommand {
        val normalized = transcript.trim().lowercase(Locale.ROOT)
        val number = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s().-]{7,}\\d)(?!\\d)").find(transcript)?.value.orEmpty()
        val asksCall = listOf("call", "phone", "dial", "कॉल", "फोन लग", "फोन करो", "मिला दो").any { normalized.contains(it) }
        return when {
            asksCall && number.isNotBlank() -> AssistantCommand("Local mode: call command taiyar hai.", "call_number", number = number)
            listOf("youtube", "यूट्यूब").any { normalized.contains(it) } &&
                listOf("play", "चलाओ", "बजाओ", "गाना चला").any { normalized.contains(it) } -> {
                val query = transcript.replace(
                    Regex("(?i)\\byoutube\\b|\\bopen\\b|\\bkarke\\b|\\bplay\\b|\\bkaro\\b|यूट्यूब|खोलकर|खोलो|चलाओ|बजाओ|करो"),
                    " "
                ).replace(Regex("\\s+"), " ").trim()
                AssistantCommand("Local mode: YouTube video play command taiyar hai.", "play_youtube_video", query = query)
            }
            listOf("youtube", "यूट्यूब").any { normalized.contains(it) } -> {
                val query = Regex("(?i)(?:youtube|यूट्यूब)(?:\\s+(?:par|pe|में|me|search|सर्च))?\\s+(.+)$").find(transcript)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                AssistantCommand("Local mode: YouTube command taiyar hai.", "open_youtube", query = query)
            }
            listOf("volume", "आवाज़", "आवाज", "वॉल्यूम").any { normalized.contains(it) } -> {
                val n = Regex("\\b(\\d{1,3})\\b").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (n == null) AssistantCommand("Volume percentage boliye.", "none") else AssistantCommand("Local volume command.", "set_volume", value = n.coerceIn(0,100))
            }
            listOf("brightness", "screen light", "ब्राइटनेस").any { normalized.contains(it) } -> {
                val n = Regex("\\b(\\d{1,3})\\b").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (n == null) AssistantCommand("Brightness percentage boliye.", "none") else AssistantCommand("Local brightness command.", "set_brightness", value = n.coerceIn(1,100))
            }
            listOf("torch", "flashlight", "flash light", "टॉर्च", "फ्लैशलाइट").any { normalized.contains(it) } -> AssistantCommand("Local torch command.", "toggle_torch")
            listOf("wifi settings", "wi-fi settings", "वाईफाई सेटिंग").any { normalized.contains(it) } -> AssistantCommand("Opening Wi-Fi settings.", "open_settings", target = "wifi")
            listOf("accessibility settings", "accessibility", "एक्सेसिबिलिटी").any { normalized.contains(it) } -> AssistantCommand("Opening Accessibility settings.", "open_settings", target = "accessibility")
            listOf("settings", "सेटिंग्स").any { normalized.contains(it) } -> AssistantCommand("Opening Android Settings.", "open_settings")
            else -> AssistantCommand("Gemini unavailable. Local mode could not safely understand that request.", "none")
        }
    }
    private fun extractGeminiOutputText(response: JSONObject): String {
        // Some API revisions may expose output_text directly.
        response.optString("output_text").takeIf { it.isNotBlank() }?.let { return it }

        val steps = response.optJSONArray("steps")
            ?: throw IOException("Gemini response did not contain interaction steps.")
        val output = StringBuilder()
        for (index in 0 until steps.length()) {
            val step = steps.optJSONObject(index) ?: continue
            if (step.optString("type") != "model_output") continue
            val content = step.optJSONArray("content") ?: continue
            for (partIndex in 0 until content.length()) {
                val part = content.optJSONObject(partIndex) ?: continue
                if (part.optString("type") == "text") {
                    output.append(part.optString("text"))
                }
            }
        }
        return output.toString().trim().ifBlank {
            throw IOException("Gemini completed the interaction but returned no text output.")
        }
    }

    private fun execute(request: Request): String {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                        ?: JSONObject(body).optString("message")
                } catch (_: Exception) {
                    null
                }
                throw IOException(
                    "AI request failed (HTTP " + response.code + "): " +
                        (detail?.takeIf { it.isNotBlank() } ?: "No provider error detail.")
                )
            }
            if (body.isBlank()) throw IOException("AI provider returned an empty response.")
            return body
        }
    }

    private fun parseCommand(raw: String): AssistantCommand {
        val json = extractJsonObject(raw)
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

    /**
     * Accepts a plain JSON object or a fenced/briefly wrapped JSON response,
     * while respecting quoted braces and escaped quotes inside JSON strings.
     */
    private fun extractJsonObject(raw: String): JSONObject {
        val text = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        try {
            return JSONObject(text)
        } catch (_: Exception) {
            // Fall through to extracting the first balanced JSON object.
        }

        val start = text.indexOf('{')
        if (start < 0) throw IOException("AI response did not contain a JSON command.")
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val char = text[index]
            if (inString) {
                if (escaped) escaped = false
                else if (char.code == 92) escaped = true
                else if (char == '"') inString = false
            } else {
                when (char) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return try {
                                JSONObject(text.substring(start, index + 1))
                            } catch (error: Exception) {
                                throw IOException("AI returned malformed JSON.", error)
                            }
                        }
                    }
                }
            }
        }
        throw IOException("AI returned an incomplete JSON command.")
    }

    private fun requiredFields() = JSONArray(
        listOf("reply", "action", "number", "value", "query", "target")
    )

    private fun systemPrompt() = """
        You are Sagar-AI, a helpful Android voice assistant. Understand Hindi and English.
        Return only the required JSON object. Never invent a phone number: for call_number,
        copy a number explicitly spoken by the user into number; otherwise use action none
        and ask the user for the number. For open_youtube, put the requested search phrase
        in query; if no phrase was requested leave query empty. Use play_youtube_video
        when the user explicitly asks to play a song/video on YouTube; put only the content
        phrase in query (for example, Hindi song). Use set_volume and
        set_brightness with integer value 0..100 only when explicitly requested.
        For open_settings choose target general, wifi, or accessibility.
        Use toggle_torch only when explicitly requested. Supported actions:
        open_youtube, play_youtube_video, call_number, set_volume, set_brightness, toggle_torch, open_settings, none.
        Never claim an action succeeded. Keep reply concise and suitable for speech.
    """.trimIndent()

    private fun actionNames() = JSONArray(ALLOWED_ACTIONS.toList())

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val GEMINI_MODEL = "gemini-3.8-flash"
        private val GEMINI_FALLBACK_MODELS = listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite")
        private val PRIMARY_RETRY_DELAYS_MS = longArrayOf(450L, 900L)
        private const val GEMINI_INTERACTIONS_URL =
            "https://generativelanguage.googleapis.com/v1beta/interactions"

        val ALLOWED_ACTIONS = setOf(
            "open_youtube", "play_youtube_video", "call_number", "set_volume", "set_brightness",
            "toggle_torch", "open_settings", "none"
        )
        val ALLOWED_SETTINGS_TARGETS = setOf("general", "wifi", "accessibility")
    }
}
