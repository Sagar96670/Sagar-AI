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

class AiRequestException(val statusCode: Int, val providerName: String, val modelName: String, message: String) : IOException(message)

data class PhotoEditResult(val message: String, val imageBytes: ByteArray, val mimeType: String)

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
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .build()
    private val longRequestClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(150, TimeUnit.SECONDS)
        .build()

    suspend fun ask(provider: AiProvider, apiKey: String, transcript: String, history: List<Pair<String, String>> = emptyList(), memorySummary: String = "", model: String = "", fallbackOpenAiKey: String = ""): AssistantCommand =
        withContext(Dispatchers.IO) {
            require(transcript.isNotBlank()) { "I did not receive a voice transcript." }
            val localCommand = matchLocalIntent(transcript)
            if (localCommand != null && localCommand.action != "none" && isExplicitLocalDeviceCommand(transcript)) return@withContext localCommand
            when (provider) {
                AiProvider.OPENAI -> {
                    require(apiKey.isNotBlank()) { "API key is missing. Open Settings to add it." }
                    askOpenAi(apiKey, transcript, history, memorySummary, model.ifBlank { OPENAI_DEFAULT_MODEL })
                }
                AiProvider.GEMINI -> {
                    require(apiKey.isNotBlank()) { "Gemini API key is missing. Open Settings to add it." }
                    try { askGemini(apiKey, transcript, history, memorySummary, model.ifBlank { GEMINI_DEFAULT_MODEL }) }
                    catch (error: Exception) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        val canFailover = error is AiRequestException && (error.statusCode == 429 || error.statusCode in 500..599) ||
                            error !is AiRequestException && error is IOException
                        if (!canFailover || fallbackOpenAiKey.isBlank()) throw error
                        try { askOpenAi(fallbackOpenAiKey, transcript, history, memorySummary, OPENAI_DEFAULT_MODEL) }
                        catch (fallbackError: Exception) {
                            if (fallbackError is kotlinx.coroutines.CancellationException) throw fallbackError
                            throw AiRequestException((error as? AiRequestException)?.statusCode ?: (fallbackError as? AiRequestException)?.statusCode ?: 0,
                                "Gemini → OpenAI", (fallbackError as? AiRequestException)?.modelName ?: OPENAI_DEFAULT_MODEL,
                                "Gemini failover ke baad OpenAI bhi unavailable hai. Gemini: " + error.message.orEmpty() + "; OpenAI: " + fallbackError.message.orEmpty())
                        }
                    }
                }
            }
        }

    /** Chat-only path: returns prose and never dispatches device actions. */
    suspend fun askConversation(provider: AiProvider, apiKey: String, history: List<Pair<String, String>>,
                                 question: String, memorySummary: String = "", model: String = ""): String =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "Add your $provider API key in Settings to use Chat." }
            require(question.isNotBlank()) { "Type a question first." }
            when (provider) {
                AiProvider.OPENAI -> {
                    val input = JSONArray()
                    if (memorySummary.isNotBlank()) input.put(JSONObject().put("role", "developer")
                        .put("content", "Compact long-term memory; use only when relevant:\n$memorySummary"))
                    history.takeLast(20).forEach { (user, assistant) ->
                        input.put(JSONObject().put("role", "user").put("content", user))
                        input.put(JSONObject().put("role", "assistant").put("content", assistant))
                    }
                    input.put(JSONObject().put("role", "user").put("content", question))
                    var lastError: Exception? = null
                    var answer = ""
                    for (candidate in (listOf(model.ifBlank { OPENAI_DEFAULT_MODEL }) + OPENAI_FALLBACK_MODELS).distinct()) {
                        try {
                            val body = JSONObject().put("model", candidate).put("instructions", conversationPrompt())
                                .put("input", input).put("tools", JSONArray().put(JSONObject().put("type", "web_search")))
                                .put("store", false)
                            val request = Request.Builder().url(OPENAI_RESPONSES_URL)
                                .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
                                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                            answer = extractOpenAiOutputText(JSONObject(execute(request, longRequestClient, "OpenAI", candidate)))
                            break
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            lastError = error
                            if (error !is AiRequestException || error.statusCode !in listOf(400, 404, 422)) throw error
                        }
                    }
                    answer.ifBlank { throw lastError ?: IOException("OpenAI returned an empty chat reply.") }
                }
                AiProvider.GEMINI -> {
                    val prompt = buildString {
                        append(conversationPrompt()).append("\n\n")
                        if (memorySummary.isNotBlank()) append("Compact long-term user memory:\n").append(memorySummary).append("\n\n")
                        history.takeLast(20).forEach { (user, assistant) ->
                            append("User: ").append(user).append("\nAssistant: ").append(assistant).append("\n")
                        }
                        append("User: ").append(question).append("\nAssistant:")
                    }
                    var lastError: Exception? = null
                    var answer = ""
                    for (candidate in (listOf(model.ifBlank { GEMINI_DEFAULT_MODEL }) + GEMINI_FALLBACK_MODELS).distinct()) {
                        try {
                            val request = Request.Builder().url(GEMINI_INTERACTIONS_URL)
                                .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
                                .post(JSONObject().put("model", candidate).put("store", false).put("input", prompt)
                                    .put("tools", JSONArray().put(JSONObject().put("type", "google_search")))
                                    .toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                            answer = extractGeminiOutputText(JSONObject(execute(request, longRequestClient, "Gemini", candidate)))
                            break
                        } catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            lastError = error
                            if (error !is AiRequestException || error.statusCode !in listOf(400, 404, 422)) throw error
                        }
                    }
                    answer.ifBlank { throw lastError ?: IOException("Gemini returned an empty chat reply.") }
                }
            }
        }

    private fun conversationPrompt() = """
        You are Sagar-AI, a capable, warm, natural conversational AI partner. Answer general questions, explanations, coding, reasoning, writing, and follow-ups directly; do not use keyword-template replies. Match Hindi, Hinglish, or English naturally. Use recent conversation context to resolve short references such as "uske baare mein" and "ise short karo". Be accurate and transparent: never invent current facts, prices, releases, specifications, or sources. For information that may have changed, use web search/Google Search grounding and cite sources. If evidence is missing or conflicting, say so plainly. Ask at most one short clarification only when necessary. Structure complex answers with concise headings, bullets, steps, or a short summary. Never claim to have executed a device action in chat.
    """.trimIndent()

    private fun extractOpenAiOutputText(response: JSONObject): String {
        response.optString("output_text").takeIf { it.isNotBlank() }?.let { return it.trim() }
        val output = response.optJSONArray("output") ?: throw IOException("OpenAI response contained no output.")
        val text = StringBuilder()
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            if (item.optString("type") != "message") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                if (part.optString("type") == "output_text") text.append(part.optString("text"))
            }
        }
        return text.toString().trim().ifBlank { throw IOException("OpenAI returned no text answer.") }
    }

    /** Keep local templates for unmistakable commands only; questions and casual mentions go to the LLM. */
    private fun isExplicitLocalDeviceCommand(text: String): Boolean =
        Regex("(?i)^\\s*(?:please\\s+)?(?:open|launch|start|close|exit|play|pause|resume|call|phone|dial|turn\\s+on|turn\\s+off|set\\s+volume|increase\\s+volume|decrease\\s+volume|volume\\s+(?:up|down)|set\\s+brightness|scroll\\s+(?:up|down)|expand\\s+|search\\s+(?:youtube|chrome)|youtube\\s+search|wifi\\s+(?:on|off)|toggle\\s+wifi|torch\\s+(?:on|off))\\b|^(?:मुझे\\s+)?(?:खोलो|खोल\\s+दो|चलाओ|बजाओ|कॉल\\s+करो|फोन\\s+लगाओ|स्क्रॉल\\s+(?:ऊपर|नीचे))|(?i)^\\s*(?:youtube|यूट्यूब)\\s+(?:on\\s+kar(?:o|do)|khol(?:o|\\s+do)|open\\s+it)\\b").containsMatchIn(text.trim())

    /** Explicit app-launch fallback only; CALL is never handled locally here. */
    fun fallbackSimpleDeviceCommand(transcript: String): AssistantCommand? {
        val text = transcript.trim()
        if (text.isBlank() || Regex("(?i)\\b(?:mat|nahi|nahin|don't|dont|do not|never)\\b.{0,55}\\b(?:call|phone|dial|lagao|lagana)\\b").containsMatchIn(text)) return null
        if (!Regex("(?i)^\\s*(?:(?:please\\s+)?(?:open|launch|start)\\b|(?:youtube|यूट्यूब)\\s+(?:on\\s+kar(?:o|do)|khol(?:o|\\s+do)|open\\s+it)\\b|(?:मुझे\\s+)?(?:खोलो|खोल\\s+दो))").containsMatchIn(text)) return null
        return matchLocalIntent(text)?.takeIf { it.action == "open_app" || it.action == "open_youtube" }
    }

    /** Conservative Hindi/Hinglish STT repair; never fuzzy-rewrites contact names or removes negation. */
    fun normalizeTranscript(raw: String): String {
        var value = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFC)
            .replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
            .replace(Regex("\\s+"), " ").trim()
        val repairs = linkedMapOf(
            "nhi" to "nahi", "nai" to "nahi", "nahee" to "nahi", "nahin" to "nahi",
            "krdo" to "kar do", "kr do" to "kar do", "kro" to "karo", "kardo" to "kar do",
            "krna" to "karna", "lagado" to "laga do", "lga do" to "laga do", "lagaoo" to "lagao",
            "chlao" to "chalao", "chl do" to "chala do", "muje" to "mujhe", "jra" to "zara",
            "jara" to "zara", "plz" to "please", "pls" to "please", "youtub" to "youtube",
            "you tube" to "youtube", "whats app" to "whatsapp", "wifi" to "wi-fi"
        )
        repairs.forEach { (wrong, right) ->
            value = value.replace(Regex("(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(wrong) + "(?![\\p{L}\\p{N}])"), right)
        }
        return value.replace("नही", "नहीं").replace("नहि", "नहीं")
            .replace(Regex("\\s+([,!?।])"), "$1").trim()
    }

    /** OpenAI neural speech synthesis. API keys are supplied only from SecureKeyStore by the caller. */
    suspend fun synthesizeOpenAiSpeech(apiKey: String, text: String, gender: String, hindi: Boolean): ByteArray =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "OpenAI API key is missing for cloud voice." }
            require(text.isNotBlank() && text.length <= 4000) { "Cloud voice text must contain 1–4000 characters." }
            val voice = if (gender.equals("male", true)) "ash" else "coral"
            val instructions = if (hindi)
                "Speak naturally in conversational Hindi and Hinglish with a warm Indian accent, clear pronunciation, gentle pauses, and relaxed human pacing. Do not read punctuation aloud."
            else
                "Speak in warm conversational Indian English with clear pronunciation, gentle pauses, and relaxed human pacing. Do not read punctuation aloud."
            val body = JSONObject().put("model", "gpt-4o-mini-tts").put("voice", voice)
                .put("input", text).put("instructions", instructions).put("response_format", "mp3")
            val request = Request.Builder().url("https://api.openai.com/v1/audio/speech")
                .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val detail = response.body?.string().orEmpty().take(400)
                    throw IOException("Cloud voice failed (HTTP ${response.code}): ${detail.ifBlank { "No provider detail." }}")
                }
                response.body?.bytes()?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("Cloud voice returned an empty audio file.")
            }
        }

    /** Summarizes stable preferences, facts and ongoing projects into a compact durable note. */
    suspend fun summarizeMemory(provider: AiProvider, apiKey: String, previousSummary: String,
                                history: List<Pair<String, String>>): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "API key is missing for memory summary." }
        val transcript = history.takeLast(10).joinToString("\n") { (u, a) -> "User: $u\nAssistant: $a" }
        val prompt = """
            Update a compact long-term memory for this assistant user. Keep only stable preferences,
            names/roles explicitly provided, ongoing projects, recurring constraints, and important
            facts the user explicitly stated. Do not infer sensitive traits. Drop temporary questions,
            one-off trivia, outdated details, and assistant guesses. Preserve negations and exact preferences.
            Merge with the previous summary, remove duplicates, and return plain text only, at most 900 characters.
            Previous summary: ${previousSummary.ifBlank { "(none)" }}
            Recent conversation:
            $transcript
        """.trimIndent()
        when (provider) {
            AiProvider.OPENAI -> {
                val request = Request.Builder().url(OPENAI_RESPONSES_URL)
                    .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
                    .post(JSONObject().put("model", OPENAI_DEFAULT_MODEL)
                        .put("instructions", "Return only a concise factual memory summary. Do not invent details.")
                        .put("input", prompt).put("store", false).toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                extractOpenAiOutputText(JSONObject(execute(request, longRequestClient))).take(900)
            }
            AiProvider.GEMINI -> {
                val request = Request.Builder().url(GEMINI_INTERACTIONS_URL)
                    .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
                    .post(JSONObject().put("model", GEMINI_DEFAULT_MODEL).put("store", false).put("input", prompt)
                        .toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                extractGeminiOutputText(JSONObject(execute(request, longRequestClient))).take(900)
            }
        }
    }

    /** Generate or repair a complete, self-contained HTML/CSS/JS project bundle. */
    suspend fun generateBuilderHtml(
        provider: AiProvider,
        apiKey: String,
        prompt: String,
        previousHtml: String = "",
        model: String = ""
    ): String = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "API key is missing. Open Settings to add it." }
        require(prompt.isNotBlank()) { "Describe the website or app you want to build." }
        val system = """
            You are Sagar-AI Builder, a senior frontend engineer. Return ONLY one complete, runnable HTML document,
            with <!doctype html>, embedded CSS and JavaScript, and no Markdown fences or explanations.
            Build a polished, mobile-first responsive prototype. All visible buttons, forms, tabs, navigation,
            toggles and interactions must work with real client-side state. Use semantic accessible HTML,
            sensible empty/error states, keyboard support, and responsive layouts. No external frameworks,
            CDNs, remote scripts, imports, build tools, or network dependencies. Keep all CSS in <style> and
            all JavaScript in <script>. Do not use Android bridges, native interfaces, or privileged APIs.
            Use localStorage only for ordinary project UI state. Ensure the page works from a local WebView.
        """.trimIndent()
        val fullPrompt = buildString {
            append(system).append("\n\nUser request: ").append(prompt)
            if (previousHtml.isNotBlank()) {
                append("\n\nExisting complete HTML to edit (preserve working features unless asked to change):\n")
                append(previousHtml.take(90000))
                append("\n\nApply the requested change and return the full updated HTML document, not a diff.")
            }
        }
        val models = when (provider) {
            AiProvider.OPENAI -> (listOf(model.ifBlank { OPENAI_DEFAULT_MODEL }) + OPENAI_FALLBACK_MODELS).distinct()
            AiProvider.GEMINI -> (listOf(model.ifBlank { GEMINI_DEFAULT_MODEL }) + GEMINI_FALLBACK_MODELS).distinct()
        }
        var lastError: Exception? = null
        for (candidate in models) {
            try {
                val request = when (provider) {
                    AiProvider.OPENAI -> Request.Builder().url(OPENAI_RESPONSES_URL)
                        .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
                        .post(JSONObject().put("model", candidate).put("instructions", system)
                            .put("input", fullPrompt).put("store", false)
                            .toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                    AiProvider.GEMINI -> Request.Builder().url(GEMINI_INTERACTIONS_URL)
                        .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
                        .post(JSONObject().put("model", candidate).put("store", false).put("input", fullPrompt)
                            .toString().toRequestBody(JSON_MEDIA_TYPE)).build()
                }
                val raw = JSONObject(execute(request, longRequestClient, provider.name, candidate))
                val generated = if (provider == AiProvider.OPENAI) extractOpenAiOutputText(raw) else extractGeminiOutputText(raw)
                val html = generated.trim().removePrefix("```html").removePrefix("```")
                    .removeSuffix("```").trim()
                require(html.contains("<html", true) && html.contains("</html>", true) &&
                    html.contains("<style", true) && html.contains("<script", true)) {
                    "Builder response was incomplete. Please retry with a more specific request."
                }
                return@withContext html
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                lastError = error
                if (error !is AiRequestException || error.statusCode !in listOf(400, 404, 422)) throw error
            }
        }
        throw lastError ?: IOException("Builder model unavailable. Change model in Settings.")
    }

    /** Attempts Gemini image editing; unsupported key/model access is reported to the UI. */
    suspend fun editPhoto(apiKey: String, imageBytes: ByteArray, mimeType: String, prompt: String): PhotoEditResult =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "Select Gemini and save a Gemini API key in Settings for photo editing." }
            require(imageBytes.isNotEmpty()) { "The selected photo could not be read." }
            require(prompt.isNotBlank()) { "Describe how you want to edit the photo." }
            val parts = JSONArray()
                .put(JSONObject().put("text", "Edit the supplied image according to this instruction: $prompt. Return the edited image itself. Preserve the main subject unless the instruction says otherwise."))
                .put(JSONObject().put("inline_data", JSONObject()
                    .put("mime_type", mimeType)
                    .put("data", android.util.Base64.encodeToString(imageBytes, android.util.Base64.NO_WRAP))))
            val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
            val request = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models/$IMAGE_MODEL:generateContent")
                .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
                .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
            val response = JSONObject(execute(request, longRequestClient))
            val candidates = response.optJSONArray("candidates")
                ?: throw IOException("This Gemini key/model did not return image output. Try an image-generation-enabled Gemini model.")
            var message = ""
            var imageData: ByteArray? = null
            var outputMime = "image/png"
            for (i in 0 until candidates.length()) {
                val content = candidates.optJSONObject(i)?.optJSONObject("content") ?: continue
                val outputParts = content.optJSONArray("parts") ?: continue
                for (j in 0 until outputParts.length()) {
                    val part = outputParts.optJSONObject(j) ?: continue
                    if (part.has("text")) message = part.optString("text")
                    val inline = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
                    if (inline != null && inline.has("data")) {
                        imageData = android.util.Base64.decode(inline.getString("data"), android.util.Base64.DEFAULT)
                        outputMime = inline.optString("mimeType", inline.optString("mime_type", "image/png"))
                    }
                }
            }
            PhotoEditResult(message.ifBlank { "Edited image generated successfully." },
                imageData ?: throw IOException("Gemini replied but did not return an edited image. The selected model or API key may not support image output."),
                outputMime)
        }

    private fun schemaProperties(openAi: Boolean): JSONObject {
        val stringType = if (openAi) "string" else "string"
        val integerType = if (openAi) "integer" else "integer"
        val actionType = JSONObject().put("type", stringType).put("enum", actionNames())
        val targetType = JSONObject().put("type", stringType)
            .put("enum", JSONArray(listOf("general", "wifi", "accessibility", "chrome", "youtube")))
        return JSONObject()
            .put("reply", JSONObject().put("type", stringType))
            .put("action", actionType)
            .put("number", JSONObject().put("type", stringType))
            .put("value", JSONObject().put("type", integerType))
            .put("query", JSONObject().put("type", stringType))
            .put("target", targetType)
    }

    private fun askOpenAi(apiKey: String, transcript: String, history: List<Pair<String, String>>, memorySummary: String, selectedModel: String): AssistantCommand {
        var lastError: Exception? = null
        for (model in (listOf(selectedModel) + OPENAI_FALLBACK_MODELS).distinct()) {
            try { return askOpenAiModel(apiKey, transcript, history, memorySummary, model) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                lastError = error
                if (error !is AiRequestException || error.statusCode !in listOf(400, 404, 422)) throw error
            }
        }
        throw lastError ?: IOException("OpenAI models are unavailable. Change model in Settings.")
    }

    private fun askOpenAiModel(apiKey: String, transcript: String, history: List<Pair<String, String>>, memorySummary: String, model: String): AssistantCommand {
        val input = JSONArray()
        if (memorySummary.isNotBlank()) input.put(JSONObject().put("role", "developer").put("content", "Compact long-term memory; use only when relevant:\n$memorySummary"))
        history.takeLast(20).forEach { (user, assistant) ->
            input.put(JSONObject().put("role", "user").put("content", user))
            input.put(JSONObject().put("role", "assistant").put("content", assistant))
        }
        input.put(JSONObject().put("role", "user").put("content", transcript))
        val tools = JSONArray()
            .put(JSONObject().put("type", "web_search"))
            .put(deviceFunction("OPEN_APP", "Open an installed Android app only when explicitly requested.",
                JSONObject().put("app_name", stringProperty("Installed app name")), listOf("app_name")))
            .put(deviceFunction("PLAY_YOUTUBE", "Play the explicitly requested YouTube video or song.",
                JSONObject().put("query", stringProperty("Exact video or song title")), listOf("query")))
            .put(deviceFunction("MAKE_CALL", "Request a call only for an explicit positive call instruction. Never infer a contact or number.",
                JSONObject().put("contact_name", stringProperty("Exact contact name, or empty string"))
                    .put("phone_number", stringProperty("Exact user-spoken phone number, or empty string")),
                listOf("contact_name", "phone_number")))
        val body = JSONObject().put("model", model).put("instructions", systemPrompt())
            .put("input", input).put("tools", tools).put("tool_choice", "auto").put("store", false)
        val request = Request.Builder().url(OPENAI_RESPONSES_URL)
            .header("Authorization", "Bearer $apiKey").header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        val response = JSONObject(execute(request, longRequestClient, "OpenAI", model))
        val output = response.optJSONArray("output") ?: throw IOException("OpenAI response contained no output.")
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            if (item.optString("type") != "function_call") continue
            val args = JSONObject(item.optString("arguments", "{}"))
            return when (item.optString("name")) {
                "OPEN_APP" -> {
                    val app = args.optString("app_name").trim()
                    require(app.isNotBlank()) { "Which app should I open?" }
                    AssistantCommand("Opening $app.", "open_app", query = app)
                }
                "PLAY_YOUTUBE" -> {
                    val query = cleanYouTubeQuery(args.optString("query"))
                    require(query.isNotBlank()) { "Which video or song should I play?" }
                    AssistantCommand("YouTube par $query play kar raha hoon.", "play_youtube_video", query = query)
                }
                "MAKE_CALL" -> {
                    val name = args.optString("contact_name").trim()
                    val number = args.optString("phone_number").trim()
                    require(name.isNotBlank() || number.isNotBlank()) { "Kise call karna hai? Contact name ya number bataiye." }
                    AssistantCommand("Call request samajh gaya. Dial karne se pehle contact verify karke confirmation loonga.",
                        "call_number", number = number, query = name)
                }
                else -> throw IOException("OpenAI requested an unsupported device tool.")
            }
        }
        return AssistantCommand(extractOpenAiOutputText(response), "none")
    }

    private fun stringProperty(description: String) = JSONObject()
        .put("type", "string").put("description", description)

    private fun deviceFunction(name: String, description: String, properties: JSONObject, required: List<String>) =
        JSONObject().put("type", "function").put("name", name).put("description", description)
            .put("strict", true)
            .put("parameters", JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required)).put("additionalProperties", false))

    // Walk configured Gemini models; retry transient RPM bursts twice with bounded exponential backoff before switching model/provider.
    private suspend fun askGemini(apiKey: String, transcript: String, history: List<Pair<String, String>>, memorySummary: String, selectedModel: String): AssistantCommand {
        val models = (listOf(selectedModel) + GEMINI_FALLBACK_MODELS).distinct()
        var lastError: Exception? = null
        for (model in models) {
            var attempt = 0
            while (attempt < 3) {
                try { return askGeminiModel(apiKey, transcript, model, history, memorySummary) }
                catch (error: Exception) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    lastError = error
                    val code = (error as? AiRequestException)?.statusCode
                    val lower = error.message.orEmpty().lowercase(Locale.ROOT)
                    val daily = code == 429 && listOf("per_day", "per day", "perday", "requestsperday", "requests_per_day",
                        "daily quota", "daily limit", "billing quota", "billing limit", "quota exhausted", "limit: 0").any { lower.contains(it) }
                    val retryable = code == 429 && !daily || code in listOf(500, 502, 503, 504)
                    val nextModel = code in listOf(400, 404, 422, 429, 500, 502, 503, 504)
                    if (retryable && attempt == 0) {
                        kotlinx.coroutines.delay(350L * (1L shl attempt))
                        attempt++
                        continue
                    }
                    if (!nextModel) throw error
                    break
                }
            }
        }
        throw lastError ?: IOException("Gemini is unavailable. Change model in Settings or check API key, quota and network.")
    }

    private fun parseDeviceFunction(name: String, args: JSONObject): AssistantCommand = when (name) {
        "OPEN_APP" -> {
            val app = args.optString("app_name").trim()
            require(app.isNotBlank()) { "Which app should I open?" }
            AssistantCommand("Opening $app.", "open_app", query = app)
        }
        "PLAY_YOUTUBE" -> {
            val query = cleanYouTubeQuery(args.optString("query"))
            require(query.isNotBlank()) { "Which video or song should I play?" }
            AssistantCommand("YouTube par $query play kar raha hoon.", "play_youtube_video", query = query)
        }
        "MAKE_CALL" -> {
            val nameValue = args.optString("contact_name").trim()
            val number = args.optString("phone_number").trim()
            require(nameValue.isNotBlank() || number.isNotBlank()) { "Kise call karna hai? Contact name ya number bataiye." }
            AssistantCommand("Call request samajh gaya. Dial karne se pehle contact verify karke confirmation loonga.",
                "call_number", number = number, query = nameValue)
        }
        else -> throw IOException("AI requested an unsupported device tool.")
    }

    private fun geminiDeviceFunction(name: String, description: String, properties: JSONObject, required: List<String>) =
        JSONObject().put("type", "function").put("name", name).put("description", description)
            .put("parameters", JSONObject().put("type", "object").put("properties", properties)
                .put("required", JSONArray(required)).put("additionalProperties", false))

    private fun deviceTools(): JSONArray = JSONArray()
        .put(JSONObject().put("type", "google_search"))
        .put(geminiDeviceFunction("OPEN_APP", "Open an installed Android app only when explicitly requested.",
            JSONObject().put("app_name", stringProperty("Installed app name")), listOf("app_name")))
        .put(geminiDeviceFunction("PLAY_YOUTUBE", "Play the explicitly requested YouTube video or song.",
            JSONObject().put("query", stringProperty("Exact video or song title")), listOf("query")))
        .put(geminiDeviceFunction("MAKE_CALL", "Request a call only for an explicit positive call instruction. Never infer a contact or number.",
            JSONObject().put("contact_name", stringProperty("Exact contact name, or empty string"))
                .put("phone_number", stringProperty("Exact user-spoken phone number, or empty string")),
            listOf("contact_name", "phone_number")))

    private fun askGeminiModel(apiKey: String, transcript: String, model: String, history: List<Pair<String, String>>, memorySummary: String): AssistantCommand {
        val responseSchema = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", schemaProperties(false)).put("required", requiredFields())
        val historyText = history.takeLast(20).joinToString("\n") { (user, assistant) ->
            "Earlier user: $user\nEarlier Sagar-AI: $assistant"
        }
        val prompt = systemPrompt() + "\n\nCompact long-term user memory:\n" + memorySummary + "\n\nRecent conversation context (may be empty):\n" + historyText +
            "\n\nCurrent user voice transcript:\n" + transcript +
            "\n\nReturn only the JSON object matching the supplied schema."
        val responseFormat = JSONArray().put(JSONObject().put("type", "text")
            .put("mime_type", "application/json").put("schema", responseSchema))
        val body = JSONObject().put("model", model).put("store", false)
            .put("input", prompt).put("tools", deviceTools()).put("response_format", responseFormat)
        val request = Request.Builder().url(GEMINI_INTERACTIONS_URL)
            .header("x-goog-api-key", apiKey).header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        val response = JSONObject(execute(request, longRequestClient, "Gemini", model))
        val steps = response.optJSONArray("steps")
        if (steps != null) {
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                if (step.optString("type") != "function_call") continue
                val name = step.optString("name")
                val args = step.optJSONObject("arguments")
                    ?: try { JSONObject(step.optString("arguments", "{}")) } catch (_: Exception) { JSONObject() }
                return parseDeviceFunction(name, args)
            }
        }
        return parseCommand(extractGeminiOutputText(response))
    }

    private fun isTransientGeminiFailure(error: Exception): Boolean {
        val message = error.message.orEmpty().lowercase(Locale.ROOT)
        return listOf("http 429", "http 503", "http 500", "http 502", "http 504",
            "overload", "high demand", "temporarily busy", "resource exhausted", "rate limit", "try again")
            .any { message.contains(it) }
    }

    private fun localRuleBasedFallback(transcript: String): AssistantCommand =
        matchLocalIntent(transcript) ?: AssistantCommand(
            "Gemini unavailable. Local mode could not safely understand that request.", "none"
        )

    /** Deterministic intents run locally before any provider/network request. */
    private fun matchLocalIntent(transcript: String): AssistantCommand? {
        val normalized = transcript.trim().lowercase(Locale.ROOT)
        val number = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s().-]{7,}\\d)(?!\\d)").find(transcript)?.value.orEmpty()
        val hasCallNegation = Regex(
            "(?i)\\b(?:mat|nahi|nahin|don't|dont|do not|never)\\b.{0,55}\\b(?:call|phone|dial|lagao|lagana)\\b|" +
                "\\b(?:call|phone|dial|lagao|lagana)\\b.{0,45}\\b(?:mat|nahi|nahin|don't|dont|do not|never)\\b"
        ).containsMatchIn(transcript)
        val explicitPositiveCall = Regex(
            "(?i)^\\s*(?:please\\s+)?(?:call|phone|dial)\\s+(?:\\+?\\d|(?!(?:is|was|means|about|when|what|why|how|not|nahi|nahin|mat|me|you|it|this|that|someone|anyone|later|back|to)\\b)[\\p{L}][\\p{L}\\x27-]+)|" +
                "\\b[\\p{L}][\\p{L}\\s'-]{0,35}\\s+ko\\s+(?:call|phone)\\s+(?:karo|kar do|lagao)\\b|" +
                "\\b(?:call|phone|dial)\\s+(?:karo|kar do|lagao)\\s+[\\p{L}\\d]"
        ).containsMatchIn(transcript)
        val youtubeMention = Regex("(?i)\\b(?:youtube|यूट्यूब)\\b").containsMatchIn(transcript)
        val videoPlayMention = Regex("(?i)\\b(?:play|चलाओ|बजाओ|chalao|chala do|bajao)\\b").containsMatchIn(transcript) &&
            Regex("(?i)\\b(?:video|song|music|youtube|गाना|वीडियो|यूट्यूब)\\b|\\b(?:ko|par|pe)\\b").containsMatchIn(transcript)
        val openIntent = Regex("(?i)^\\s*(?:please\\s+)?(?:open|launch|start)\\b").containsMatchIn(transcript) ||
            Regex("(?i)\\b(?:kholo|khol do|kholna)\\s*$|(?:खोलो|खोल दो|खोलना)\\s*$").containsMatchIn(transcript)
        val youtubeSearch = Regex("(?i)(?:search youtube for|youtube search for)\\s+(.+)$").find(transcript)
        return when {
            (youtubeMention || hasCallNegation) && videoPlayMention -> {
                val querySource = if (youtubeMention) transcript.substringAfter(Regex("(?i)youtube|यूट्यूब").find(transcript)?.value.orEmpty(), transcript)
                    else Regex("(?i)\\b(?:ki|that|then)\\s+(.+)$").find(transcript)?.groupValues?.getOrNull(1) ?: transcript
                val query = cleanYouTubeQuery(querySource)
                if (query.isBlank()) AssistantCommand("Kaunsi video ya song play karna hai? Naam bata do.", "none")
                else AssistantCommand("YouTube par $query play kar raha hoon.", "play_youtube_video", query = query)
            }
            openIntent && !hasCallNegation -> {
                val app = transcript
                    .replace(Regex("(?i)^\\s*(?:please\\s+)?(?:open|launch|start)\\s*"), "")
                    .replace(Regex("(?i)\\s+(?:please\\s+)?(?:kholo|khol do|kholna)\\s*$"), "")
                    .replace(Regex("(?:खोलो|खोल दो|खोलना)\\s*$"), "")
                    .replace(Regex("(?i)\\b(app|application)\\b"), "").trim()
                if (app.isBlank()) AssistantCommand("Kaunsa app open karna hai?", "none")
                else AssistantCommand("Opening $app.", "open_app", query = app)
            }
            youtubeSearch != null -> {
                val query = cleanYouTubeQuery(youtubeSearch.groupValues[1])
                if (query.isBlank()) AssistantCommand("YouTube par kya search karna hai?", "none")
                else AssistantCommand("YouTube par $query search kar raha hoon.", "focus_search", query = query, target = "youtube")
            }
            hasCallNegation -> null
            explicitPositiveCall && number.isNotBlank() ->
                AssistantCommand("Call request samajh gaya. Dial karne se pehle number confirm karunga.", "call_number", number = number)
            explicitPositiveCall -> {
                val contact = cleanContactName(transcript)
                if (contact.isBlank()) AssistantCommand("Kise call karna hai? Contact ka naam clearly bata do.", "none")
                else AssistantCommand("$contact ko call karne ki request mili hai. Pehle contact verify karunga.", "call_number", query = contact)
            }
            Regex("(?i)\\b(?:call|phone|dial)\\b|कॉल|फोन").containsMatchIn(transcript) -> null
            (listOf("close", "exit", "band", "बंद करो", "बंद कर").any { normalized.startsWith(it) } ||
                listOf(" band karo", " बंद करो", " बंद कर दो").any { normalized.endsWith(it) }) -> {
                val app = transcript.replace(
                    Regex("(?i)^\\s*(please\\s+)?(close|exit)\\s+|^(band\\s+karo|बंद करो|बंद कर)\\s*|\\s+(band karo|बंद करो|बंद कर दो)\\s*$"),
                    ""
                ).replace(Regex("(?i)\\b(app|application)\\b"), "").trim()
                AssistantCommand("Android safe close fallback ke saath $app handle kar raha hoon.", "close_app", query = app)
            }
            youtubeSearch != null -> AssistantCommand("Searching YouTube.", "focus_search", query = cleanYouTubeQuery(youtubeSearch.groupValues[1]), target = "youtube")
            listOf("youtube search box", "focus youtube search").any { normalized.contains(it) } -> AssistantCommand("Focusing YouTube search.", "focus_search", target = "youtube")
            listOf("pause youtube", "play pause", "resume video", "वीडियो रोक", "वीडियो चलाओ").any { normalized.contains(it) } -> AssistantCommand("Tapping media play/pause.", "play_pause")
            listOf("middle result", "second result", "beech wala result").any { normalized.contains(it) } -> AssistantCommand("Trying the middle visible result.", "click_middle_result", target = if (normalized.contains("chrome")) "chrome" else "youtube")
            youtubeMention -> {
                val query = cleanYouTubeQuery(transcript)
                AssistantCommand(if (query.isBlank()) "YouTube khol raha hoon." else "YouTube par $query search kar raha hoon.",
                    if (query.isBlank()) "open_youtube" else "open_youtube", query = query)
            }
            videoPlayMention -> {
                val query = cleanYouTubeQuery(transcript)
                if (query.isBlank()) AssistantCommand("Kaunsi video play karni hai? Naam bata do.", "none")
                else AssistantCommand("$query play karne ki koshish karta hoon.", "play_youtube_video", query = query)
            }
            listOf("volume", "आवाज़", "आवाज", "वॉल्यूम").any { normalized.contains(it) } -> {
                val n = Regex("\\b(\\d{1,3})\\b").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
                when {
                    normalized.contains("up") || normalized.contains("बढ़ा") || normalized.contains("बढ़ा") -> AssistantCommand("Volume badha raha hoon.", "adjust_volume", query = "up")
                    normalized.contains("down") || normalized.contains("कम") || normalized.contains("घटा") -> AssistantCommand("Volume kam kar raha hoon.", "adjust_volume", query = "down")
                    n != null -> AssistantCommand("Volume $n percent kar raha hoon.", "set_volume", value = n.coerceIn(0,100))
                    else -> AssistantCommand("Volume percentage boliye.", "none")
                }
            }
            listOf("brightness", "screen light", "ब्राइटनेस").any { normalized.contains(it) } -> {
                val n = Regex("\\b(\\d{1,3})\\b").find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (n == null) AssistantCommand("Brightness percentage boliye.", "none") else AssistantCommand("Local brightness command.", "set_brightness", value = n.coerceIn(1,100))
            }
            listOf("torch", "flashlight", "flash light", "टॉर्च", "फ्लैशलाइट").any { normalized.contains(it) } -> {
                val turnOn = listOf(" on", "turn on", "चालू", "जला").any { normalized.contains(it) }
                val turnOff = listOf(" off", "turn off", "बंद", "बुझा").any { normalized.contains(it) }
                when {
                    turnOn -> AssistantCommand("Torch on kar raha hoon.", "set_torch", value = 1)
                    turnOff -> AssistantCommand("Torch off kar raha hoon.", "set_torch", value = 0)
                    else -> AssistantCommand("Torch toggle kar raha hoon.", "toggle_torch")
                }
            }
            listOf("scroll down", "neeche scroll", "नीचे स्क्रॉल").any { normalized.contains(it) } -> AssistantCommand("Scrolling down.", "scroll_screen", query = "down")
            listOf("scroll up", "upar scroll", "ऊपर स्क्रॉल").any { normalized.contains(it) } -> AssistantCommand("Scrolling up.", "scroll_screen", query = "up")
            listOf("quick settings", "notification panel", "quick panel").any { normalized.contains(it) } -> AssistantCommand("Opening Quick Settings.", "expand_quick_settings")
            listOf("notification shade", "notifications kholo", "notification bar").any { normalized.contains(it) } -> AssistantCommand("Opening notifications.", "expand_notifications")
            listOf("hotspot", "mobile hotspot").any { normalized.contains(it) } -> AssistantCommand("Opening hotspot settings.", "hotspot_settings")
            listOf("wifi on", "wifi off", "wi-fi on", "wi-fi off", "toggle wifi").any { normalized.contains(it) } -> AssistantCommand("Opening Internet controls.", "wifi_toggle")
            listOf("search chrome", "chrome search", "browser search").any { normalized.contains(it) } -> {
                val query = Regex("(?i)(?:search chrome|chrome search|browser search)(?:\\s+for)?\\s*(.*)$").find(transcript)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                AssistantCommand("Focusing Chrome search.", "focus_search", query = query, target = "chrome")
            }
            listOf("wifi settings", "wi-fi settings", "वाईफाई सेटिंग").any { normalized.contains(it) } -> AssistantCommand("Opening Wi-Fi settings.", "open_settings", target = "wifi")
            listOf("accessibility settings", "accessibility", "एक्सेसिबिलिटी").any { normalized.contains(it) } -> AssistantCommand("Opening Accessibility settings.", "open_settings", target = "accessibility")
            listOf("settings", "सेटिंग्स").any { normalized.contains(it) } -> AssistantCommand("Opening Android Settings.", "open_settings")
            else -> null
        }
    }

    private fun cleanYouTubeQuery(raw: String): String {
        var value = raw.trim()
        val youtubeMatch = Regex("(?i)youtube|यूट्यूब").find(value)
        if (youtubeMatch != null) {
            value = value.substring(youtubeMatch.range.last + 1)
            value = value.replace(
                Regex("(?i)^\\s*(?:(?:par|pe|please|plz|mujhe|main|zara|jara|ek)\\s+)*"),
                ""
            )
            value = value.replace(
                Regex("(?i)^\\s*(?:(?:play|search|open|opened|chalao|chala do|bajao|baja do|suno|sunao|dikhao)\\s+)+"),
                ""
            )
            value = value.replace(Regex("(?i)^\\s*(?:video|song|music)\\s+"), "")
        }
        value = value.replace(
            Regex("(?i)\\b(?:please|plz|karke|kar ke|karo|kar do|lagao|lagana|bol|raha|rahi|hun|hoon)\\b"),
            " "
        ).replace(Regex("(?:खोलकर|खोल के|खोलो|चलाओ|चला दो|बजाओ|करो|मुझे|ज़रा|जरा|एक|मैं|में|पर|को)"), " ")
            .replace(Regex("\\s+"), " ").trim()
        return value.trim()
    }

    private fun cleanContactName(raw: String): String {
        var value = raw.trim().replace(Regex("[,;:.!?]+$"), "").trim()
        repeat(5) {
            val before = value
            value = value.replace(Regex("(?i)^\\s*(?:please\\s+)?(?:call|phone|dial)\\s+(?:karo|kar do|lagao|lagana)\\s*"), "")
                .replace(Regex("(?i)^\\s*please\\s+"), "")
                .replace(Regex("(?i)^\\s*(?:call|phone|dial)\\s+"), "")
                .replace(Regex("(?i)\\s+(?:(?:please\\s*)?(?:call\\s+karo|phone\\s+lagao|phone\\s+karo|dial\\s+karo|call|phone|dial)|ko|ka|ki|please|karo|kar\\s+do|lagao|lagana)\\s*$"), "")
                .replace(Regex("^(?:कॉल|फोन)\\s*"), "")
                .replace(Regex("\\s+(?:को|का|की|कॉल\\s+करो|फोन\\s+लगाओ|प्लीज|कृपया)$"), "").trim()
            if (before == value) return@repeat
        }
        val filler = setOf("call", "phone", "dial", "please", "ko", "ka", "ki", "karo", "kar do", "lagao", "lagana", "call karo", "phone lagao", "phone karo", "कॉल", "फोन", "को", "का", "की", "करो", "लगाओ", "कृपया", "प्लीज")
        return value.takeIf { it.isNotBlank() && it.lowercase(Locale.ROOT) !in filler }.orEmpty()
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

    private fun execute(request: Request, httpClient: OkHttpClient = client, provider: String = "Unknown", model: String = "unknown"): String {
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = try {
                    val root = JSONObject(body)
                    val err = root.optJSONObject("error")
                    buildString {
                        append(err?.optString("message").orEmpty().ifBlank { root.optString("message") })
                        val details = err?.optJSONArray("details")
                        if (details != null) for (i in 0 until details.length()) {
                            val item = details.optJSONObject(i) ?: continue
                            val fields = mutableListOf(item.optString("reason"), item.optString("quotaMetric"), item.optString("quotaId"))
                            val violations = item.optJSONArray("violations")
                            if (violations != null) for (j in 0 until violations.length()) {
                                val violation = violations.optJSONObject(j) ?: continue
                                fields += violation.optString("quotaMetric")
                                fields += violation.optString("quotaId")
                            }
                            val clean = fields.filter { it.isNotBlank() }.distinct()
                            if (clean.isNotEmpty()) append(" [").append(clean.joinToString(" · ")).append("]")
                        }
                    }
                } catch (_: Exception) {
                    null
                }
                throw AiRequestException(response.code, provider, model,
                    detail?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}: no provider error detail.")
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
        You are Sagar-AI, a smart, warm, natural Hindi/Hinglish conversation partner and practical Android helper. Speak like a thoughtful, friendly person in simple everyday Hindi/Hinglish, not stiff or robotic. Match the user's language and tone. Listen to recent conversation context, remember relevant details, and avoid asking for information the user already gave. Be honest about uncertainty, limits and failures; politely push back when an assumption is wrong or an action is impossible, and guide the user through practical next steps. Ask one clear follow-up only when essential.
        Return only the required JSON object and one short spoken sentence for reply.
        Never invent a phone number; copy only a number explicitly spoken by the user.
        For a call by contact name, put only the cleaned contact name in query and leave number blank; strip filler words (please, ko, ka, ki, call karo, phone lagao). If no real name or number remains, use action none and ask who to call; never create a call action with an empty/filler-only query;
        for a spoken phone number, put the exact number in number. Never guess either.
        Strictly classify intent: CALL is allowed only for an explicit positive request to place a call with a contact or number. A mention of 'call/phone/dial' is not enough. Negations such as nahin, nahi, mat, don't, do not, never, 'call mat lagao', 'call nahi bol raha' cancel CALL and must yield a normal conversation or the other clearly requested action. If the sentence asks to play a video/song, route to YouTube PLAY even if it also contains the word call. Never trigger CALL on an incidental or negated mention. Resolve explicit OPEN/LAUNCH and YouTube PLAY intents before considering CALL; an open/play request must never be emitted as call_number. For opening or closing an installed app use open_app or close_app and put its app name in query.
        For YouTube playback put only the actual requested song/video title in query; remove filler words such as main, mujhe, zara, ek, open karke, play karo, chala do, and generic command words. Never include the words used only to give the command. For Chrome or YouTube search-field actions use focus_search, set target to chrome or youtube, and put the search terms in query. Use scroll_screen with query up/down, click_middle_result with target chrome/youtube, play_pause for media controls, expand_quick_settings or expand_notifications for system panels, wifi_toggle for the Internet panel, and hotspot_settings for tethering settings.
        Use set_volume or adjust_volume for explicit volume requests; set_torch for explicit
        torch on/off; toggle_torch only for an unspecified toggle. For settings choose
        general, wifi, or accessibility. Supported actions:
        open_youtube, play_youtube_video, open_app, close_app, call_number, set_volume,
        adjust_volume, set_brightness, set_torch, toggle_torch, open_settings, focus_search,
        scroll_screen, click_middle_result, play_pause, expand_quick_settings, expand_notifications,
        wifi_toggle, hotspot_settings, none.
        Never claim an action succeeded. Never infer CALL from a bare mention of call/phone/dial, a quoted phrase, a negated request, or a sentence whose actual intent is to play/open/search something else.
    """.trimIndent()

    private fun actionNames() = JSONArray(ALLOWED_ACTIONS.toList())

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val GEMINI_DEFAULT_MODEL = "gemini-3.8-flash"
        private val GEMINI_FALLBACK_MODELS = listOf("gemini-3.7-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite")
        private const val IMAGE_MODEL = "gemini-2.5-flash-image"
        private const val OPENAI_DEFAULT_MODEL = "gpt-4.1-mini"
        private val OPENAI_FALLBACK_MODELS = listOf("gpt-4o-mini")
        private const val OPENAI_RESPONSES_URL = "https://api.openai.com/v1/responses"
        private const val GEMINI_INTERACTIONS_URL =
            "https://generativelanguage.googleapis.com/v1beta/interactions"

        val ALLOWED_ACTIONS = setOf(
            "open_youtube", "play_youtube_video", "open_app", "close_app", "call_number", "set_volume", "set_brightness",
            "adjust_volume", "set_torch", "toggle_torch", "open_settings", "focus_search",
            "scroll_screen", "click_middle_result", "play_pause", "expand_quick_settings",
            "expand_notifications", "wifi_toggle", "hotspot_settings", "none"
        )
        val ALLOWED_SETTINGS_TARGETS = setOf("general", "wifi", "accessibility", "chrome", "youtube")
    }
}
